#!/usr/bin/env bash
# Usage: scripts/ship-milestone.sh M3 "Data model and the new app UI"
set -euo pipefail
id="${1:?milestone id, e.g. M3}"; title="${2:?milestone title}"
tag="$(echo "$id" | tr '[:upper:]' '[:lower:]')"
cd "$(git rev-parse --show-toplevel)"

test "$(git branch --show-current)" = "main" || { echo "Not on main"; exit 1; }
scripts/check.sh

git add -A
if git diff --cached --name-only | grep -E '(\.jks|\.keystore|\.p12|keystore\.properties|(^|/)\.env)$|libcloudflared\.so$|\.apk$'; then
  echo "Refusing to commit: a secret or binary is staged (listed above)"; exit 1
fi
if git diff --cached --quiet; then echo "Nothing to commit"; else git commit -m "$id: $title"; fi

if ! git push origin main; then
  git pull --rebase origin main      # someone else pushed; replay on top, never force
  git push origin main
fi
git tag -f -a "$tag" -m "$id: $title"   # tag after the push, so it points at what GitHub has
git push -f origin "refs/tags/$tag"     # a tag may move if a milestone is re-shipped; main never does

git fetch origin main --quiet
test "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" || { echo "Push did not land"; exit 1; }
echo "Shipped $id at $(git rev-parse --short HEAD) (tag $tag)"
