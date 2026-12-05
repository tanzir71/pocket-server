#!/usr/bin/env bash
set -euo pipefail
version="${1:?Usage: scripts/publish-release.sh <version> [notes-file]}"
notes_file="${2:-}"
cd "$(git rev-parse --show-toplevel)"

REPO="tanzir71/pocket-server"
TAG="v$version"

shopt -s nullglob
apks=(release-output/*.apk)
sums=(release-output/*.sha256)
if [ "${#apks[@]}" -eq 0 ]; then
  echo "ERROR: No APKs found in release-output/. Run scripts/build-release.sh first." >&2
  exit 1
fi

if [ -n "$notes_file" ] && [ -f "$notes_file" ]; then
  gh release create "$TAG" "${apks[@]}" "${sums[@]}" -R "$REPO" --title "$version" --notes-file "$notes_file"
else
  gh release create "$TAG" "${apks[@]}" "${sums[@]}" -R "$REPO" --title "$version" --notes "Pocket Server $version release."
fi

built_at="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
python_bin=""
for cand in python3 python /c/Python313/python.exe /c/Python312/python.exe; do
  if command -v "$cand" >/dev/null 2>&1 && "$cand" --version >/dev/null 2>&1; then
    python_bin="$cand"
    break
  fi
done
if [ -z "$python_bin" ]; then
  echo "ERROR: python3/python is required to generate docs/release.json" >&2
  exit 1
fi

"$python_bin" - "$version" "$built_at" "$REPO" <<'PY'
import glob, json, os, sys

version, built_at, repo = sys.argv[1], sys.argv[2], sys.argv[3]
tag = f"v{version}"
abi_order = ["arm64-v8a", "armeabi-v7a", "x86_64", "x86", "universal"]

assets = []
for path in sorted(glob.glob("release-output/*.apk")):
    fname = os.path.basename(path)
    abi = "universal"
    for cand in abi_order:
        if f"-{cand}.apk" in fname:
            abi = cand
            break
    sha_path = path + ".sha256"
    with open(sha_path, "r", encoding="utf-8") as f:
        sha = f.read().strip().split()[0].lower()
    assets.append({
        "abi": abi,
        "file": fname,
        "url": f"https://github.com/{repo}/releases/download/{tag}/{fname}",
        "sizeBytes": os.path.getsize(path),
        "sha256": sha,
    })

assets.sort(key=lambda a: abi_order.index(a["abi"]) if a["abi"] in abi_order else 99)
primary = "arm64-v8a" if any(a["abi"] == "arm64-v8a" for a in assets) else assets[0]["abi"]

doc = {
    "name": "Pocket Server",
    "version": version,
    "minimumAndroid": "7.0",
    "builtAtUtc": built_at,
    "primary": primary,
    "releasesUrl": f"https://github.com/{repo}/releases",
    "assets": assets,
}

with open("docs/release.json", "w", encoding="utf-8", newline="\n") as f:
    json.dump(doc, f, indent=2)
    f.write("\n")
PY

git add docs/release.json
if ! git diff --cached --quiet; then
  git commit -m "Update docs/release.json for $TAG"
  git push origin main
fi
echo "Published $TAG and updated docs/release.json."
