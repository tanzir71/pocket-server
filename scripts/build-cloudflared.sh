#!/usr/bin/env bash
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

GO_BIN="${1:-go}"
SOURCE_DIR="${2:-build/cloudflared-source}"
EXPECTED_COMMIT="fe70e951a3c52d92abf9f6c4248e32937b2f42fc"
VERSION="2026.8.3-pocketserver.1"

if ! command -v "$GO_BIN" >/dev/null 2>&1 && [ ! -x "$GO_BIN" ]; then
  echo "ERROR: Go executable '$GO_BIN' not found." >&2
  exit 1
fi
if [ ! -d "$SOURCE_DIR/.git" ]; then
  echo "ERROR: Clone cloudflare/cloudflared tag 2026.8.3 into $SOURCE_DIR first." >&2
  exit 1
fi

ACTUAL_COMMIT="$(git -C "$SOURCE_DIR" rev-parse HEAD)"
if [ "$ACTUAL_COMMIT" != "$EXPECTED_COMMIT" ]; then
  echo "ERROR: Expected cloudflared commit $EXPECTED_COMMIT but found $ACTUAL_COMMIT." >&2
  exit 1
fi

cp cloudflared-android/pocket_android_dns.go "$SOURCE_DIR/cmd/cloudflared/pocket_android_dns.go"

ROOT_DIR="$(pwd)"
build_target() {
  local abi="$1" arch="$2" arm="$3"
  mkdir -p "$ROOT_DIR/app/src/main/jniLibs/$abi"
  local out="$ROOT_DIR/app/src/main/jniLibs/$abi/libcloudflared.so"
  (
    cd "$SOURCE_DIR"
    GOOS=linux CGO_ENABLED=0 GOARCH="$arch" GOARM="$arm" \
      "$GO_BIN" build -mod=vendor -trimpath \
      -ldflags "-s -w -X main.Version=$VERSION -X main.BuildType=release" \
      -o "$out" ./cmd/cloudflared
  )
  sha256sum "$out"
}

build_target arm64-v8a arm64 ""
build_target armeabi-v7a arm 7
build_target x86 386 ""
build_target x86_64 amd64 ""
