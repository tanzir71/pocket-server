#!/usr/bin/env bash
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

if [ ! -f keystore.properties ]; then
  echo "ERROR: keystore.properties not found. Pocket Server releases must be signed with the existing key. Never create a new one." >&2
  exit 1
fi

store_file="$(grep -E '^storeFile=' keystore.properties | head -n 1 | cut -d= -f2- | tr -d '\r')"
if [ -z "$store_file" ]; then
  echo "ERROR: storeFile missing in keystore.properties." >&2
  exit 1
fi
# Normalize escaped backslashes from Java .properties files if present
store_file_check="${store_file//\\\\/\\}"
if [ ! -f "$store_file_check" ] && [ ! -f "$store_file" ]; then
  echo "ERROR: storeFile '$store_file' not found. Pocket Server releases must be signed with the existing key." >&2
  exit 1
fi

expected_cert="$(tr -d '[:space:]' < scripts/release-cert.sha256 | tr '[:upper:]' '[:lower:]')"
if [ -z "$expected_cert" ]; then
  echo "ERROR: scripts/release-cert.sha256 is empty." >&2
  exit 1
fi

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$sdk" ] && [ -f local.properties ]; then
  sdk="$(grep -E '^sdk\.dir=' local.properties | head -n 1 | cut -d= -f2- | tr -d '\r' | sed 's/\\:/:/g; s/\\\\/\\/g')"
fi
if [ -z "$sdk" ] && [ -d "/c/Users/${USER:-$USERNAME}/AppData/Local/Android/Sdk" ]; then
  sdk="/c/Users/${USER:-$USERNAME}/AppData/Local/Android/Sdk"
fi
if [ -z "$sdk" ]; then
  echo "ERROR: Android SDK not found. Set ANDROID_HOME." >&2
  exit 1
fi

apksigner="$(find "$sdk/build-tools" -maxdepth 2 \( -name 'apksigner' -o -name 'apksigner.bat' \) 2>/dev/null | sort -V | tail -n 1)"
if [ -z "$apksigner" ]; then
  echo "ERROR: apksigner not found in $sdk/build-tools." >&2
  exit 1
fi

scripts/fetch-cloudflared.sh
./gradlew --no-daemon :app:assembleRelease

rm -rf release-output
mkdir -p release-output

shopt -s nullglob
apks=(app/build/outputs/apk/release/*.apk)
if [ "${#apks[@]}" -eq 0 ]; then
  echo "ERROR: No release APKs produced." >&2
  exit 1
fi

for apk in "${apks[@]}"; do
  base="$(basename "$apk")"
  case "$base" in
    *-unsigned.apk)
      echo "ERROR: Found unsigned APK $base; refusing to continue." >&2
      exit 1
      ;;
  esac
  cert_out="$("$apksigner" verify --print-certs "$apk")"
  actual_cert="$(echo "$cert_out" | grep -i 'certificate SHA-256 digest:' | head -n 1 | awk '{print $NF}' | tr -d '\r' | tr '[:upper:]' '[:lower:]')"
  if [ "$actual_cert" != "$expected_cert" ]; then
    echo "ERROR: Certificate mismatch for $base! Expected $expected_cert, got $actual_cert" >&2
    exit 1
  fi
  cp "$apk" "release-output/$base"
  ( cd release-output && sha256sum "$base" > "$base.sha256" )
  echo "Verified & staged: release-output/$base"
done

echo "All release APKs verified against scripts/release-cert.sha256 and written to release-output/."
