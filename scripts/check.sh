#!/usr/bin/env bash
# Base checks for every milestone. Exits non-zero on the first failure.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
fail() { echo "FAIL: $*"; exit 1; }

test ! -e .github/workflows || fail "GitHub Actions workflows are not allowed"
scripts/fetch-cloudflared.sh
./gradlew --no-daemon :app:assembleDebug testDebugUnitTest lintDebug

if grep -rniE --include='*.xml' --include='*.html' --include='*.css' --include='*.js' 'italic' \
     app/src/main/res app/src/main/assets/web docs 2>/dev/null; then fail "italics found"; fi
if grep -rnE --include='*.xml' 'textStyle="bold"|archivo_(semibold|bold|extrabold)' app/src/main/res 2>/dev/null; then fail "type heavier than Medium"; fi
if grep -rnE --include='*.css' 'font-weight: *(600|700|800|900|bold)' app/src/main/assets/web docs 2>/dev/null; then fail "type heavier than Medium"; fi
echo "Checks passed"
