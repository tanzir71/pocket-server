#!/usr/bin/env bash
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

TAG="cloudflared-2026.8.3-ps1"
REPO="tanzir71/pocket-server"
CHECKSUMS="cloudflared-android/checksums.txt"
ABIS=(arm64-v8a armeabi-v7a x86 x86_64)

if sha256sum -c "$CHECKSUMS" >/dev/null 2>&1; then
  echo "cloudflared binaries present and verified."
  exit 0
fi

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
  echo "Downloading cloudflared build inputs via gh..."
  gh release download "$TAG" -R "$REPO" -D "$tmp" --clobber
else
  echo "Downloading cloudflared build inputs via curl..."
  base="https://github.com/$REPO/releases/download/$TAG"
  for abi in "${ABIS[@]}"; do
    curl -fL "$base/libcloudflared-$abi.so" -o "$tmp/libcloudflared-$abi.so"
  done
fi

for abi in "${ABIS[@]}"; do
  mkdir -p "app/src/main/jniLibs/$abi"
  cp "$tmp/libcloudflared-$abi.so" "app/src/main/jniLibs/$abi/libcloudflared.so"
done

sha256sum -c "$CHECKSUMS"
echo "cloudflared binaries verified."
