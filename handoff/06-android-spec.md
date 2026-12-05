# 06: Android app spec

## Stack decisions

- **Language and UI:** stay on Java 17 and Android Views. Upgrade `com.google.android.material:material` to `1.14.0` and use its Material 3 Expressive theme.
  - Compose would mean rewriting everything in Kotlin, and Google's own benchmarks show no performance win.
  - The redesign fits Views with custom rows.
- **SDK levels:**
  - Keep `minSdk 24` (Android 7). The Tailscale route needs Android 8, and the UI already says so when Tailscale isn't detected.
  - Keep `compileSdk 37` and `targetSdk 37`.
- **New dependencies,** and only these:

  | Dependency | Why |
  |---|---|
  | `com.google.zxing:core:3.5.3` | QR code |
  | `androidx.print:print:1.0.0` | Printing the pass |
  | `androidx.fragment:fragment:1.8.x` | If not already pulled in by appcompat |

  Don't add an HTTP, JSON, DI or image library. Use `org.json`, `HttpURLConnection` and `BitmapFactory`.

## Package structure (`dev.tanzir.pocketserver`)

```
app/            PocketServerApp (Application), ServerState (observable singleton)
data/           ShareConfig, GuestLink, ShareRepository (AtomicFile JSON), Migration, SecretStore, PasswordHasher
http/           see 05-server-spec.md
service/        ServerService, BootReceiver, RouteMonitor, HealthMonitor, UptimeLog, Notifications
cloudflare/     CloudflareApi, CloudflareConnector, DomainProvisioner, QuickTunnel
ui/             MainActivity (+ SharesFragment, ReachFragment, HealthFragment), WelcomeActivity,
                ShareEditorActivity, ShareDetailActivity, SendPassSheet, PassFullscreenActivity,
                DomainSetupActivity, DomainManageActivity, StandbyActivity, SettingsActivity
ui/widget/      StatusLedView, PassView, ReachStripView, UptimeBarsView, ChoiceRowView, ToggleRowView
pass/           PassRenderer (View → Bitmap → PNG/print), QrBitmap (ZXing)
```

## Data model (`filesDir/shares.json`, written with `AtomicFile`)

```json
{
  "version": 2,
  "ownerName": "Tanzir",
  "shares": [{
    "id": "s_4f9c2a1b", "kind": "FOLDER", "name": "Family photos",
    "treeUri": "content://…", "folderLabel": "Pictures / Family",
    "port": 8080, "reach": "PUBLIC", "publicMode": "DOMAIN", "hostname": "photos.tanziro.com",
    "passwordOn": true, "passwordSecretRef": "share_s_4f9c2a1b_pw",
    "pwHash": "base64", "pwSalt": "base64",
    "allowUploads": false, "allowModify": false,
    "expiresAt": null, "paused": false, "createdAt": 1764900000000,
    "guestLinks": [{ "id": "g_1", "tokenHash": "base64", "label": "Clients",
                     "expiresAt": 1764986400000, "maxDownloads": null, "downloads": 3,
                     "uploadOnly": false, "revoked": false }]
  }]
}
```

- **Guest link tokens:** store only their SHA-256. Show the full link once, when it is created and copied. The detail screen lists links by label and expiry, with "Copy" disabled and "Revoke" enabled.
- **Passwords:** the display copy lives in `SecretStore` under `passwordSecretRef`. The hash is used for verification (see `05-server-spec.md`).
- **Settings** stay in SharedPreferences: `startAfterRestart`, `slowWhenHot`, `keepWifiAwake`, `theme`, `welcomeDismissed`, and `oemChecks` (a set of confirmed OEM items).

### Migration from 1.1

This runs once, and the result is written atomically.

1. **Each 1.1 site becomes a FOLDER share:**
   - Keep the same `id`, `port`, `treeUri` and `name`.
   - `folderLabel` comes from `folderName`.
   - `allowUploads` comes from `uploadsAllowed`.
   - `paused` is `!enabled`.
2. **Reach:**
   - `PUBLIC` with `DOMAIN` and the same `hostname` if `cloudflareHostname` is non-empty;
   - otherwise `TAILNET`, because 1.1 served every site on Tailscale too, so behaviour stays the same.
3. **Passwords:** encrypt the plain-text password into `SecretStore`, compute the hash, and remove the plain-text field from SharedPreferences.
4. **Cloudflare:** keep the existing tunnel ID, account and zone in `cloudflare.json`, and keep the tokens in `SecretStore`. The domain is "connected" if the tunnel token exists.
5. **Write** `shares.json`, then clear the old `sites` preference key.

Cover all of this with a JVM test, using a fake `SharedPreferences` map and a fake `SecretStore`.

## Reach enforcement

The server listens on all interfaces, as in 1.1. Each request is classified by its peer:

| Class | Peer |
|---|---|
| `LOOPBACK_TUNNEL` | Loopback with `CF-Connecting-IP` or `Cf-Ray` present (came through cloudflared) |
| `LOOPBACK_LOCAL` | Loopback without those headers (the phone's own browser) |
| `TAILNET` | 100.64.0.0/10 or fd7a:115c:a1e0::/48 |
| `LAN` | RFC 1918, 169.254/16, fe80::/10, fc00::/7 outside Tailscale's range |

Allowed classes per reach:

| Reach | Allowed classes |
|---|---|
| `LAN` | `LAN`, `LOOPBACK_LOCAL` |
| `TAILNET` | above + `TAILNET` |
| `PUBLIC` | above + `LOOPBACK_TUNNEL` |

Anything else gets `403` with the page "This share isn't open to your network." Cloudflare ingress is configured only for `PUBLIC` shares. Cover the classifier with JVM tests.

## ServerService

- **Service type:** keep the foreground service type `specialUse`, with the existing subtype text. It has no runtime cap. `dataSync` would be capped at 6 h per 24 h.
- **Running:** start when at least one share is unpaused, and stop when none are. Live reload works as in 1.1: only the changed share's `HttpServer` restarts.
- **Wake lock:** hold a partial wake lock only while the phone is plugged in, or while a connection or transfer is active. Release it 5 minutes after the last connection when on battery. This keeps an always-plugged server phone fully awake without draining a phone that has been unplugged.
- **Wi-Fi lock:** hold `WIFI_MODE_FULL_HIGH_PERF` while running, only if "Keep Wi-Fi awake" is on.
  - Don't rely on it for screen-off serving: Android's low-latency mode only applies in the foreground with the screen on.
  - The battery-optimisation exemption from the Health checklist is what keeps the network up in Doze.
- **Persistent notification** (channel "Running", low importance):
  - title "Pocket Server is running";
  - text "3 shares live" or "1 share needs attention";
  - actions "Pause all" and "Open".
- **Other notification channels:**
  - "Uploads" (default importance): "Client uploads: Brief_v3.pdf received", grouped per share.
  - "Attention" (default importance): a route failed for more than 10 minutes, a share expired, heat paused uploads, or the Nearby devices permission was revoked.
- **Boot:** `BootReceiver` listens for `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`. It starts the service if `startAfterRestart` is on and any share is unpaused. `specialUse` may be started from `BOOT_COMPLETED`; only `dataSync`, camera, media and microphone types are restricted there. Add the `RECEIVE_BOOT_COMPLETED` permission.
- **Expiry:** expired shares are paused automatically, with a notification: "Family photos expired and is now paused."
- **Clean-up:** every 6 hours, remove stale upload parts and expired sessions.

## RouteMonitor

- **When it checks:** every 5 minutes while running, and on network change. It requests `/_ps/health` for each live share over each of its routes:
  - LAN: `http://<lanIp>:<port>`;
  - Tailscale: `http://<100.x>:<port>`, if detected;
  - Public: `https://<hostname>` or the quick address.
- **LEDs:**
  - Live after any success;
  - Warn after 2 consecutive failures, with the reason on the Reach card: "Cloudflare can't reach the phone. Retrying." or "DNS not ready yet";
  - Error for permission problems.
- **Nearby devices:** with targetSdk 37, `ACCESS_LOCAL_NETWORK` is required to accept LAN connections. Check it on every start. If it's missing, mark This Wi-Fi as Error with the copy from `03-product-spec.md`.
  - **Needs a device:** whether loopback from cloudflared also needs this permission. Write the code so a failure shows up through the public health check.

## Cloudflare changes

### Token step (screen 07)

- **"Open Cloudflare"** opens Cloudflare's API-token page with a template pre-filled for these permissions:
  - Account: Cloudflare Tunnel, Edit
  - Zone: DNS, Edit
  - Zone: Zone, Read
- **Website permissions:** websites also need Cache Rules Edit, Cache Purge and Analytics Read. See `09-website-hosting.md` §6.
- **Template link:** use Cloudflare's documented token-template deep link (`dash.cloudflare.com/profile/api-tokens?permissionGroupKeys=…&name=Pocket%20Server`). Check the exact parameter names against developers.cloudflare.com. If you can't confirm them, open `https://dash.cloudflare.com/profile/api-tokens` and show the three permissions as text under the button. Record which one you used in `PROGRESS.md`.
- **Validation:**
  1. `GET /client/v4/user/tokens/verify`
  2. `GET /client/v4/zones?per_page=50&status=active`

  Each zone object provides both `zone.id` and `account.id`, so the user never types them. Show only zones the token can edit DNS on; probe this with `GET /zones/<id>/dns_records?per_page=1`.

### Provisioning

Keep 1.1's behaviour:

- one remotely managed tunnel named `pocket-server-<first 6 of a stable install id>`;
- ingress rules for every `PUBLIC`+`DOMAIN` share;
- proxied CNAMEs, never overwriting an existing record.

Extend it so that disconnecting a domain deletes only the records it created, which are tagged in the record `comment` field as `pocket-server`, and then the tunnel.

### Quick address (`QuickTunnel`)

- Run a second cloudflared child process for the one share that uses it: `libcloudflared.so tunnel --no-autoupdate --url http://127.0.0.1:<port>`.
- Read stderr until a line matches `https://[a-z0-9-]+\.trycloudflare\.com`. Publish that URL to `ServerState`. Restart with backoff.
- The address changes every time, so the pass for that share shows it with the caption "Temporary address".

### Media warning

Show it when the share has video files, detected by extension during the first listing. See the copy in `03-product-spec.md`.

## HealthMonitor (battery and heat guard)

**Inputs:**

- The sticky `ACTION_BATTERY_CHANGED`: level and scale, `plugged`, `status`, `health`, `temperature` (tenths of °C), and `EXTRA_CYCLE_COUNT` on API 34+.
- `PowerManager.getCurrentThermalStatus()` and a thermal status listener on API 29+.
- `getThermalHeadroom(10)` on API 30+, polled no more often than every 10 s.

**Outputs:**

- **`chargeLimitActive`** is inferred. It is true when:
  - the phone is plugged in;
  - the level is between 75 and 95;
  - and either `status` is `NOT_CHARGING` or `FULL`, or the level hasn't changed for 30 minutes while plugged in.

  When it's true, show "Charging paused" and add "Battery held at N%" to the status sentence.
- **`isHot`** turns on when the thermal status is `SEVERE` or worse, or the temperature is 42 °C or more. It turns off when the temperature is below 40 °C and the status is `MODERATE` or better.
  - With "Slow down when hot" on, `isHot` pauses new uploads and zips (see `05-server-spec.md`) and posts an Attention notification once per episode.
- **Heat labels:** "Cool" below 38 °C, "Warm" from 38 to 42 °C, "Hot" above 42 °C.

**"Charging stops at 80%" checklist item:** it is done when `chargeLimitActive` was observed in the last 24 h. Otherwise "Fix" opens the best charging settings screen, trying these in order:

1. Pixel: the "Charging optimization" screen.
2. Samsung: the "Battery protection" screen.
3. `Intent.ACTION_POWER_USAGE_SUMMARY`.
4. `Settings.ACTION_SETTINGS`.

Wrap every OEM intent in try/catch.

**Battery optimisation:** if `!isIgnoringBatteryOptimizations`, "Fix" fires `Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` for the package. Add the `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` permission. This is allowed because the app is distributed outside Play.

**OEM sleep item:** shown only when `Build.MANUFACTURER` matches samsung, xiaomi, redmi, poco, oneplus, oppo, realme, vivo, huawei or honor.

- Copy, per brand:

  | Brand | Copy |
  |---|---|
  | Samsung | "Samsung may put it to sleep. Add it to Never sleeping apps." |
  | Xiaomi, Redmi, Poco | "Allow Autostart and set Battery saver to No restrictions." |
  | Others | "Turn off battery optimisation for Pocket Server in your phone's battery settings." |

- "Fix" tries the known component names for that brand, as listed on dontkillmyapp.com, falling back to `ACTION_APPLICATION_DETAILS_SETTINGS`.
- Afterwards, a dialog asks "Did you add Pocket Server?" with "Yes, done" and "Not yet". "Yes, done" stores the confirmation.

## UptimeLog and recovery

- **Storage:** append events to `filesDir/uptime.jsonl`. Event types: `start`, `stop` (clean), `beat` (written every 60 s; only the newest one is kept in memory and in a single-line `heartbeat` file), `wifi_down`, `wifi_up`, `power_off`, `power_on`.
- **On service start:** if the last stop wasn't clean, record a gap from the last heartbeat to now. Name its cause:

  | Cause | When |
  |---|---|
  | "a restart" | the boot time, `currentTimeMillis - elapsedRealtime`, is later than the last heartbeat |
  | "a power cut" | `power_off` and `wifi_down` happened within 30 s of each other inside the gap |
  | "Android stopping the app" | otherwise |

- **Logging:** add a `RECOVERED` activity event to every share, and set the Health sentence.
- **Uptime %:** a day's uptime is the time the service was running with at least one route Live, divided by the time since the first start that day (capped at 24 h). Keep 30 days and compact older data into daily rows.

## Pass

- **`PassView`** inflates `view_pass.xml` to match the Figma component: radius 22, pass colour, white QR tile, mono address and password.
- **QR:** made with `QrBitmap.encode(url, sizePx)` from ZXing `QRCodeWriter`, with error correction M and a margin of 1. It always encodes the best address. It never encodes the password: putting the password in the URL would leak into browser history.
- **Exports:**
  - **Share image:** render at 1080 px wide, write it to `cacheDir/pass/<shareId>.png`, and share it through a `FileProvider` URI.
  - **Print:** `PrintHelper(SCALE_MODE_FIT)` at A6.
  - **Full screen:** `PassFullscreenActivity` raises brightness to full while visible.

## Standby screen

`StandbyActivity` behaviour:

- immersive sticky;
- `FLAG_KEEP_SCREEN_ON`;
- `screenBrightness = 0.05f`;
- black background.

Its content follows `03-product-spec.md`, and it reads `ServerState` once a minute. Every 60 s it moves the content block to a random offset inside a 48 dp box, with a 1 s alpha fade. When animator duration scale is 0, it jumps without fading. A tap finishes the activity.

## Visitor HTML templates

These live in `app/src/main/assets/web/`: `signin.html`, `folder.html`, `dropbox.html`, `ended.html`, `error.html`, `app.css`, `app.js` and `icons.svg`.

- They follow the Figma "Visitor web" page: W1 list, W1b gallery, W1c viewer, W2 and W3. They use the CSS tokens and the "Visitor web specifics" in `04-design-system.md`.
- The list is the default view. The gallery is the default for folders that are 80% or more media.
- Use native `<video controls preload="metadata">` and `<audio>` inside the viewer.
- `app.js` is plain ES2019 with no build step. It must stay under 25 KB unminified.
- The table is a real `<table>` with a `<thead>`, so it works without JS and with screen readers.
- Under 720 px it collapses as described in `03-product-spec.md`.

## Build changes (`app/build.gradle`)

```groovy
android {
  defaultConfig { versionCode 200; versionName '2.0.0' }
  splits {
    abi {
      enable true
      reset()
      include 'armeabi-v7a', 'arm64-v8a', 'x86', 'x86_64'
      universalApk true
    }
  }
}
def abiCodes = ['armeabi-v7a': 1, 'arm64-v8a': 2, 'x86': 3, 'x86_64': 4]
android.applicationVariants.all { variant ->
  variant.outputs.each { output ->
    def abi = output.getFilter(com.android.build.OutputFile.ABI)
    output.versionCodeOverride = variant.versionCode * 10 + (abi ? abiCodes[abi] : 0)
    output.outputFileName = "pocket-server-${variant.versionName}-${abi ?: 'universal'}.apk"
  }
}
```

- All version codes stay above 1.1's `2`, so updates install over 1.1. If the AGP version in use rejects `versionCodeOverride` or `outputFileName`, use its current output API and keep the same naming and codes.
- Keep `packaging.jniLibs.useLegacyPackaging = true`. cloudflared must be extracted to `nativeLibraryDir` to be executable.
- Keep `verifyCloudflared` from milestone 0.
- Fonts go in `res/font/` (see `04-design-system.md`). Use only five files:
  - Archivo Light, Regular and Medium, from the Omnibus-Type/Archivo GitHub release;
  - JetBrains Mono Regular and Medium, from the JetBrains/JetBrainsMono GitHub release.

  Add their OFL texts to `THIRD_PARTY_NOTICES.md`.
- Release R8 stays on. Add keep rules only if a test or a release build shows a need.

**Target size:** the arm64-v8a release APK should be about 11–12 MB (cloudflared is about 9–10 MB of it compressed).
