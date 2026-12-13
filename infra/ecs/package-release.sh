#!/usr/bin/env bash
set -euo pipefail
umask 022

sha=${1:?Provide the source commit SHA}
archive=${2:?Provide an output .tar.gz filename}
web_base=${3:-/}
[[ $web_base =~ ^/([a-zA-Z0-9_-]+/)*$ ]]
[[ $sha =~ ^[0-9a-f]{40}$ ]]
[[ -f target/room-reservation-0.1.0-SNAPSHOT.jar && -f web/dist/index.html ]]

stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
chmod 755 "$stage"
mkdir -p "$stage/public"
cp target/room-reservation-0.1.0-SNAPSHOT.jar "$stage/app.jar"
cp -R web/dist "$stage/web"
cp infra/ecs/{compose.yml,deploy.sh} "$stage/"
chmod 0644 "$stage/app.jar" "$stage/compose.yml"
chmod 0755 "$stage/deploy.sh"
chmod -R a+rX "$stage/web"
printf '%s\n' "$sha" > "$stage/public/release.txt"
printf '%s\n' "$web_base" > "$stage/web-base"
(
  cd "$stage"
  find app.jar compose.yml deploy.sh web-base public web -type f -exec shasum -a 256 {} + > SHA256SUMS
)
tar -czf "$archive" -C "$stage" .
