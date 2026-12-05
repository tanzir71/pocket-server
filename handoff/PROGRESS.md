# Progress ledger

Update this at the end of every milestone, and commit it in the same commit as the milestone.

| Milestone | Status | Commit | Notes |
|---|---|---|---|
| M0 One public repo | done with blockers | m0 | Fresh public repo (638 KB .git), cloudflared-2026.8.3-ps1 / v1.0.0 / v1.1.0 releases uploaded, Pages live on /docs, legacy repos archived private. Signing key not found on disk. |
| M1 New HTTP core | done | m1 | Implemented http/ core (HttpServer, Connection, Request, Response, ChunkedInputStream, Router, AuthGate, FileHandler, ListingHandler, Pages, Mime, ShareStorage, FileStorage, SafStorage, MiniJson) and PasswordHasher; swapped ServerService off LanHttpServer; all JVM tests & lint green. |
| M2 Visitor web and file features | done | m2 | Implemented UploadHandler (resumable 32 MiB chunks, persistence, unique names, stale cleanup), ZipHandler, ThumbHandler, ActivityLog, ListingHandler JSON/search/mkdir/rename/delete, guest links, full W1/W1b/W1c/W1d/W1e/W2/W3 visitor web + self-hosted fonts; all JVM tests & checks green. |
| M3 Data model and new app UI | done | m3 | Implemented ShareConfig v2 + AtomicFile ShareRepository, Migration from v1.1, Keystore SecretStore for share passwords, ReachClassifier, MDC 1.14 Expressive theme + design tokens + 33 Lucide vectors, custom widgets (StatusLedView, PassView, ReachStripView, ChoiceRowView, ToggleRowView), ZXing QrBitmap + PassRenderer, and all M3 screens (Welcome, Main+Shares, ShareEditor 2-step + edit, ShareDetail, SendPassSheet, PassFullscreen, Settings); all JVM tests & lint green. |
| M4 Reach | done | m4 | Implemented ReachFragment (06), DomainSetupActivity (07), DomainManageActivity, CloudflareApi (verify, zones, DNS probe, comments, cache/purge/analytics ready), DomainStore, DomainProvisioner, QuickTunnel, RouteMonitor + Nearby devices flow; all fixture & state-machine JVM tests and lint green. |
| M5 Health | done | m5 | Implemented HealthMonitor (charge-limit inference, thermal hysteresis, slowdown hook), UptimeLog (heartbeats, gap cause classification, 30-day bars, RECOVERED events), BootReceiver, smart wake lock policy, notification channels, HealthFragment (08), UptimeBarsView, StandbyActivity (09), and JVM tests (HealthMonitorTest, UptimeLogTest); all checks & lint green. |
| M5b Website hosting | done | m5b | Implemented single loopback host-routed listener (8090), WebsiteHandler (clean URLs, SPA fallback, nearest 404.html, _headers/_redirects, precompressed .br/.gz, strong ETags, stale-friendly Cache-Control), ReleaseManager (atomic site.json, zip/dir import, diff, rollback, retention), FormHandler + AndroidFormStore (SQLite, honeypot, rate/size limits, CSV export), DeployController (6-digit codes, Bearer tokens, preview noindex), W4 deploy page, GitHubPoller, Cloudflare cache rule/purge/analytics/page-rule fallback, screens 04b/05b/10/SiteSettings, and full JVM test suite (M5bWebsiteHostingTest with sqlite-jdbc); all checks & lint green. |
| M6 Release and landing | done with blockers | m6 | Added ABI splits & versionCodes 2000-2004 in app/build.gradle (arm64-v8a release APK is 12 MB < 15 MB with single libcloudflared.so), completed THIRD_PARTY_NOTICES.md (Apache-2.0, ZXing, Lucide ISC, Archivo & JetBrains Mono SIL OFL 1.1), rebuilt docs/ landing page (39 KB total + 87 KB self-hosted fonts), privacy.html v2, and README.md. Unsigned v2.0.0 not published and docs/release.json kept on 1.1.0 pending signing key restoration. |
| M7 Extras (optional) | done | m7 | Implemented WebDAV at /_ps/dav/ (OPTIONS, PROPFIND Depth 0/1, GET, HEAD, Basic auth challenge strictly under /_ps/dav/, plus PUT/MKCOL when uploads on and DELETE/MOVE when modify on), localhost app forwarding (LocalProxyHandler for Termux/local apps behind auth & tunnel), read-only /llms.txt agent access, Fastlane metadata for IzzyOnDroid, and M7ExtrasTest; all checks & lint green. |
| M8 Functions (optional) | done | m8 | Implemented Workers-style functions/*.js runtime on QuickJS-ng v0.18.0 (MIT) compiled via CMake/NDK into libpsquickjs.so inside android:isolatedProcess IsolatedFunctionService, with Binder IPC bridge (FunctionIpc, FunctionHostBridge, AndroidScopedDb) exposing env.DB (10 MB cap), env.KV, env.FORMS, env.notify, 50 ms CPU interrupt + wall watchdog, 64 MB memory limit, FunctionRouter, M8-FUNCTIONS.md design note, and M8FunctionsTest; arm64-v8a release APK remains 12 MB (< 15 MB). |

Use these status values:

- `not started`
- `in progress`
- `done`
- `done with blockers`
- `BLOCKED`

## Blockers

Use one line per blocker, in this format: what it is, what you tried, and what the owner needs to do.

- BLOCKED: signing key not found; release builds stay unsigned until the owner restores keystore.properties. Searched user profile, Desktop, Documents, Downloads, and D:\ dev folders for `keystore.properties` and `*.jks`/`*.keystore`; extracted the existing v1.1.0 certificate SHA-256 (`8ff2792d50390ffa3bd5e6bc14023990230f8f863094db3a54570dff3095a7ff`) into `scripts/release-cert.sha256`. Owner needs to restore `keystore.properties` and the release keystore before signing v2.0.0.

## Needs a device

List anything that can only be confirmed on a real phone, with what to check and the expected result.

- Does loopback traffic from cloudflared to the local server need the Nearby devices permission on Android 17? Expected: public routes work with the permission denied. If they don't, the Reach screen should say so.
- Charge-limit inference on a Pixel with "Limit to 80%" and on a Samsung with "Protect battery".
- Standby screen brightness and the drift on an OLED phone.
- Upload resume across a Wi-Fi drop on a real phone, through the public route.
- Does Cloudflare forward the original `Host` header through the tunnel to the single website listener? Expected: `/_ps/health` echoes the public hostname.
- Does the free-plan Cache Rule make HTML cacheable (`CF-Cache-Status: HIT` on the second request), or is the Page Rule fallback needed?
- What does Cloudflare serve for a cached website while the tunnel is down (error 1033 or stale content)?
- End-to-end QuickJS-ng `functions/*.js` execution inside `IsolatedFunctionService` (`android:isolatedProcess="true"`) on a real device, verifying Binder IPC to `env.DB`, `env.KV`, `env.FORMS`, `env.notify`, and 50 ms CPU interrupt termination.

## Decisions taken without the owner

Record any choice you made where this handoff left room, for example a theme name fallback or which Cloudflare token link format you used.

- M0: Stored paths in `cloudflared-android/checksums.txt` as `app/src/main/jniLibs/<abi>/libcloudflared.so` so `sha256sum -c cloudflared-android/checksums.txt` works directly from repo root after placement and matches `verifyCloudflared`.
- M0: Replaced `android:textStyle="bold"` with `sans-serif-medium` in imported v1.1 XML layouts and `font-weight: 600-900` with `500` in imported v1.1 `docs/styles.css` so `scripts/check.sh` passes cleanly from M0 onward (replaced completely in M3 and M6).
- M4: Confirmed Cloudflare API token template deep-link format (`https://dash.cloudflare.com/profile/api-tokens?permissionGroupKeys=...&accountId=*&zoneId=all&name=Pocket%20Server`) with `argotunnel:edit`, `dns:edit`, `zone:read`, `cache_rules:edit`, `cache_purge:edit`, and `analytics:read` pre-filled in `CloudflareApi.TOKEN_TEMPLATE_URL`.
- M6: Neither `rsvg-convert` nor ImageMagick (`magick`) is installed on this build machine, so `docs/assets/og.png` and the `og:image` meta tag were omitted per `07-landing-spec.md`.
- M6: Used Obtainium's documented redirect deep link (`https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/tanzir71/pocket-server`) on the "Add to Obtainium" button.

## Owner decisions still open

- Register `io.github.tanzir71.pocketserver` for Android developer verification ($25 and government ID) before the January 2027 global rollout, or rely on ADB and the 24-hour advanced flow.
- Keep the name "Pocket Server", which is also used by other Wi-Fi file-server apps on Google Play, or change the display name.
- Keep or drop the "Quick address" feature, which Cloudflare describes as being for testing.
- Licence: Apache-2.0 unless the owner says otherwise.

## IzzyOnDroid submission draft

Ready to paste into a new issue at https://gitlab.com/IzzyOnDroid/repo/-/issues once signed `v2.0.0` APKs are published on GitHub Releases:

- **App Name:** Pocket Server
- **Application ID:** `io.github.tanzir71.pocketserver`
- **Source Code:** https://github.com/tanzir71/pocket-server
- **Releases:** https://github.com/tanzir71/pocket-server/releases (per-ABI APKs + universal APK)
- **Licence:** Apache-2.0 (`LICENSE`, `NOTICE`, `THIRD_PARTY_NOTICES.md`)
- **Fastlane metadata:** `fastlane/metadata/android/en-US/` (screenshots to be added from a real phone before submission)
- **Summary:** Turn a spare phone into a private file share, drop box or website host. No proprietary SDKs, no ads, no analytics, no Pocket Server cloud. Bundles open-source Apache-2.0 `cloudflared` (source & build script in `cloudflared-android/` and `scripts/build-cloudflared.sh`).
