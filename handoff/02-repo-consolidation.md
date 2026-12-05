# 02: Milestone 0, one public repo

**Goal:** a new public `tanzir71/pocket-server` that holds:

- the app source;
- the landing page in `/docs`, served by GitHub Pages from the branch;
- this handoff;
- releases as GitHub Release assets.

It starts with fresh, small history. Both existing repos are kept, renamed or archived, and private, so no history is lost. Nothing is deleted and no history is rewritten.

**Why a fresh repo:** the old site repo carries 78 MB of committed APKs and the app repo carries 101 MB of committed cloudflared binaries. Importing that history would make every clone about 120 MB and would publish blobs nobody needs.

## Target layout

```
pocket-server/
  README.md                 public README (see 07-landing-spec.md for tone)
  LICENSE                   Apache-2.0 full text
  NOTICE                    "Pocket Server, Copyright 2026 Tanzir" + cloudflared notice line
  THIRD_PARTY_NOTICES.md    kept, extended with Archivo, JetBrains Mono, Lucide, ZXing
  app/                      Android app (from pocket-server-android)
  build.gradle  settings.gradle  gradle.properties  gradle/  gradlew  gradlew.bat
  cloudflared-android/
    pocket_android_dns.go
    VERSION.txt             (moved from app/src/main/jniLibs/CLOUDFLARED_VERSION.txt)
    checksums.txt           "<sha256>  libcloudflared-<abi>.so" per line
  scripts/
    fetch-cloudflared.sh    downloads the 4 binaries from the build-input release, verifies SHA-256
    build-release.sh        builds signed per-ABI APKs; FAILS if the key is missing, never creates one
    publish-release.sh      gh release create + updates docs/release.json
    build-cloudflared.sh    optional: rebuild binaries from upstream (port of Build-Cloudflared.ps1)
    release-cert.sha256     SHA-256 of the existing release certificate (public, not a secret)
    Build-Cloudflared.ps1   kept; Build-Release.ps1 fixed (see 0.7); New-SigningKey.ps1 NOT imported
  docs/                     GitHub Pages root (see 07-landing-spec.md)
    index.html privacy.html styles.css app.js release.json .nojekyll assets/ fonts/
  handoff/                  this folder, including PROGRESS.md
```

## Steps

### Where you are working

The owner's machine is a **Windows PC**. Run every command in **Git Bash**, which comes with Git for Windows. Don't use PowerShell or cmd. The commands also work unchanged on macOS and Linux.

The work folder is `D:\claude-upgrade-26\pocket-server`, written `/d/claude-upgrade-26/pocket-server` in Git Bash. When you start, it contains:

```
D:\claude-upgrade-26\pocket-server\
  handoff\                 this folder (README.md, 01–09, PROGRESS.md)
  pocket-server\           local clone of the OLD site repo (tanzir71/pocket-server)
  pocket-server-android\   local clone of the app repo (tanzir71/pocket-server-android)
```

Both clones show "modified" files in `git status`. Those changes are only Windows line endings (CRLF): `git diff --ignore-cr-at-eol` shows nothing. Don't commit, reset or "fix" them. All imports below read from `origin/main` with `git archive`, never from the working trees.

Everything is done with `git` and the GitHub CLI (`gh`). There are no web dashboards and no GitHub Actions.

### 0.1 Pre-flight

```sh
export WORK=/d/claude-upgrade-26/pocket-server
export HANDOFF_DIR="$WORK/handoff"
cd "$WORK"
gh auth status                     # must show the tanzir71 account with repo scope
gh auth setup-git                  # lets git push with the gh login
git config --global user.name  >/dev/null || echo "set git user.name before continuing"
git config --global user.email >/dev/null || echo "set git user.email before continuing"
java -version                      # 17
sha256sum --version >/dev/null && echo "sha256sum ok"
test -n "$ANDROID_HOME" || echo "set ANDROID_HOME to the Android SDK (usually /c/Users/<you>/AppData/Local/Android/Sdk)"
git -C pocket-server fetch origin
git -C pocket-server-android fetch origin
```

If `gh auth status` fails, run `gh auth login` once (GitHub.com, HTTPS, browser). If it still fails, record BLOCKED in `PROGRESS.md` and stop. Every later step needs it.

### 0.2 Secret scan of everything that will be imported

Only the committed files on `origin/main` of the two clones are imported, so scan those. Also list suspicious paths across the app repo's whole history; that result is for the record only.

```sh
cd "$WORK"
for d in pocket-server-android pocket-server; do
  echo "== $d (origin/main)"
  git -C "$d" ls-tree -r --name-only origin/main | grep -iE '(\.jks|\.keystore|\.p12|\.pem|\.key)$|keystore\.properties|(^|/)\.env$' || true
  git -C "$d" grep -I -n -E 'storePassword *=|keyPassword *=|BEGIN [A-Z ]*PRIVATE KEY|Bearer [A-Za-z0-9_-]{30,}' origin/main || true
done
echo "== app repo history paths (record only)"
git -C pocket-server-android log --all --name-only --format= | sort -u | grep -iE '\.jks$|\.keystore$|keystore\.properties' || true
```

What to do with the results:

- **The tree scans find nothing:** continue.
- **The tree scans find anything:** do not copy that file. If it's a real secret, record it in `PROGRESS.md` as "needs the owner to rotate".
- **The history listing finds something:** record it in `PROGRESS.md` under "Owner decisions". It is not published, because the old repos stay private.

### 0.3 Free the name: rename the old site repo

`tanzir71/pocket-server` **already exists**. It is the old private download-site repo with the committed APKs, and the owner has decided to keep it as a private archive under a new name. Don't push into it and don't delete it. Rename it, then create the new repo under the freed name in step 0.4. The block is safe to re-run.

```sh
if gh repo view tanzir71/pocket-server-site-legacy >/dev/null 2>&1; then
  echo "Already renamed, skipping"
else
  gh repo view tanzir71/pocket-server --json description,isPrivate     # expect the old site repo, private
  gh repo rename pocket-server-site-legacy -R tanzir71/pocket-server --yes
fi
gh repo view tanzir71/pocket-server-site-legacy --json name -q .name     # prints pocket-server-site-legacy
cd "$WORK"
if [ -d pocket-server/.git ] && git -C pocket-server remote get-url origin | grep -q 'tanzir71/pocket-server\(-site-legacy\)\?\(\.git\)\?$'; then
  mv pocket-server pocket-server-site-legacy        # free the local folder name too
fi
git -C pocket-server-site-legacy remote set-url origin https://github.com/tanzir71/pocket-server-site-legacy.git
```

In step 0.4, if `gh repo view tanzir71/pocket-server` succeeds *after* the rename, the new repo was already created on an earlier run. In that case, skip `gh repo create` and run `git remote add origin https://github.com/tanzir71/pocket-server.git && git push -u origin main` instead.

The new repo is created from the command line in step 0.4, once there is something to push. It starts private and is made public in step 0.10, after the checks pass.

### 0.4 Assemble the tree

```sh
cd "$WORK"
if [ ! -d pocket-server/.git ]; then mkdir -p pocket-server && git -C pocket-server init -b main; fi
git -C pocket-server-android archive origin/main | tar -x -C pocket-server
rm -f pocket-server/scripts/New-SigningKey.ps1
mkdir -p pocket-server/cloudflared-android
mv pocket-server/app/src/main/jniLibs/CLOUDFLARED_VERSION.txt pocket-server/cloudflared-android/VERSION.txt
mkdir -p /tmp/cf
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
  mv "pocket-server/app/src/main/jniLibs/$abi/libcloudflared.so" "/tmp/cf/libcloudflared-$abi.so"
done
sha256sum /tmp/cf/*.so            # must equal the four values in VERSION.txt; stop if not
rm -rf /tmp/ps-old-site && mkdir -p /tmp/ps-old-site
git -C pocket-server-site-legacy archive origin/main | tar -x -C /tmp/ps-old-site
mkdir -p pocket-server/docs
( cd /tmp/ps-old-site && cp -R index.html privacy.html styles.css app.js release.json .nojekyll assets "$WORK/pocket-server/docs/" )
mkdir -p /tmp/ps-old-apks && cp /tmp/ps-old-site/downloads/*.apk /tmp/ps-old-site/downloads/*.sha256 /tmp/ps-old-apks/
cp -R "$HANDOFF_DIR" pocket-server/handoff
```

Append these lines to `pocket-server/.gitignore`:

```
app/src/main/jniLibs/*/libcloudflared.so
release-output/
keystore.properties
*.jks
*.keystore
```

Then complete the tree:

- Add `LICENSE` (the Apache-2.0 full text) and `NOTICE`.
- Rewrite `README.md` as the public README:
  - what it is;
  - install;
  - build from source (`scripts/fetch-cloudflared.sh` then `./gradlew :app:assembleDebug`);
  - project layout;
  - privacy;
  - licence;
  - a note that 1.x history lives in archived private repos.
- Write `cloudflared-android/checksums.txt` from `VERSION.txt`, in the format `sha256sum -c` expects.
- Add `.gitattributes` so the repo stores LF line endings even when committed from Windows:

  ```
  * text=auto eol=lf
  *.bat text eol=crlf
  *.ps1 text eol=crlf
  *.png binary
  *.jpg binary
  *.webp binary
  *.ttf binary
  *.woff2 binary
  *.jar binary
  *.so binary
  *.apk binary
  ```

- Create `scripts/check.sh` and `scripts/ship-milestone.sh` exactly as given in `08-milestones.md`. After `git add`, mark them executable for everyone who clones: `git update-index --chmod=+x scripts/*.sh gradlew`.

Make the first commit, then create the GitHub repo and push to it in one command:

```sh
cd "$WORK/pocket-server"
git add -A
git update-index --chmod=+x scripts/*.sh gradlew
git commit -m "M0: import app source (from pocket-server-android) and site (from the old pocket-server)"
gh repo create tanzir71/pocket-server --private --source . --remote origin --push \
  --description "Turn a spare Android phone into a web host, file share and drop box." \
  --homepage "https://tanzir71.github.io/pocket-server/"
git log origin/main -1 --oneline        # proves the push landed
```

From here on, every command runs inside `$WORK/pocket-server` (`D:\claude-upgrade-26\pocket-server\pocket-server`), and each milestone ends with `scripts/ship-milestone.sh` (see `08-milestones.md`). The `handoff/` copy inside the repo is now the one to update, so keep `PROGRESS.md` there.

### 0.5 Build-input release for `cloudflared`

The binaries must stay packaged as native libraries. Android 10+ blocks executing files downloaded into an app's data folder (W^X), so a download at runtime is not an option. They are stored as release assets and fetched at build time.

```sh
gh release create cloudflared-2026.8.3-ps1 /tmp/cf/*.so \
  -R tanzir71/pocket-server --prerelease --latest=false \
  --title "cloudflared 2026.8.3 (Pocket Server build input)" \
  --notes "Static cloudflared 2026.8.3 built from upstream fe70e951 plus cloudflared-android/pocket_android_dns.go. Apache-2.0. Fetched by scripts/fetch-cloudflared.sh at build time. Not an app release."
```

Write `scripts/fetch-cloudflared.sh`. It should:

- use `gh release download cloudflared-2026.8.3-ps1 -R tanzir71/pocket-server -D <tmp>` when `gh` is signed in, and otherwise fall back to `curl -fL` against the public asset URLs;
- place each file at `app/src/main/jniLibs/<abi>/libcloudflared.so`;
- verify with `sha256sum -c cloudflared-android/checksums.txt`;
- exit with an error on any mismatch.

Add a Gradle task `verifyCloudflared` that `preBuild` depends on. It checks that the four files exist and match `checksums.txt`. If not, it fails with this message: `Run scripts/fetch-cloudflared.sh first`.

### 0.6 Scripts that cannot destroy the signing key

- Edit `scripts/Build-Release.ps1`. Wherever it called `New-SigningKey.ps1`, make it throw this instead: `keystore.properties not found. Pocket Server releases must be signed with the existing key. Never create a new one.`
- Write `scripts/build-release.sh` (bash; runs in Git Bash on Windows and on macOS/Linux). It must:
  1. Refuse to run without `keystore.properties` and the `storeFile` that file names.
  2. Run `scripts/fetch-cloudflared.sh`.
  3. Run `./gradlew :app:assembleRelease`.
  4. Run `apksigner verify --print-certs` on each APK.
  5. Compare the signer's SHA-256 with `scripts/release-cert.sha256`, and fail on a mismatch.
  6. Write the APKs and `.sha256` files to `release-output/`.
- Write `scripts/publish-release.sh <version>`. It must:
  1. Run `gh release create v<version> release-output/*.apk release-output/*.sha256 --title <version> --notes-file <notes>`.
  2. Rewrite `docs/release.json` (format in `07-landing-spec.md`).
  3. Commit and push.

### 0.7 Find the existing signing key

The key was never committed. It is in the owner's old local checkout of `pocket-server-android`. Look for it:

```sh
find ~ /d /c/Users -maxdepth 5 -name keystore.properties 2>/dev/null | grep -i pocket   # the clones in $WORK do not contain it
```

**If you find it:**

1. Copy `keystore.properties` and the `storeFile` it names into the root of `$WORK/pocket-server`. Both paths are gitignored. If `storeFile` is an absolute Windows path, it can stay where it is; just check that the path still resolves.
2. Get the certificate of the published 1.1.0 APK: `apksigner verify --print-certs /tmp/ps-old-apks/pocket-server-v1.1.0.apk`.
3. Write its SHA-256 digest to `scripts/release-cert.sha256` and commit it.

**If you don't find it:** do not create a key. Still write `scripts/release-cert.sha256` from the 1.1.0 APK. Write `BLOCKED: signing key not found; release builds stay unsigned until the owner restores keystore.properties` in `PROGRESS.md` and continue.

### 0.8 Move the old releases

```sh
gh release create v1.0.0 /tmp/ps-old-apks/pocket-server-v1.0.0.apk /tmp/ps-old-apks/pocket-server-v1.0.0.apk.sha256 \
  -R tanzir71/pocket-server --title "1.0.0" --notes "Single-site release." --latest=false
gh release create v1.1.0 /tmp/ps-old-apks/pocket-server-v1.1.0.apk /tmp/ps-old-apks/pocket-server-v1.1.0.apk.sha256 \
  -R tanzir71/pocket-server --title "1.1.0" --notes "Multi-site, Tailscale and Cloudflare Tunnel routes."
```

Point `docs/release.json` at the v1.1.0 asset until 2.0.0 ships. Old `downloads/*.apk` links will return 404, and the README says so.

### 0.9 Milestone 0 checks (all must pass before going public)

```sh
cd "$WORK/pocket-server"
test ! -e .github/workflows
du -sh .git                                       # well under 10 MB
git ls-files | grep -iE '\.(jks|keystore|apk)$|keystore\.properties|libcloudflared\.so' && exit 1 || true
scripts/fetch-cloudflared.sh
./gradlew :app:assembleDebug testDebugUnitTest lintDebug
```

### 0.10 Go public and turn on Pages (branch publisher, no workflow file)

```sh
gh repo edit tanzir71/pocket-server --visibility public --accept-visibility-change-consequences
gh repo edit tanzir71/pocket-server --add-topic android --add-topic self-hosted --add-topic file-server \
  --add-topic tailscale --add-topic cloudflare-tunnel
gh api -X POST repos/tanzir71/pocket-server/pages -f "source[branch]=main" -f "source[path]=/docs" \
  || gh api -X PUT repos/tanzir71/pocket-server/pages -f build_type=legacy -f "source[branch]=main" -f "source[path]=/docs"
sleep 90; curl -fsS -o /dev/null -w "%{http_code}\n" https://tanzir71.github.io/pocket-server/     # expect 200
```

### 0.11 Archive the old repos

Do this for both `tanzir71/pocket-server-android` and `tanzir71/pocket-server-site-legacy`:

1. Replace the README with: "Archived. Pocket Server now lives at https://github.com/tanzir71/pocket-server".
2. Commit and push.
3. Run `gh repo archive <repo> --yes`.

Keep both private. Do not delete them.

```sh
gh api repos/tanzir71/pocket-server-android -q .archived        # true
gh api repos/tanzir71/pocket-server-site-legacy -q .archived    # true
```

Finally, update `handoff/PROGRESS.md` and ship the milestone:

```sh
scripts/ship-milestone.sh M0 "One public repo"
```
