#!/usr/bin/env bash
# Build rclone as an Android .aar via gomobile.
#
# Android is the EASIER of the two platforms here: rclone ships an official
# gomobile binding (librclone/gomobile) and upstream documents this exact
# command. iOS is the one upstream has not tested.
#
# One deviation from upstream's command: their gomobile package hardcodes
# `backend/all` (all 70 backends). We bind ./gomobile instead, which re-exports
# the same API against the trimmed backend list in backends/backends.go.
#
# Output: deps/build/rclone/rclone.aar
# Consume it by copying the .so into src/android/app/src/main/jniLibs/arm64-v8a/
# (the same place libproot.so lives), or by importing the .aar directly.
#
# The same .aar carries the embedded Tailscale node (deps/rclone-mobile/tsnet)
# and the local network entry (nethub): an app can load only one gomobile
# library (one Go runtime). GO_TAGS trims Tailscale features at build time,
# with the same default as deps/build_rclone_ios.sh:
#   ts_omit_logtail    never upload logs to log.tailscale.com
#   ts_omit_portmapper no UPnP / NAT-PMP / PCP to the LAN gateway (NAT
#                      traversal then relies on STUN + DERP)
# Do NOT add ts_omit_acme: tsnet does not compile without it.
# Override with GO_TAGS="" (nothing omitted) or your own comma-separated list.
set -euo pipefail

GO_TAGS="${GO_TAGS-ts_omit_logtail,ts_omit_portmapper}"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$ROOT/deps/rclone-mobile"
BUILD="$ROOT/deps/build/rclone"

command -v go >/dev/null || { echo "error: go toolchain not found" >&2; exit 1; }
GO_BIN="$(go env GOBIN)"
if [ -z "$GO_BIN" ]; then
  GO_BIN="$(go env GOPATH)/bin"
fi
export PATH="$GO_BIN:$PATH"

if ! command -v gomobile >/dev/null || ! command -v gobind >/dev/null; then
  MOBILE_VERSION="${GOMOBILE_VERSION:-$(awk '$1 == "golang.org/x/mobile" { print $2; exit }' "$SRC/go.mod")}"
  if [ -z "$MOBILE_VERSION" ]; then
    echo "error: gomobile/gobind are missing and deps/rclone-mobile/go.mod has no pinned x/mobile version" >&2
    exit 1
  fi
  echo "error: gomobile/gobind not installed. Install the pinned tools with:" >&2
  echo "  go install golang.org/x/mobile/cmd/gomobile@${MOBILE_VERSION}" >&2
  echo "  go install golang.org/x/mobile/cmd/gobind@${MOBILE_VERSION}" >&2
  echo "Then add their install directory to PATH and re-run this script:" >&2
  echo "  export PATH=\"${GO_BIN}:\$PATH\"" >&2
  exit 1
fi
[ -n "${ANDROID_NDK_HOME:-}${ANDROID_HOME:-}" ] || {
  echo "error: set ANDROID_NDK_HOME (or ANDROID_HOME) first" >&2; exit 1; }

mkdir -p "$BUILD"
cd "$SRC"

echo "==> $(go version) tags='${GO_TAGS}'"

# arm64-v8a only, matching the app's existing ndk abiFilters.
gomobile bind -v \
  -target=android/arm64 \
  -androidapi 24 \
  -javapkg=com.sadabmunshi.trio.rclone \
  -ldflags="-s -w" \
  ${GO_TAGS:+-tags "$GO_TAGS"} \
  -o "$BUILD/rclone.aar" \
  ./gomobile

echo "==> $BUILD/rclone.aar"
du -sh "$BUILD/rclone.aar" | awk '{print "    size:", $1}'
