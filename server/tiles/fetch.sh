#!/bin/bash
# Download and verify one Protomaps planet build (single stream, resumable). Never refreshes to a newer build:
# to change builds, update BUILD/SIZE/MD5 from https://build-metadata.protomaps.dev/builds.json.
# Reads TILES_DIR (and optional DATA_MOUNT, a mount point that must be mounted) from .env next to this script.
set -euo pipefail
cd "$(dirname "$0")"
set -a; . ./.env; set +a
url=https://build.protomaps.com/${BUILD:-20261124}.pmtiles
size=${SIZE:-139733387110}
md5=${MD5:-reuh2/wiWaTHDHSdH4u0Uw==}
dir=${TILES_DIR:?set TILES_DIR in .env}
if [ -n "${DATA_MOUNT:-}" ]; then mountpoint -q "$DATA_MOUNT" || { echo "$DATA_MOUNT not mounted"; exit 1; }; fi
cd "$dir"
[ -e planet.pmtiles ] && { echo "planet.pmtiles already present"; exit 0; }
have=$(stat -c %s planet.pmtiles.part 2>/dev/null || echo 0)
if [ "$have" -lt "$size" ]; then
  curl -fsS -C - --retry 5 --retry-delay 60 --speed-limit 1000 --speed-time 120 -o planet.pmtiles.part "$url"
fi
have=$(stat -c %s planet.pmtiles.part)
[ "$have" = "$size" ] || { echo "size mismatch: $have"; exit 2; }
got=$(openssl md5 -binary planet.pmtiles.part | base64)
[ "$got" = "$md5" ] || { echo "md5 mismatch: $got"; exit 3; }
chmod 444 planet.pmtiles.part
mv planet.pmtiles.part planet.pmtiles
echo "verified: size $have, md5 $got"
