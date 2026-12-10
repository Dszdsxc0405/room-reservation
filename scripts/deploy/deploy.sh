#!/usr/bin/env bash
# Deploy one already-built image tag to an environment, or roll back to an earlier tag.
#   scripts/deploy/deploy.sh <test|prod> <image-tag> [deploy|rollback]
# Needs: RR_IMAGE_REPO (e.g. ghcr.io/<owner>/room-reservation), env file
# $RR_ENV_DIR/.env.<env>.local outside the repository, Docker Engine with Compose.
set -euo pipefail

ENVIRONMENT=${1:?usage: deploy.sh <test|prod> <image-tag> [deploy|rollback]}
TAG=${2:?image tag required}
MODE=${3:-deploy}
case "$ENVIRONMENT" in test|prod) ;; *) echo "unknown environment $ENVIRONMENT" >&2; exit 2;; esac
case "$MODE" in deploy|rollback) ;; *) echo "unknown mode $MODE" >&2; exit 2;; esac

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
PROJECT="rr-$ENVIRONMENT"
ENV_DIR=${RR_ENV_DIR:-/opt/room-reservation/secrets}
ENV_FILE="$ENV_DIR/.env.$ENVIRONMENT.local"
STATE_DIR=${RR_STATE_DIR:-/opt/room-reservation/state}
REPO=${RR_IMAGE_REPO:?set RR_IMAGE_REPO}
[ -r "$ENV_FILE" ] || { echo "missing $ENV_FILE" >&2; exit 2; }
mkdir -p "$STATE_DIR/backups"

# One deployment window per host: test and prod never change shared Docker resources at once,
# and integration testers can see that a deployment is in progress.
exec 9>"$STATE_DIR/deploy.lock"
flock -w 900 9 || { echo "another deployment holds the lock" >&2; exit 1; }
echo "$PROJECT $TAG $MODE $(date -u +%FT%TZ)" > "$STATE_DIR/deploy-in-progress"
trap 'rm -f "$STATE_DIR/deploy-in-progress"' EXIT

set -a; . "$ENV_FILE"; set +a
export RR_APP_IMAGE="$REPO-app:$TAG" RR_WEB_IMAGE="$REPO-web:$TAG"
compose() { docker compose -p "$PROJECT" --env-file "$ENV_FILE" -f "$ROOT/infra/compose/compose.yml" "$@"; }

PREVIOUS=$(cat "$STATE_DIR/$PROJECT.current" 2>/dev/null || echo none)
echo "[$PROJECT] $MODE $PREVIOUS -> $TAG"
compose pull app web

# Production keeps a restorable backup before migrations run. Migrations are not reversed
# automatically; a rollback restarts the earlier image against the current schema.
if [ "$ENVIRONMENT" = prod ] && compose ps --status running db | grep -q db; then
  BACKUP="$STATE_DIR/backups/$PROJECT-$(date -u +%Y%m%dT%H%M%SZ)-before-$TAG.dump"
  compose exec -T db pg_dump -U "$RR_DB_USER" -d "$RR_DB_NAME" -Fc > "$BACKUP"
  [ -s "$BACKUP" ] || { echo "backup is empty" >&2; exit 1; }
  echo "[$PROJECT] backup $BACKUP"
fi

compose up -d db
# Flyway runs the versioned migrations when the new backend starts.
compose up -d app web

for _ in $(seq 1 60); do
  if curl -fsS "http://127.0.0.1:$RR_APP_PORT/actuator/health/readiness" >/dev/null 2>&1; then
    READY=yes; break
  fi
  sleep 3
done
if [ "${READY:-no}" != yes ]; then
  compose logs --tail 200 app >&2
  echo "[$PROJECT] $TAG failed its readiness check; previous version was $PREVIOUS" >&2
  echo "$(date -u +%FT%TZ) $PROJECT $MODE $TAG FAILED previous=$PREVIOUS" >> "$STATE_DIR/deployments.log"
  exit 1
fi

if [ "${RR_SMOKE:-auto}" = yes ] || { [ "${RR_SMOKE:-auto}" = auto ] && [[ "${RR_SPRING_PROFILES:-}" == *seed* ]]; }; then
  bash "$ROOT/scripts/deploy/smoke.sh" "http://127.0.0.1:$RR_APP_PORT"
fi

SCHEMA=$(compose exec -T db psql -U "$RR_DB_USER" -d "$RR_DB_NAME" -Atc \
  "SELECT max(version) FROM flyway_schema_history WHERE success AND version IS NOT NULL" || echo unknown)
echo "$TAG" > "$STATE_DIR/$PROJECT.current"
echo "$(date -u +%FT%TZ) $PROJECT $MODE $TAG OK previous=$PREVIOUS schema=V$SCHEMA by=${GITHUB_ACTOR:-$USER}" \
  | tee -a "$STATE_DIR/deployments.log"
