# 01: Current state (audited 5 Dec 2026)

## Repo A: `tanzir71/pocket-server` (private)

This repo holds the download site plus the APK files. It has no source code. Its last commit was on 18 Nov 2026.

```
.github/workflows/pages.yml   GitHub Actions Pages deploy (must go: no Actions)
.nojekyll
README.md
index.html, privacy.html, styles.css, app.js   static site (~26 KB)
assets/app-home.png, assets/icon.svg
downloads/pocket-server-latest.apk     39.3 MB  (byte-identical copy of v1.1.0)
downloads/pocket-server-v1.1.0.apk     39.3 MB
downloads/pocket-server-v1.0.0.apk      1.4 MB
downloads/*.sha256
release.json                            version 1.1.0, versionCode 2, sha256 98601ed6…0f84
```

Problems:

- 78 MB of APKs are committed into git, and the 39 MB file appears twice.
- Pages deploys through Actions, which the owner does not allow.
- The README says the site is public at `tanzir71.github.io/pocket-server`, but the repo is private.

## Repo B: `tanzir71/pocket-server-android` (private)

This repo holds the app source. Its last commit was on 1 Sep 2026 ("Add live multi-site and remote access routes").

- **Build:** Java 17, AGP with `compileSdk 37`, `minSdk 24`, `targetSdk 37`.
- **App identity:** `applicationId io.github.tanzir71.pocketserver`, `namespace dev.tanzir.pocketserver`, versionCode 2 / versionName 1.1.0.
- **Dependencies:** appcompat 1.7.1, activity 1.11.0, core 1.17.0, documentfile 1.1.0, material 1.13.0, desugar_jdk_libs 2.1.5.
- **Size:** about 3,700 lines in total.

| File | Lines | Role |
|---|---|---|
| `LanHttpServer.java` | 589 | Hand-written HTTP/1.1 server, one instance per site |
| `ServerService.java` | 344 | Foreground service (`specialUse`), wake lock, Wi-Fi lock, starts/stops sites and cloudflared |
| `MainActivity.java` | 305 | Single scrolling screen: status, site cards, Tailscale and Cloudflare cards |
| `CloudflareApi.java` | 223 | Cloudflare REST: verify zone, create tunnel, ingress, DNS CNAMEs |
| `SiteEditorActivity.java` | 173 | Add/edit site |
| `SiteRepository.java` | 164 | Sites as a JSON array in SharedPreferences; v1.0 migration |
| `CloudflareConnector.java` | 155 | Runs `libcloudflared.so` as a child process |
| `CloudflareSettingsActivity.java` | 155 | Account ID, Zone ID, token, tunnel name |
| `ServerRuntime.java` | 123 | Runtime state shared with the UI |
| `SiteConfig.java` | 108 | id, name, treeUri, folderName, port, password, uploadsAllowed, enabled, cloudflareHostname |
| `SecretStore.java` | 88 | AES-GCM with Android Keystore, used for Cloudflare tokens only |
| `NetworkAddresses.java` | 73 | LAN and Tailscale (100.64.0.0/10, fd7a:115c:a1e0::/48) address detection |
| `CloudflareProvisioner.java` | 60 | Glue for the tunnel set-up |
| `ServerPreferences.java` | 39 | Keys |
| Tests | 83 | `LanHttpServerTest` and `SiteConfigTest` (JVM) |

Other files:

- `app/src/main/jniLibs/<abi>/libcloudflared.so`: four static `cloudflared` 2026.8.3 executables, 25–27 MB each, 101 MB in git. They are built from upstream commit `fe70e951…` plus `cloudflared-android/pocket_android_dns.go`, which supplies Android's DNS resolver. Their SHA-256 values are in `jniLibs/CLOUDFLARED_VERSION.txt`.
- `scripts/Build-Cloudflared.ps1`, `Build-Release.ps1`, `New-SigningKey.ps1`: PowerShell only. The new scripts are bash, run in Git Bash on the owner's Windows PC, so they also work on macOS and Linux.
  - **Danger:** `Build-Release.ps1` runs `New-SigningKey.ps1` whenever `keystore.properties` is missing. That would silently create a new key and break updates for every existing install.
- `THIRD_PARTY_NOTICES.md` is copied into the APK assets.

## What v1.1 does well (keep these)

- Several sites, each with its own folder, port, password, read/write switch and on/off switch.
- Live reloads: saving one site restarts only that site's listener.
- Tailscale detection. One managed Cloudflare tunnel serves all sites. Ingress and DNS are kept in sync, existing DNS records are never overwritten, and a removed site's route is cleaned up.
- Cloudflare secrets are encrypted with Keystore. App backup is disabled.
- New sites are read-only and get generated 20-character passwords. Public sites need at least 12 characters.
- Sign-in is rate-limited: 10 failures per minute per client blocks it for 15 minutes, and the client is identified by `CF-Connecting-IP` when the request arrives over loopback from cloudflared.
- Path traversal is rejected and uploads need a Content-Length.

## Defects and gaps to fix in v2

### Server (`LanHttpServer`)

1. **No HTTP Range.** Videos can't seek, and downloads can't resume.
2. **`Connection: close` on every response, with no keep-alive.** Every request needs a new TCP connection (and a new TLS round trip through Cloudflare).
3. **Uploads silently overwrite.** `openOutputStream(uri, "wt")` replaces an existing file that has the same name.
4. **One file per upload, sent as a single PUT.** There is no chunking or resume. Cloudflare's free plan rejects any request body over 100 MB, so big uploads over the public route fail.
5. **Missing file operations:** no delete, rename, zip download, search, thumbnails or JSON listing.
6. **HTTP Basic auth.** Browsers show a native pop-up, there is no sign-out, the username is fixed as `pocket`, and on LAN the password crosses plain HTTP on every request.
7. **Slow directory listing.** `DocumentFile.listFiles()` and `findFile()` make one IPC call per property, so large folders take seconds to list.
8. **Fixed thread pool of 6 per site.** Errors are swallowed without being logged.
9. **HTML is built inline in Java strings,** and the inline script has no CSP.
10. **No caching headers.** `Cache-Control: no-store` is sent everywhere, so every image is fetched again on every visit.

### App

1. **Site passwords are stored as plain text** in SharedPreferences JSON. Only the Cloudflare tokens use `SecretStore`.
2. **No restart after reboot or power loss.** There is no boot receiver.
3. **No battery or heat awareness,** even though the app is meant to run plugged in for months.
4. **No handling for the "Nearby devices" permission being denied.** With targetSdk 37, `ACCESS_LOCAL_NETWORK` is required to accept LAN connections. If it's denied, LAN visitors just time out.
5. **Hard Cloudflare set-up.** The owner has to copy an Account ID and a Zone ID by hand.
6. **No way to hand access to someone.** There is no QR code or pass, so visitors have to type the address.
7. **No activity history:** you can't see who opened what, or whether uploads arrived.
8. **39 MB universal APK.** Per-ABI APKs would be about 10–11 MB each.

### Repos and release

1. Two private repos. The APKs live in git, and the cloudflared binaries live in git.
2. Pages relies on Actions.
3. Release scripts are PowerShell only, and one of them can generate a new signing key.
