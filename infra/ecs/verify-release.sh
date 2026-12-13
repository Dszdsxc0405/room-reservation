#!/usr/bin/env bash
# Checks a release archive before it is published or sent to ECS:
#   verify-release.sh <release.tar.gz> <commit-sha> [<dir with the current infra/ecs files>]
# The ECS receiver repeats these checks; failing here keeps a wrong archive out of GitHub Releases and
# gives a clear message instead of a rejected SSH upload.
set -euo pipefail

archive=${1:?Provide the release archive}
sha=${2:?Provide the commit SHA the archive must contain}
current=${3:-}
[[ $sha =~ ^[0-9a-f]{40}$ && -s $archive ]]

work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
tar -xzf "$archive" -C "$work"
for file in SHA256SUMS app.jar compose.yml deploy.sh web-base public/release.txt web/index.html; do
  [[ -f $work/$file ]] || { echo "Release archive is missing $file." >&2; exit 1; }
done
(cd "$work" && sha256sum --strict --quiet -c SHA256SUMS)
packaged=$(<"$work/public/release.txt")
if [[ $packaged != "$sha" ]]; then
  echo "Release archive was built from $packaged, not $sha." >&2
  exit 1
fi

# The receiver only runs an archive whose deploy.sh and compose.yml equal the copies the server
# administrator installed, normally the ones on main. Older releases fail that check after these files
# change; say so before anything is sent.
if [[ -n $current ]]; then
  for file in deploy.sh compose.yml; do
    if ! cmp --silent "$work/$file" "$current/$file"; then
      echo "::warning::$file in this release differs from infra/ecs/$file on main. The ECS receiver will refuse it unless the server's trusted copy matches this release."
    fi
  done
fi
echo "Release archive verified for $sha"
