#!/usr/bin/env bash
set -euo pipefail

archive=${1:?Provide the tested release archive}
sha=${2:?Provide the source commit SHA}
[[ $sha =~ ^[0-9a-f]{40}$ ]]
[[ ${ECS_HOST:-} =~ ^[a-zA-Z0-9][a-zA-Z0-9.-]+$ ]]
[[ ${ECS_USER:-} =~ ^[a-z_][a-z0-9_-]*$ ]]
port=${ECS_SSH_PORT:-22}
[[ $port =~ ^[1-9][0-9]{0,4}$ ]] && (( port <= 65535 ))
[[ -n ${ECS_SSH_KEY:-} && -n ${ECS_KNOWN_HOSTS:-} && -s $archive ]]

ssh_tmp=$(mktemp -d)
trap 'rm -rf "$ssh_tmp"' EXIT
umask 077
printf '%s\n' "$ECS_SSH_KEY" > "$ssh_tmp/key"
printf '%s\n' "$ECS_KNOWN_HOSTS" > "$ssh_tmp/known_hosts"
digest=$(sha256sum "$archive")
digest=${digest%% *}

# Send the already tested archive via stdin. The state directory is owned by
# the deployment account and is never served by the application.
ssh -F /dev/null -T -o BatchMode=yes -o IdentitiesOnly=yes -o ConnectTimeout=15 \
  -o StrictHostKeyChecking=yes -o "UserKnownHostsFile=$ssh_tmp/known_hosts" \
  -i "$ssh_tmp/key" -p "$port" "$ECS_USER@$ECS_HOST" \
  "set -eu
   state=\$HOME/.local/share/room-reservation/rr-test
   test -r \"\$state/review.env\"
   umask 077
   mkdir -p \"\$state/releases\"
   release=\$(mktemp -d \"\$state/releases/$sha.XXXXXX\")
   package=\$release/release.tar.gz
   trap 'rm -f -- \"\$package\"' EXIT
   cat > \"\$package\"
   printf '%s  %s\\n' '$digest' \"\$package\" | sha256sum --quiet -c -
   tar -xpzf \"\$package\" --no-same-owner -C \"\$release\"
   test \"\$(cat \"\$release/public/release.txt\")\" = '$sha'
   bash \"\$release/deploy.sh\" rr-test \"\$state/review.env\"" < "$archive"
