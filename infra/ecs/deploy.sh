#!/usr/bin/env bash
set -euo pipefail

project=${1:?Provide the Compose project}
config=${2:?Provide the host environment file}
[[ $project == rr-test || $project == rr-ci-* ]] || {
  echo 'Use rr-test for ECS or rr-ci-* for an isolated CI instance.' >&2
  exit 1
}
state_dir=$(cd -- "$(dirname -- "$config")" && pwd -P)
config="$state_dir/$(basename -- "$config")"
[[ -r $config ]]
export RR_RELEASE_DIR
RR_RELEASE_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
sha=$(<"$RR_RELEASE_DIR/public/release.txt")
web_base=$(<"$RR_RELEASE_DIR/web-base")
[[ $web_base =~ ^/([a-zA-Z0-9_-]+/)*$ ]]
export RR_APP_CONTEXT_PATH="${web_base%/}"
[[ $sha =~ ^[0-9a-f]{40}$ ]]
(cd "$RR_RELEASE_DIR" && sha256sum --strict --quiet -c SHA256SUMS)

exec 9>"$state_dir/deploy.lock"
flock -w 120 9
compose=(docker compose -p "$project" --env-file "$config" -f "$RR_RELEASE_DIR/compose.yml")
phase=preflight
trap 'rc=$?; if (( rc != 0 )); then echo "Release $sha failed during $phase." >&2; "${compose[@]}" ps || true; if [[ $phase == startup ]]; then "${compose[@]}" logs --no-color --tail=100 app || true; fi; fi' EXIT

echo "Deploying $sha to $project"
"${compose[@]}" config --quiet
"${compose[@]}" pull --policy missing
"${compose[@]}" up -d --wait --wait-timeout 90 db
if [[ $project == rr-test ]]; then
  phase=database-backup
  umask 077
  mkdir -p "$state_dir/backups"
  backup=$(mktemp "$state_dir/backups/$sha.XXXXXX")
  if ! "${compose[@]}" exec -T db pg_dump -U rr_review -d rr_review -Fc > "$backup" ||
     ! "${compose[@]}" exec -T db pg_restore -l < "$backup" >/dev/null; then
    rm -f -- "$backup"
    exit 1
  fi
  echo "Saved database archive: $(basename -- "$backup")"
fi

phase=schema-migration
"${compose[@]}" stop app
"${compose[@]}" run --rm --no-deps -T app java \
  -Dloader.main=org.roomreservation.ops.SchemaMigration \
  -cp app.jar org.springframework.boot.loader.launch.PropertiesLauncher
"${compose[@]}" exec -T db psql -X -v ON_ERROR_STOP=1 -U rr_review -d rr_review \
  -c 'SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;'

phase=startup
"${compose[@]}" up -d --wait --wait-timeout 120 app
binding=$("${compose[@]}" port app 18080)
[[ $binding =~ ^127\.0\.0\.1:[0-9]+$ ]]
url="http://$binding$RR_APP_CONTEXT_PATH"
health=$(curl -fsS --retry 10 --retry-all-errors --retry-delay 2 --max-time 5 "$url/actuator/health/readiness")
[[ $health == *'"status":"UP"'* ]]
[[ $(curl -fsS --max-time 5 "$url/release.txt") == "$sha" ]]
index=$(curl -fsS --max-time 5 "$url/")
[[ $index == *'<div id="app">'* ]]
status=$(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$url/api/demo/bookings")
[[ $status == 401 ]]
echo "$sha" > "$state_dir/current-release"
echo "Release $sha ready at $url"
