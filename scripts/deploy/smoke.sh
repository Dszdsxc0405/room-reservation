#!/usr/bin/env bash
# Post-deploy smoke test over real HTTP, touching D, M1, M2 and M3 with the seed demo accounts.
# Read-only: it creates no bookings, applications or repair orders.
#   scripts/deploy/smoke.sh http://127.0.0.1:18180
set -euo pipefail
BASE=${1:?base URL required}
PASS=${RR_SMOKE_PASSWORD:-demo123}
TOMORROW=$(TZ=Asia/Shanghai date -d tomorrow +%F)
START=$(TZ=Asia/Shanghai date -d "$TOMORROW 10:00" -u +%FT%TZ)
END=$(TZ=Asia/Shanghai date -d "$TOMORROW 11:00" -u +%FT%TZ)

check() {  # user path expected-status
  local code
  code=$(curl -s -o /tmp/rr-smoke.json -w '%{http_code}' -u "$1:$PASS" "$BASE$2")
  if [ "$code" != "$3" ]; then echo "smoke FAILED: $1 $2 -> $code" >&2; cat /tmp/rr-smoke.json >&2; exit 1; fi
  echo "smoke ok: $1 $2 -> $code"
}

curl -fsS "$BASE/actuator/health" | grep -q '"UP"'
check student1 /api/me 200                                   # D: identity
check student1 /api/rooms 200                                # D: master data
check student1 "/api/seats?start=$START&end=$END" 200        # M1 search over D facts and M1/M3 restrictions
check student1 /api/rooms/R101/repair-status 200             # M3
check roomadmin "/api/room-applications?roomId=R101&stage=ROOM_REVIEW" 200   # M2 with D authorization
check student1 "/api/room-applications?roomId=R101&stage=ROOM_REVIEW" 403    # D denies a student reviewer
echo "smoke passed"
