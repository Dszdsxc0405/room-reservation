#!/usr/bin/env bash
set -euo pipefail
umask 077

if (( EUID != 0 )); then
  request='^(rr-preflight|rr-deploy) ([0-9a-f]{40}) ([0-9a-f]{64})$'
  if [[ ! ${SSH_ORIGINAL_COMMAND:-} =~ $request ]]; then
    echo 'Expected rr-preflight or rr-deploy followed by a commit and a SHA-256 digest.' >&2
    exit 64
  fi
  exec sudo -n -- /usr/local/libexec/room-reservation-review-receive "${BASH_REMATCH[@]:1}"
fi

[[ $# == 3 && ( $1 == rr-preflight || $1 == rr-deploy ) && $2 =~ ^[0-9a-f]{40}$ && $3 =~ ^[0-9a-f]{64}$ ]]
mode=$1 sha=$2 digest=$3
state=/root/.local/share/room-reservation/rr-test
trusted=/etc/room-reservation/review
test -r "$state/review.env"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

# Limit uploads independently of the declared tar entry sizes.
(ulimit -f 65536; timeout 180 cat > "$work/release.tar.gz")
printf '%s  %s\n' "$digest" "$work/release.tar.gz" | sha256sum --quiet -c -
mkdir "$work/files"
python3 - "$work/release.tar.gz" "$work/files" <<'PYTHON'
import re
import shutil
import sys
import tarfile
from pathlib import Path, PurePosixPath

archive, directory = sys.argv[1:]
root = Path(directory)
root_files = {"SHA256SUMS", "app.jar", "compose.yml", "deploy.sh", "web-base", "public/release.txt"}
files = set()
total_size = 0
with tarfile.open(archive, "r|gz") as package:
    for count, entry in enumerate(package):
        path = PurePosixPath(entry.name)
        if count >= 4096 or any(not re.fullmatch(r"(?!\.\.?$)[A-Za-z0-9_.-]+", part) for part in path.parts):
            sys.exit("Invalid archive path or file count")
        name = path.as_posix()
        in_web = name.startswith("web/")
        if entry.isdir() and entry.size == 0 and (name in (".", "web", "public") or in_web):
            continue
        if not entry.isfile() or (name not in root_files and not in_web) or name in files:
            sys.exit("Unexpected or duplicate archive entry")
        total_size += entry.size
        if total_size > 128 * 1024 * 1024:
            sys.exit("Release exceeds the unpacked size limit")
        target = root / name
        target.parent.mkdir(parents=True, exist_ok=True)
        with package.extractfile(entry) as source, target.open("xb") as output:
            shutil.copyfileobj(source, output)
        files.add(name)

if not (root_files | {"web/index.html"}).issubset(files):
    sys.exit("Release is missing required files")
with (root / "SHA256SUMS").open(encoding="ascii") as manifest:
    listed = set()
    for line in manifest:
        match = re.fullmatch(r"[0-9a-f]{64}  (.+)\n", line)
        if not match or match[1] not in files - {"SHA256SUMS"} or match[1] in listed:
            sys.exit("Invalid release checksum manifest")
        listed.add(match[1])
if listed != files - {"SHA256SUMS"}:
    sys.exit("Release checksum manifest is incomplete")
PYTHON
cd "$work/files"
sha256sum --strict --quiet -c SHA256SUMS
[[ $(<public/release.txt) == "$sha" && $(<web-base) == /room-reservation/ ]]
# Never execute scripts or feed Compose settings supplied by an unapproved archive.
cmp --silent deploy.sh "$trusted/deploy.sh"
cmp --silent compose.yml "$trusted/compose.yml"
if [[ $mode == rr-preflight ]]; then
  printf 'Aliyun SSH preflight verified release %s\n' "$sha"
  exit 0
fi
if [[ ! -f "$trusted/deploy.enabled" ]]; then
  echo 'Aliyun Review deployment is disabled on the server.' >&2
  exit 75
fi

mkdir -p "$state/releases"
release=$(mktemp -d "$state/releases/$sha.XXXXXX")
cp -R -- . "$release/"
# The containers read JAR and web files through a read-only bind mount as UID 10001.
chmod -R a+rX "$release"
cd /
bash "$release/deploy.sh" rr-test "$state/review.env"
