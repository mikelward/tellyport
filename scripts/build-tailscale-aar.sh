#!/usr/bin/env bash
# Compiles tailscale-engine/ into app/libs/tellyport-tailscale.aar via gomobile bind.
# Works on Linux and macOS. Requires Go 1.24+, Android SDK (ANDROID_HOME), Android NDK,
# and gomobile on PATH (or in $(go env GOPATH)/bin).
set -euo pipefail

repo_root=$(cd "$(dirname "$0")/.." && pwd)
engine_dir="$repo_root/tailscale-engine"
out_dir="$repo_root/app/libs"
out_aar="$out_dir/tellyport-tailscale.aar"
target="${GOMOBILE_TARGET:-android/arm64,android/arm}"
android_api="${ANDROID_MIN_API:-28}"

if [ -z "${ANDROID_HOME:-}" ]; then
  echo "error: ANDROID_HOME is not set" >&2
  exit 1
fi

if [ -z "${ANDROID_NDK_HOME:-}" ] && [ -d "$ANDROID_HOME/ndk" ]; then
  ANDROID_NDK_HOME=$(find "$ANDROID_HOME/ndk" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1 || true)
fi
if [ -z "${ANDROID_NDK_HOME:-}" ] || [ ! -d "$ANDROID_NDK_HOME" ]; then
  echo "error: Android NDK not found under $ANDROID_HOME/ndk (install via sdkmanager \"ndk;27.2.12479018\")" >&2
  exit 1
fi
export ANDROID_NDK_HOME

gopath_bin="$(go env GOPATH)/bin"
export PATH="$gopath_bin:$PATH"
gomobile_version="${GOMOBILE_VERSION:-v0.0.0-20250305212854-3a7bc9f8a4de}"

if ! command -v gomobile >/dev/null 2>&1 || ! command -v gobind >/dev/null 2>&1; then
  echo "Installing gomobile and gobind ($gomobile_version)..."
  go install "golang.org/x/mobile/cmd/gomobile@$gomobile_version"
  go install "golang.org/x/mobile/cmd/gobind@$gomobile_version"
fi

mkdir -p "$out_dir"
echo "Building $out_aar (targets=$target, api=$android_api, ndk=$ANDROID_NDK_HOME)..."
(
  cd "$engine_dir"
  gomobile bind \
    -target="$target" \
    -androidapi "$android_api" \
    -javapkg="tv.tellyport" \
    -o "$out_aar" \
    .
)
echo "Built $out_aar"
