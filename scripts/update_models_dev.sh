#!/bin/bash
# Updates the models.dev/api.json catalog bundled with the Android app.
# Run this periodically to keep the bundled data fresh.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
CATALOG="$SCRIPT_DIR/../src/android/app/src/main/assets/models-dev-api.json"
TMP="$CATALOG.tmp"
URL="https://models.dev/api.json"

cleanup() {
    rm -f "$TMP"
}
trap cleanup EXIT

echo "Downloading $URL ..."
curl -fsSL "$URL" -o "$TMP"

# Validate JSON
if ! python3 -m json.tool "$TMP" > /dev/null 2>&1; then
    echo "ERROR: Downloaded file is not valid JSON" >&2
    exit 1
fi

PROVIDERS=$(python3 -c 'import json,sys; print(len(json.load(open(sys.argv[1]))) )' "$TMP")
echo "Valid JSON — $PROVIDERS providers"

# Android resolves cross-provider model ids through a cached stage-2 index
# (ModelsDevApi.buildStage2Index). Verify the downloaded catalog still resolves
# exactly as a full per-key scan would before replacing the bundled asset, so
# an update cannot silently change which entry wins the majority vote.
echo "Verifying stage-2 resolution against the downloaded catalog ..."
python3 "$SCRIPT_DIR/verify_models_dev_resolution.py" --catalog "$TMP"

mv "$TMP" "$CATALOG"
echo "Updated $CATALOG"

SIZE=$(wc -c < "$CATALOG" | tr -d ' ')
echo "File size: ${SIZE} bytes"
