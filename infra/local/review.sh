#!/usr/bin/env bash
set -euo pipefail
umask 077

source_ref=${1:-HEAD}
root=$(git rev-parse --show-toplevel)
run=$(mktemp -d "${TMPDIR:-/tmp}/room-reservation-local.XXXXXX")
mkdir "$run/source"
cd "$root"

: "${RR_TEST_JDBC_URL:?Set the loopback PostgreSQL URL for integration tests}"
: "${RR_SMOKE_JDBC_URL:?Set the loopback PostgreSQL URL for an empty smoke-test database}"
: "${RR_DEMO_JDBC_URL:?Set the loopback PostgreSQL URL for the demo database}"
: "${RR_LOCAL_DB_USER:?Set the PostgreSQL role}"
: "${RR_LOCAL_DB_PASSWORD:?Set the PostgreSQL password}"

jdbc_pattern='^jdbc:postgresql://127\.0\.0\.1:[0-9]+/([a-z][a-z0-9_]+)$'
[[ $RR_TEST_JDBC_URL =~ $jdbc_pattern ]]
test_db=${BASH_REMATCH[1]}
[[ $test_db == *_test ]]
[[ $RR_SMOKE_JDBC_URL =~ $jdbc_pattern ]]
[[ $RR_DEMO_JDBC_URL =~ $jdbc_pattern ]]
[[ $RR_TEST_JDBC_URL != "$RR_SMOKE_JDBC_URL" &&
   $RR_TEST_JDBC_URL != "$RR_DEMO_JDBC_URL" &&
   $RR_SMOKE_JDBC_URL != "$RR_DEMO_JDBC_URL" ]]
smoke_port=${RR_LOCAL_SMOKE_PORT:-18269}
demo_port=${RR_LOCAL_DEMO_PORT:-18270}
[[ $smoke_port != "$demo_port" ]]
for port in "$smoke_port" "$demo_port"; do
  [[ $port =~ ^[1-9][0-9]{0,4}$ ]]
  (( port <= 65535 ))
  if curl -sS --connect-timeout 1 -o /dev/null "http://127.0.0.1:$port/" 2>/dev/null; then
    echo "HTTP port $port is already in use." >&2
    exit 1
  fi
done

if [[ $source_ref == --working-tree ]]; then
  # Include the current task edits without staging or changing Git history.
  git ls-files --cached --others --exclude-standard -z |
    while IFS= read -r -d '' path; do
      if [[ -f $path ]]; then
        mkdir -p "$run/source/$(dirname -- "$path")"
        cp -p -- "$path" "$run/source/$path"
      fi
    done
  source_id=$(cd "$run/source" && find . -type f -exec shasum -a 256 {} + |
    LC_ALL=C sort | git hash-object --stdin)
  source_label="working-tree snapshot $source_id"
else
  source_id=$(git rev-parse --verify "${source_ref}^{commit}")
  git archive "$source_id" | tar -xf - -C "$run/source"
  source_label="commit $source_id"
fi
printf 'Review source: %s\nLogs and artifacts: %s\n' "$source_label" "$run"
printf '%s\n' "$source_label" > "$run/source-version"

cd "$run/source"
export SPRING_DATASOURCE_USERNAME="$RR_LOCAL_DB_USER"
export SPRING_DATASOURCE_PASSWORD="$RR_LOCAL_DB_PASSWORD"
export F_NOTICE_TEST_JDBC_URL="$RR_TEST_JDBC_URL"
export F_NOTICE_TEST_DB_USER="$RR_LOCAL_DB_USER"
export F_NOTICE_TEST_DB_PASSWORD="$RR_LOCAL_DB_PASSWORD"
SPRING_DATASOURCE_URL="$RR_TEST_JDBC_URL" \
  ./mvnw -B -ntp -Pdb-integration "-Dtest.database.name=$test_db" verify 2>&1 |
  tee "$run/backend.log"

(
  cd web
  npm ci
  npm test
  npm run lint
  RR_WEB_BASE=/ npm run build
) 2>&1 | tee "$run/web.log"
bash infra/ecs/package-release.sh "$source_id" "$run/release.tar.gz"
mkdir "$run/release"
tar -xzf "$run/release.tar.gz" -C "$run/release"
(cd "$run/release" && shasum -a 256 -c SHA256SUMS)
jar="$run/release/app.jar"

app_pid=
keep_app=false
trap 'if [[ -n $app_pid && $keep_app != true ]]; then kill "$app_pid" 2>/dev/null || true; fi' EXIT

start_release() {
  local jdbc_url=$1 port=$2 label=$3 url="http://127.0.0.1:$2"
  SPRING_DATASOURCE_URL="$jdbc_url" java \
    -Dloader.main=org.roomreservation.ops.SchemaMigration \
    -cp "$jar" org.springframework.boot.loader.launch.PropertiesLauncher 2>&1 |
    tee "$run/$label-migration.log"

  SPRING_DATASOURCE_URL="$jdbc_url" SERVER_ADDRESS=127.0.0.1 SERVER_PORT="$port" \
    SPRING_PROFILES_ACTIVE=web-demo \
    SPRING_WEB_RESOURCES_STATIC_LOCATIONS="file:$run/release/web/,file:$run/release/public/" \
    MANAGEMENT_ENDPOINT_HEALTH_GROUP_READINESS_INCLUDE=readinessState,db \
    nohup java -Xms64m -Xmx384m -jar "$jar" </dev/null >"$run/$label-app.log" 2>&1 &
  app_pid=$!
  for attempt in {1..45}; do
    if ! kill -0 "$app_pid" 2>/dev/null; then
      tail -80 "$run/$label-app.log" >&2
      return 1
    fi
    if curl -fsS --max-time 2 "$url/actuator/health/readiness" >"$run/$label-readiness.json" 2>/dev/null; then
      break
    fi
    sleep 1
  done
  grep -q '"status":"UP"' "$run/$label-readiness.json"
  [[ $(curl -fsS --max-time 5 "$url/release.txt") == "$source_id" ]]
  local index
  index=$(curl -fsS --max-time 5 "$url/")
  [[ $index == *'<div id="app">'* ]]
  [[ $(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$url/api/demo/bookings") == 401 ]]
}

start_release "$RR_SMOKE_JDBC_URL" "$smoke_port" smoke
python3 infra/ecs/demo-smoke.py "http://127.0.0.1:$smoke_port" | tee "$run/smoke.log"
kill "$app_pid"
wait "$app_pid" 2>/dev/null || true
app_pid=

start_release "$RR_DEMO_JDBC_URL" "$demo_port" demo
printf '%s\n' "$app_pid" > "$run/demo.pid"
keep_app=true
printf 'Review demo ready: http://127.0.0.1:%s/\n' "$demo_port"
