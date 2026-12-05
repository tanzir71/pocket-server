# 08: Milestones

Work through these in order. All version control is done from the terminal with `git` and `gh`. The repo is created in M0 (see `02-repo-consolidation.md`), and every milestone after that is committed and pushed to `main` with one script. Never open a pull request, never create a branch, never force-push, and never add a GitHub Actions workflow.

## How every milestone ends

1. Run the milestone's own checks, listed under it below.
2. Update `handoff/PROGRESS.md`: set the status, add notes, and record blockers and anything that needs a device. Put the milestone's tag (`m1`, `m2` and so on) in the Commit column.
3. Ship it:

```sh
scripts/ship-milestone.sh M3 "Data model and the new app UI"
```

The script runs the base checks, refuses to commit secrets or binaries, commits everything as `M3: Data model and the new app UI`, tags it `m3`, pushes both, and confirms that GitHub has the commit. If it fails, fix the cause and run it again. A milestone isn't done until the script prints `Shipped`.

In the milestones below, "the base checks" means `scripts/check.sh`.

The app must build and run at the end of every milestone, even when the old UI is still partly in place. If a milestone ends with a blocked task, ship it anyway with the status `done with blockers`, as long as the checks pass.

### `scripts/check.sh` (create in M0, exactly as written)

```bash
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
```

In M0, before the Android project has any of the new folders, `check.sh` may skip the greps for folders that don't exist yet. The `2>/dev/null` already covers that.

### `scripts/ship-milestone.sh` (create in M0, exactly as written)

```bash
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
```

### When a push fails

| Error | What to do |
|---|---|
| `Authentication failed` or `403` | Run `gh auth status` and `gh auth setup-git`, then run the script again. If it still fails, record BLOCKED in `PROGRESS.md` and stop. |
| `rejected (non-fast-forward)` | The script already pulls with rebase and retries. If the rebase conflicts, resolve the conflict, `git rebase --continue`, and run the script again. Never use `--force` on `main`. |
| `File … exceeds GitHub's file size limit` | Something large was staged. Remove it from the commit (`git rm --cached`), add it to `.gitignore`, and run the script again. APKs go to GitHub Releases, never into git. |

### Releases

APKs never go into git. In M6, `scripts/build-release.sh` builds them and `scripts/publish-release.sh 2.0.0` uploads them with `gh release create v2.0.0 …`, then commits the updated `docs/release.json` and pushes it.

---

## M0: One public repo

Follow `02-repo-consolidation.md` exactly. It creates the GitHub repo from the command line with `gh repo create --source . --push`, adds `scripts/check.sh` and `scripts/ship-milestone.sh`, and ends with `scripts/ship-milestone.sh M0 "One public repo"`. Its checks are listed there.

---

## M1: New HTTP core

**Scope:** the http package from `05-server-spec.md`, except uploads, zip, thumbnails and search.

- `HttpServer`, `Connection`, `Request`, `Response`, `ChunkedInputStream`, `Router`, `Mime` and `Pages`.
- `ShareStorage`, with `FileStorage` (for the JVM) and `SafStorage` (`DocumentsContract` queries plus a path cache).
- `FileHandler`: Range, ETag, conditional requests, and attachment-only active content in FOLDER shares.
- `AuthGate`:
  - session cookies and the sign-in page (W2 template);
  - Basic fallback, rate limiting and CSRF;
  - PBKDF2 checks.
- Visitor templates are minimal for now: a plain listing with the new CSS tokens. The full W1 comes in M2.
- `ServerService` swaps `LanHttpServer` for `HttpServer`. Delete `LanHttpServer.java` and port its useful tests.

**Checks:** the base checks, plus JVM tests for the following:

- Range: 206, 416, If-Range, multi-range.
- Keep-alive and `Connection: close`.
- Conditional requests: 304.
- Sign-in, rate limiting and CSRF.
- Path traversal.
- Chunked request bodies.
- Header limits (431).
- Active content as attachment.

---

## M2: Visitor web and file features

**Scope:**

- `UploadHandler`: resumable, never overwrites, persists across restarts, cleans up after 24 h.
- `ZipHandler`, `ThumbHandler` and search with its in-memory index.
- `GET /_ps/api/list`.
- Delete, rename and mkdir behind their flags.
- Full visitor templates and assets: W1 list, W1b gallery, W1c viewer, W2, W3, the ended page and the error pages, plus `app.css`, `app.js` (≤ 25 KB) and `icons.svg`, with the fonts in `assets/web/fonts/`.
- Guest links in the backend: tokens, expiry, download count, upload-only sessions.
- `ActivityLog` with all event types.
- DROPBOX and WEBSITE routing rules.

**Checks:** the base checks, plus:

- JVM tests for uploads (offset conflict, resume after restart, unique names, part files hidden), zip round trip, guest links (410, limits, upload-only), drop box returning 404 on reads, and website index/404/405.
- `wc -c app/src/main/assets/web/app.js` is at most 25,600.
- No external URLs in the visitor templates: `grep -E "https?://" app/src/main/assets/web/*.html` finds nothing.

---

## M3: Data model and the new app UI

**Scope:**

- `ShareConfig` v2 in `shares.json` with `AtomicFile`.
- `Migration` from 1.1, as described in `06-android-spec.md`.
- `SecretStore` for share passwords, plus `PasswordHasher`.
- The reach classifier and its enforcement.
- Design tokens:
  - `colors.xml` with a night variant;
  - TextAppearances;
  - fonts in `res/font`;
  - the theme on MDC 1.14 Expressive.
- Widgets: `StatusLedView`, `ReachStripView`, the choice, toggle, share and address rows, and `PassView` with the ZXing QR.
- Screens, laid out to match the Figma frames:
  - `WelcomeActivity` (00);
  - `MainActivity` with the bottom nav and `SharesFragment` (01);
  - `ShareEditorActivity` in two steps (02, 03), plus edit mode;
  - `ShareDetailActivity` (04);
  - `SendPassSheet` (05), with guest-link creation and pass PNG, print and full screen;
  - `SettingsActivity`.
- `ReachFragment` and `HealthFragment` may show placeholders reading "Coming in this version" until M4 and M5.

**Checks:** the base checks, plus:

- JVM tests for migration (sites to shares, plain-text password removed, reach mapping) and the reach classifier.
- A test that `QrBitmap` encodes and decodes a URL round trip with ZXing's reader.
- `grep -rn "pocket:" app/src/main/java` shows Basic auth used only in the `AuthGate` fallback.

---

## M4: Reach

**Scope:**

- `ReachFragment` (06).
- `DomainSetupActivity` (07): token, then zones, then connect.
- `DomainManageActivity`, with disconnect clean-up of records tagged `pocket-server`.
- `CloudflareApi` additions: `verifyToken`, `listZones`, DNS-permission probe, record comments.
- `QuickTunnel`.
- `RouteMonitor` with the `/_ps/health` checks and LED states.
- The Nearby devices permission flow and its error state.
- The video media warning.
- Tailscale-not-installed states.

**Checks:** the base checks, plus:

- JVM tests that parse recorded Cloudflare JSON fixtures (verify, zones, tunnel create, DNS list with comments, error envelopes). Put the fixtures in `app/src/test/resources/cloudflare/` with any IDs made up.
- A `QuickTunnel` URL extraction test against sample stderr lines.
- `RouteMonitor` state-machine tests (Live, then Warn after 2 failures, then Live).

---

## M5: Health

**Scope:**

- `HealthMonitor`: battery inference, `isHot` with hysteresis, and the thermal listener.
- The slow-down hooks into the HTTP layer.
- `UptimeLog` with recovery causes, `RECOVERED` events and daily percentages.
- `BootReceiver` and the `MY_PACKAGE_REPLACED` restart.
- Notification channels: Running, Uploads and Attention.
- `HealthFragment` (08): stats, uptime bars, the checklist with the OEM items and their confirm dialogs, and the "Slow down when hot" setting.
- `StandbyActivity` (09).
- The wake lock policy from `06-android-spec.md`.

**Checks:** the base checks, plus JVM tests (with the Android parts behind small interfaces) for:

- `chargeLimitActive` inference: plugged in at 80 and not charging gives true; unplugged gives false; a 30-minute plateau gives true.
- `isHot` hysteresis.
- Uptime percentage over synthetic event logs.
- Gap cause classification: restart, power cut, and Android stopping the app.

---

## M5b: Website hosting

**Scope:** everything in `09-website-hosting.md` except §5 layer 3 (Functions):

- the host-routed public listener;
- releases;
- all five deploy routes, and the W4 deploy page;
- serving rules;
- forms in SQLite with screen 10;
- Cloudflare cache rule, purge and visit counts;
- screens 04b and 05b, and the Site settings screen.

**Checks:** the base checks, plus every test listed in `09-website-hosting.md` §9. Add `org.xerial:sqlite-jdbc` only as a `testImplementation` dependency.

---

## M6: Release and landing

**Scope:**

- ABI splits and version codes, as in `06-android-spec.md`.
- `THIRD_PARTY_NOTICES.md` completed.
- The landing page rebuilt in `docs/` to match `07-landing-spec.md` and the Figma frame `13:2`, plus `privacy.html`, `README.md` and `og.png` (if tools allow).
- `scripts/build-release.sh`.
  - **If the signing key is present:** build, verify the certificate against `release-cert.sha256`, then `scripts/publish-release.sh 2.0.0`. That creates release `v2.0.0` with the per-ABI and universal APKs and their `.sha256` files, and updates `docs/release.json`.
  - **If the key is missing:** publish nothing. Record BLOCKED and leave `release.json` on 1.1.0.

**Checks:** the base checks, plus:

- `./gradlew :app:assembleRelease` produces 5 APKs: 4 ABIs plus universal.
- Each per-ABI APK contains exactly one `lib/<abi>/libcloudflared.so`: check with `unzip -l`.
- The arm64-v8a APK is under 15 MB.
- `docs/` checks:
  - `index.html` + `styles.css` + `app.js` are under 120 KB;
  - no `<script src="http`;
  - no external font or analytics hosts (`grep -E "fonts.googleapis|gtag|analytics|plausible"` finds nothing);
  - every `href="#…"` target exists.
- Once pushed, `curl -fsS https://tanzir71.github.io/pocket-server/release.json` returns valid JSON (`python3 -m json.tool`).

---

## M7 (optional): Extras

Do this milestone only if M0 to M6 are all green.

- WebDAV, read-only first, as in `05-server-spec.md`.
- A "Forward to an app on this phone" share. It maps a public hostname to a localhost port, so owners can run their own PHP, Node or Python from Termux behind Pocket Server's tunnel, passes and access rules. Pocket Server never ships those runtimes itself.
- "Agent access" `llms.txt`.
- IzzyOnDroid preparation:
  - `fastlane/metadata/android/en-US/` with `title.txt`, `short_description.txt` (80 characters at most: "Turn a spare phone into a private file share, drop box or website host") and `full_description.txt`;
  - an issue draft in `PROGRESS.md` that the owner can submit.
  - Don't add screenshots until real device screenshots exist.

**Checks:** the base checks, plus WebDAV `PROPFIND` JVM tests (Depth 0 and 1, auth required).

---

## M8 (optional): Functions

Build this only if M0 to M7 are all green. Workers-style `functions/*.js` on QuickJS-ng, in an `isolatedProcess` service, with the `env.DB`, `env.KV`, `env.FORMS` and `env.notify` host APIs over IPC (`09-website-hosting.md` §5).

**Checks:**
- JVM tests of the IPC protocol and limits, using a fake engine;
- an instrumented test only if an emulator happens to be available; otherwise list it under "Needs a device";
- the arm64-v8a APK stays under 15 MB.
