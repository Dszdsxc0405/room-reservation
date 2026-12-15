#!/usr/bin/env bash
set -euo pipefail

archive=${1:?Provide the tested release archive}
sha=${2:?Provide the source commit SHA}
# rr-preflight only verifies the archive on the server; rr-deploy also installs and starts it.
mode=${3:-rr-deploy}
[[ $sha =~ ^[0-9a-f]{40}$ ]]
[[ $mode == rr-deploy || $mode == rr-preflight ]]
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

# The ECS account only accepts this release protocol through a forced command.
ssh -F /dev/null -T -o BatchMode=yes -o IdentitiesOnly=yes -o ConnectTimeout=15 \
  -o StrictHostKeyChecking=yes -o "UserKnownHostsFile=$ssh_tmp/known_hosts" \
  -i "$ssh_tmp/key" -p "$port" "$ECS_USER@$ECS_HOST" \
  "$mode $sha $digest" < "$archive"
