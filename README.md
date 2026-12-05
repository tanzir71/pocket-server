# Pocket Server

Pocket Server turns a spare Android phone into a small, always-on server for websites, file shares and drop boxes. Visitors connect straight to your phone over Wi-Fi, Tailscale or a Cloudflare domain with no hosting bill and no Pocket Server cloud.

## Install

Download the latest signed APK from the [GitHub Releases](https://github.com/tanzir71/pocket-server/releases) page or the [landing page](https://tanzir71.github.io/pocket-server/). You can also add this repository to [Obtainium](https://github.com/ImranR98/Obtainium) for automatic updates.

Pocket Server requires Android 7.0 (API 24) or newer, and Android 8.0 or newer for Tailscale.

## Build from source

Requirements: JDK 17 and the Android SDK (API 37).

1. Fetch the prebuilt Android `cloudflared` binaries and verify their SHA-256 checksums:
   ```bash
   scripts/fetch-cloudflared.sh
   ```
2. Build and test the debug APK:
   ```bash
   ./gradlew :app:assembleDebug testDebugUnitTest lintDebug
   ```
3. To build signed release APKs, place your `keystore.properties` in the repository root and run:
   ```bash
   scripts/build-release.sh
   ```

## Project layout

- `app/` — Android application (Java 17, Android Views, Material Components 1.14)
  - `http/` — HTTP/1.1 core, streaming Range/zip/uploads, thumbnails, auth, activity log
  - `website/` — Host-routed public listener, release manager, `_headers`/`_redirects`, SQLite forms, deploy controller, GitHub poller
  - `cloudflare/` — Cloudflare REST/GraphQL API client, tunnel & DNS sync, Quick Tunnel
  - `service/` — Route monitor, battery/thermal health monitor, uptime log, boot receiver
  - `ui/` — Activities, fragments, custom widgets and pass renderer
  - `assets/web/` — Visitor web UI, W4 deploy page and self-hosted fonts
- `cloudflared-android/` — Android DNS adapter (`pocket_android_dns.go`) and binary checksums
- `docs/` — Static landing page and privacy note published via GitHub Pages
- `scripts/` — Build, verification and release scripts

## Privacy

Pocket Server collects nothing and runs no cloud service. See [docs/privacy.html](docs/privacy.html) for full details.

## Contributing

Bug reports and pull requests are welcome. There is no CLA.

## Licence

Licensed under the [Apache License 2.0](LICENSE). Third-party notices and font licences are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
