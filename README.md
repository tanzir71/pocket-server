# Pocket Server

Pocket Server turns a spare Android phone into a small, always-on server that hosts websites on your own domain, shares folders to browse and download, and runs drop boxes where visitors can only upload. Each share gets its own reach (This Wi-Fi, My devices through Tailscale, or Anyone with the link through Cloudflare) and a pass card with a QR code, address and password.

## Install

Download the signed APK for your phone from [GitHub Releases](https://github.com/tanzir71/pocket-server/releases) or from the [project site](https://tanzir71.github.io/pocket-server/).

Older `downloads/*.apk` links from the 1.x site are retired; every release is now hosted on GitHub Releases with matching `.sha256` checksum files.

## Build from source

Requirements: Java 17, the Android SDK (`ANDROID_HOME` set), and Git Bash (on Windows) or bash (on macOS/Linux).

```sh
scripts/fetch-cloudflared.sh
./gradlew :app:assembleDebug
```

Run unit tests and lint:

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug
```

`scripts/fetch-cloudflared.sh` downloads the four verified `cloudflared` build-input binaries into `app/src/main/jniLibs/<abi>/libcloudflared.so` and checks their SHA-256 hashes against `cloudflared-android/checksums.txt`.

## Project layout

- `app/` — Android application source (Java 17, Android Views, Material Components).
- `cloudflared-android/` — Android DNS resolver adapter (`pocket_android_dns.go`), pinned version info, and SHA-256 checksums.
- `docs/` — Public landing page served by GitHub Pages from `/docs` on `main`.
- `scripts/` — Build, verification, and release scripts.
- `handoff/` — Version 2 specifications and progress ledger.

Note: Version 1.x development history is preserved in archived private repositories (`pocket-server-android` and `pocket-server-site-legacy`).

## Privacy

Pocket Server runs no cloud service of its own and collects no analytics. Files stay on your phone, and only the folders you pick are reachable. Passwords and Cloudflare tokens are encrypted with Android Keystore. Using Tailscale or Cloudflare sends traffic through those services under their own privacy policies.

## Contributing

Issues and pull requests are welcome. There is no CLA.

## Licence

Apache License 2.0. See [LICENSE](LICENSE), [NOTICE](NOTICE), and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
