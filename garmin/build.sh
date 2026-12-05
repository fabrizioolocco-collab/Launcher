#!/bin/bash
# Builds the watch app to $1 (a .prg, copied to the watch's GARMIN/APPS folder). Run from the
# repository's root, on a machine with Java and Docker (the GitHub runners).
set -euo pipefail
OUT="$1"
WORK="${RUNNER_TEMP:-/tmp}/ciq"
mkdir -p "$WORK" "$HOME/.Garmin/ConnectIQ/Devices" "$(dirname "$OUT")"

# The SDK: the newest for Linux
BASE=https://developer.garmin.com/downloads/connect-iq/sdks
curl -fsSL "$BASE/sdks.json" -o "$WORK/sdks.json"
FILE=$(jq -r '[.[] | select(.linux != null)] | sort_by(.version | split(".") | map(tonumber? // 0)) | last | .linux' "$WORK/sdks.json")
curl -fsSL "$BASE/$FILE" -o "$WORK/sdk.zip"
unzip -q -o "$WORK/sdk.zip" -d "$WORK/sdk"

# The watch's files aren't in the SDK (its manager downloads them after a login): a public image carries them
IMAGE=ghcr.io/matco/connectiq-tester:latest
docker pull -q "$IMAGE"
ID=$(docker create "$IMAGE")
docker cp "$ID:/root/.Garmin/ConnectIQ/Devices/instinct3solar45mm" "$HOME/.Garmin/ConnectIQ/Devices/"
docker rm "$ID" >/dev/null

# A key made for this build: enough for an app copied to the watch by hand
openssl genrsa -out "$WORK/key.pem" 4096 2>/dev/null
openssl pkcs8 -topk8 -inform PEM -outform DER -in "$WORK/key.pem" -out "$WORK/key.der" -nocrypt
"$WORK/sdk/bin/monkeyc" -f garmin/monkey.jungle -d instinct3solar45mm -o "$OUT" -y "$WORK/key.der" -w
ls -la "$OUT"
