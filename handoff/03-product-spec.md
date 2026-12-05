# 03: Product spec

## Who it's for and what it does

**Who it's for:**
- People with a spare Android phone and a charger.
- People who want to hand files to family, clients or their own laptop without a cloud account in between.
- People who want to host a small site.
- Many of them sit behind carrier NAT (common in Bangladesh) and will never touch a router.

**What it must do better than anything else:** stay up for months on a shelf without harming the battery, and make giving someone access as easy as handing them a card.

## Words used in the UI

Use these words everywhere, in the app and on the web. Never say "site", "listener", "port", "ingress" or "tunnel" in user-facing copy. The only exception is the Cloudflare set-up screen, where "token" and "DNS" are unavoidable.

| Term | Meaning |
|---|---|
| Share | One folder offered in one way, with one reach and one access setting |
| Kind | Folder, Drop box or Website |
| Reach | This Wi-Fi, My devices or Anyone with the link |
| Pass | The card with QR code, address and password for one share |
| Guest link | A link that opens a share without the password, with an expiry and optional upload-only |
| Activity | What visitors did: opens, downloads, uploads, blocked sign-ins |
| Health | Uptime, battery, heat, and the keep-running checklist |
| Standby screen | A dim, burn-in-safe status screen for a shelved phone |

## Concepts

### Share

| Field | Values | Default |
|---|---|---|
| Kind | `WEBSITE`, `FOLDER`, `DROPBOX` (shown in that order) | `WEBSITE` |
| Folder | SAF tree URI plus a display path such as `Pictures / Family` | none (required) |
| Name | 1–60 characters | the folder's display name |
| Reach | `LAN`, `TAILNET`, `PUBLIC` | `LAN` |
| Public address | `QUICK` (trycloudflare, one share at a time) or `DOMAIN` (hostname on the owner's Cloudflare zone) | `DOMAIN` if a domain is connected, otherwise `QUICK` |
| Password | on/off; 3 groups of 4 from `A–Z 2–9` without look-alikes (`K7Q4 MX2P 9TFA`) | on |
| Allow uploads | FOLDER only | off |
| Allow delete and rename | FOLDER only, needs uploads on | off |
| Expires | never, or a date | never |
| Paused | bool | false |

Rules:

- **Ports are internal.** They are auto-assigned from 8080 upward and never shown in normal UI. Show them only in "Advanced" on the share edit screen.
- **Password strength.** A Folder or Drop box share whose reach is `PUBLIC` must have a password, or be reached only through guest links. Website shares may be open, and their password defaults to off. The 12-character minimum still applies wherever a password is used. Generated passwords are 12 characters plus spaces, and visitors may type them with or without the spaces.
- **Kinds:**
  - `DROPBOX` never lists files to visitors.
  - `WEBSITE` never lists directories. The full serving and deploy behaviour is in `09-website-hosting.md`.

### Guest link

Fields:

- token: 22 base64url characters
- share id
- created
- expiry: a time, a download count, or both
- upload-only (bool)
- label (optional)
- revoked (bool)

URL format: `<share base>/g/<token>`. Opening it sets a share session cookie, with no password needed. Expired or revoked links show the "This link has ended" page.

### Pass

Every share renders a pass (Figma component `Pass`, node `6:129`). It contains:

- the share name;
- a one-line summary, for example "Browse only. Open to anyone with the link.";
- a QR code that opens the best address;
- the address, in mono;
- the password, in mono, grouped in fours.

Best address order: public, then Tailscale, then LAN.

The pass can be:

- shared as a PNG through the system share sheet;
- printed through PrintHelper on A6 portrait;
- shown full screen so someone can scan it from the phone.

If the share has no password, the password block is replaced by "No password needed".

## Screens (Figma page "App — Android")

Frames are 412×917 dp. The node IDs below are in the Figma file.

### 00 Welcome (`9:225`)

Shown on first launch, and again if there are no shares and the user never dismissed it.

- **Art:** the Pass component, rotated −4°, showing the Portfolio website pass with no password block.
- **Title:** "Run a small server from this phone"
- **Body:** "Host a website, share folders and collect files from clients. Each gets its own address and a pass you can hand out."
- **Facts**, each with an icon:
  - shield: "New shares start read-only, behind a password."
  - battery: "Made to stay plugged in, with a battery and heat guard."
  - globe: "Reach past your Wi-Fi without touching the router."
- **Primary button:** "Create your first share", which opens screen 02.
- **Quiet button:** "Look around first", which goes to 01.

### 01 Shares (`7:2`), bottom-nav tab 1

- **Device line:** `<device model> on <Wi-Fi name>`, or "Not on Wi-Fi". On the right is a settings icon that opens Settings.
- **Status title (Display):**
  - "N shares live"
  - "Starting…"
  - "Stopped"
  - "1 share live"
- **Status sentence:** "Up 14 days. Battery held at 80% and 31 °C." It is composed from uptime, battery and heat. When the battery is not held at a limit, say "Battery at 64% and 31 °C."
- **Reach strip:** three columns: This Wi-Fi, My devices, Internet. Each shows an icon, an LED, a label and a sub-line:
  - This Wi-Fi: the LAN IP.
  - My devices: "Tailscale", or "Off".
  - Internet: the domain, "Quick address", or "Off".

  Tapping the strip opens the Reach tab. LED states:

  | LED | Meaning |
  |---|---|
  | Live | reachable |
  | Idle | not set up |
  | Warn | set up but failing |
  | Error | blocked, for example the Nearby devices permission is denied |

- **Section head:** "Shares" with "N of M live" on the right.
- **Share rows** (component `Share row`):
  - Kind icon: folder, inbox or website.
  - Name.
  - Meta, built from reach and state, for example:
    - "Anyone with the link"
    - "My devices. 3 new files today"
    - "Website on tanziro.com/work"
    - "This Wi-Fi. Paused"
  - LED.
  - Chevron. Tapping the row opens 04.
- **Floating "New share" button,** bottom right, above the nav.
- **Empty state:** the list is replaced by "No shares yet. Pick a folder to share it on this Wi-Fi in a few seconds." with a primary "New share" button.

The server runs whenever at least one share is unpaused. There is no global start/stop button. Pausing every share stops the service. Settings has "Stop everything", which pauses all shares.

### 02 New share: what (`7:174`)

- **App bar:** "New share".
- **Question:** "What are you sharing?", answered with three `Choice row` options, in this order:
  - "Website": "Serves the folder as a site. Forms on it save to this phone."
  - "Folder to browse": "Visitors open, stream and download files."
  - "Drop box": "Visitors can only upload. They never see other files."

  Website is drawn selected in Figma.
- **Field "Folder on this phone":** tapping it opens the SAF tree picker. Helper text: "Pocket Server can only open the folder you pick."
- **Field "Name":** pre-filled from the folder. Helper text: "Shown to visitors at the top of the page."
- **Footer:** "Step 1 of 2" and the primary button "Choose who can open it". The button is disabled until a folder is picked.
- **Website validation:** if Website is picked and the folder has no `index.html`, show this inline error under the folder field: "This folder has no index.html. Pick another folder or add one."

### 03 New share: who (`7:269`)

- **App bar:** "Who can open it".
- **Reach choice rows:**
  - "This Wi-Fi": "People on the same Wi-Fi as this phone."
  - "My devices": "Your phones and laptops signed in to Tailscale."
    - If Tailscale isn't detected, the row stays selectable and shows this helper: "Tailscale isn't on. Install it, sign in, then come back." Below it is a quiet button, "Get Tailscale", which opens the Play listing or `https://tailscale.com/download/android`.
  - "Anyone with the link": "A public HTTPS address that works behind any router."
- **When Anyone is selected,** a segmented control appears with "Quick address" and "My domain".
  - **Quick address** shows a note: "A temporary trycloudflare.com address. It changes every time the server restarts and is meant for quick tests." Only one share at a time may use it. If another share already uses it, show: "Family photos already uses the quick address. Pause it or connect a domain."
  - **My domain** shows the field "Address", in mono, pre-filled as `<share-slug>.<zone>`. Its helper text is "Pocket Server adds the DNS record for you." If no domain is connected, it shows a "Connect a domain" button that opens 07.
- **Access group** (`Toggle row` components):
  - "Password": "Visitors type it once per browser."
  - "Allow uploads": "Visitors can add files and folders." Folder kind only. Hidden for Drop box (always on) and Website (always off).
  - "Link expires": "Stops working after 7 days." Tapping the text opens a date picker.
- **Footer:** "Step 2 of 2" and the primary button "Start sharing".
  - On success, go to 04 for the new share and show the snackbar "Family photos is live".
- **Video warning:** if the kind is Folder, the reach is public with My domain, and the folder holds video files, show this amber note once: "Cloudflare's free plan isn't meant for streaming video. Share films over This Wi-Fi or My devices."

### 04 Share detail, folder (`9:299`, scrolling)

Website shares use their own detail screen, 04b (`32:572`), specified in `09-website-hosting.md`.

- **App bar:** the share name. The overflow menu has:
  - "Edit"
  - "Change password"
  - "Show pass full screen"
  - "Delete share", which needs confirmation: "Delete Family photos? Visitors lose access. Files on the phone stay where they are."
- **Pass** component, filled in for this share.
- **Actions:**
  - Primary "Send pass" opens 05.
  - Secondary "Pause". It toggles to "Resume", and the pass header then shows the Idle LED and "Paused".
- **Addresses:** one `Address row` per reach that is currently available. Each row has a copy icon that shows the snackbar "Address copied".
- **Access summary** rows:
  - Password: "On. Changed 3 days ago"
  - Uploads: "Off"
  - Expires: "12 Dec, in 7 days" or "Never"
  - Guest links: "2 active"

  "Edit" on the section head opens the share editor, which is screens 02 and 03 in edit mode on one scrolling screen.
- **Activity:** the last 20 events, newest first. Each event has an icon, a sentence and a sub-line of "<device> on <route>, <time ago>".
  - Device comes from the User-Agent: Phone, Tablet, Laptop or Computer.
  - Route comes from the client address:
    - Cloudflare `CF-Connecting-IP` present: "the internet"
    - 100.64/10 or Tailscale IPv6: "Tailscale"
    - otherwise: "this Wi-Fi"
  - For blocked sign-ins, show the IP with the last octet masked, for example "103.4.118.x".

  Event types and their sentences:

  | Event | Sentence |
  |---|---|
  | `OPEN` | "Opened the share" (at most once per session per hour) |
  | `DOWNLOAD` | "IMG_2041.jpg downloaded" |
  | `ZIP` | "24 files downloaded as one zip" |
  | `UPLOAD` | "Brief_v3.pdf uploaded" |
  | `BLOCKED` | "Wrong password 10 times. Blocked for 15 min" |
  | `GUEST_LINK_USED` | "Guest link 'Clients' opened" |
  | `RECOVERED` | "Server back after a restart" or "after a power cut" (when the last heartbeat is more than 2 minutes before the boot time) |

### 05 Send pass sheet (`9:491`)

A bottom sheet.

- **Title:** "Send pass".
- **Intro:** "Share the pass card, or make a guest link that opens without the password."
- **Three tiles:**
  - "Pass image": PNG, opens the share sheet.
  - "Copy address".
  - "Print pass".
- **"New guest link" section:**
  - **"Stops working after"** chips: 1 hour, 1 day (default), 7 days, 10 downloads. Pick exactly one.
  - **Toggle "Upload-only":** "Guests can add files but not see any." Shown for the Folder kind only.
  - **Link preview,** in mono.
  - **Primary button "Create and copy link":** creates the link, copies it, shows "Guest link copied", and closes the sheet.

### 06 Reach (`10:406`), bottom-nav tab 2

- **Title:** "Reach".
- **Intro:** "How far your shares can travel. Each share picks one of these."
- **This Wi-Fi card:** LED, "Home Wi-Fi at 192.168.0.24. Visitors scan the pass instead of typing." Tapping it copies the address.
  - **Error state,** when Nearby devices is denied: Error LED, "Android is blocking visitors on this Wi-Fi. Allow Nearby devices for Pocket Server." and a primary "Allow" button. The button requests the permission, or opens app settings once it has been permanently denied.
  - **Not on Wi-Fi:** Idle LED, "Not connected to Wi-Fi."
- **My devices card:** "Tailscale is on as 100.84.12.7. Private and encrypted, free for up to 6 people." Tapping it opens the Tailscale app.
  - **Not detected:** Idle LED, "Install Tailscale and sign in. Then every share can reach your own devices privately." and a quiet button "Get Tailscale".
- **Anyone with the link card:** "Works even when your provider uses carrier NAT. No router settings needed." It has two rows:
  - **"My domain"** with a tag:
    - "Connected" (primary tone) when the tunnel is up;
    - "Connecting…";
    - "Not set up".

    Tapping it opens 07, or manage-domain when a domain is already connected. Manage-domain shows the zone, the tunnel name, every hostname with its share, and the "Disconnect domain" button. Disconnecting removes the DNS records it created and then deletes the tunnel.
  - **"Quick address"** with the tag "For testing". Tapping it shows the current quick address, if one is running, and which share uses it.
- **Amber media note:** shown while any share uses My domain: "Cloudflare's free plan isn't meant for streaming video. Share films over This Wi-Fi or My devices."

Do not use port forwarding, UPnP or a direct IPv6 server as a route. Do not mention them in the UI.

### 07 Use my domain (`10:513`)

This replaces the old Account ID / Zone ID form. The steps are a real sequence, so the numbered markers are correct here.

- **Intro:** "Connect a domain you manage on Cloudflare. Pocket Server creates the tunnel and the DNS records, and never overwrites records you already have."
- **Step 1, "Create a token":** "Opens Cloudflare with Tunnel and DNS edit permissions already filled in." Button: "Open Cloudflare". After it has been tapped once, the label becomes "Open Cloudflare again". It opens Cloudflare's token-creation URL with the permission template pre-filled; see `06-android-spec.md`.
- **Step 2, "Paste the token":** a field showing the masked value. On paste, call `GET /user/tokens/verify`, then `GET /zones?per_page=50`.
  - Success helper: "Checked. Stored encrypted on this phone only."
  - Error messages:
    - "That token isn't valid. Copy it again from Cloudflare."
    - "This token can't edit DNS. Create it again with the template."
    - "No domains found. Add a domain to Cloudflare first."
- **Step 3, "Pick a domain":** "This token can edit N domains." It is followed by radio rows listing the zone names, in mono. The account ID comes from the zone object, so the user never types it.
- **Footer primary button:** "Connect <zone>". It creates or reuses the tunnel named `pocket-server-<device-short-id>`, then returns to Reach with "tanziro.com connected".

### 08 Health (`10:593`), bottom-nav tab 3

- **Title:** "Health".
- **Sentence:**
  - normally: "Up 14 days, 6 hours."
  - after a recovery, add: "Came back by itself after a power cut 6 hours ago." (or "…after a restart…")
- **Battery stats** in three columns:

  | Column | Main value | Sub-line |
  |---|---|---|
  | Charge | level % | "Charging paused", "Charging" or "On battery" |
  | Heat | °C | "Cool" below 38, "Warm" 38–42, "Hot" above 42 |
  | Battery | EXTRA_HEALTH as Good, Overheating, Cold, Dead or Failing | "412 cycles" on Android 14+ (`EXTRA_CYCLE_COUNT`), otherwise blank |

- **Uptime card:** "Last 30 days" with "99.6% up". It shows 30 day bars, primary colour when the day had more than 99% uptime and amber otherwise. The caption names the largest gap: "One 40-second gap on 21 Nov: power cut."
- **"Keep running" checklist,** with "N of M done":

  | Item | Done when |
  |---|---|
  | "Battery use set to Unrestricted" | `PowerManager.isIgnoringBatteryOptimizations` |
  | "Starts again after a restart" | the setting "Start after restart" is on (default on) |
  | "Charging stops at 80%" | inferred, see `06-android-spec.md` |
  | OEM item (Samsung, Xiaomi, OnePlus, Oppo/Realme/vivo, Huawei) | can't be read; the user taps "Fix", which deep-links to the OEM screen, then "I did this" in a confirm dialog |
  | "Nearby devices allowed for Wi-Fi visitors" | the permission is granted |

  The Samsung OEM item reads: "Samsung may put it to sleep. Add it to Never sleeping apps." Items that are not done get a quiet "Fix" button.
- **Standby row:** "Standby screen keeps a dim, burn-in-safe status on a shelved phone." and a secondary "Start" button, which opens 09.
- **Setting "Slow down when hot"** (default on, a row under the checklist): "Pauses uploads and zips above 42 °C until the phone cools."

### 09 Standby (`10:724`)

- **Look:** true black, full screen, immersive, keep-screen-on, with screen brightness forced low (`WindowManager.LayoutParams.screenBrightness = 0.05`).
- **Content:**
  - the time in Archivo Light 56 at 42% white;
  - Live LED and "3 shares live" at 60%;
  - one line per job with news, at 38%, for example "312 visits to Portfolio today" and "3 new files in Client uploads, 2 form messages";
  - "Up 14 days. 80%, 31 °C" at 38%.
- **Burn-in protection:** the whole block drifts to a random offset within a 48 dp box every 60 seconds, with a 1 s fade.
- **Exit:** a tap anywhere exits.
- **Footer hint:** shown for the first 10 seconds only: "Tap to wake. The text moves a little every minute so the screen never burns in."
- **Errors:** if any share errors, the LED turns Warn and the line reads "1 share needs attention".

### Settings (not drawn; use the same components)

- "Start after restart" (default on)
- "Slow down when hot" (default on)
- "Keep Wi-Fi awake" (default on)
- "Theme": System, Light or Dark
- "Stop everything"
- "Export settings" (JSON without secrets)
- "About and licences"
- "Version 2.0.0"

## Visitor web (Figma page "Visitor web")

All visitor pages are server-rendered HTML with one shared CSS file and one small JS file, both served from `/_ps/static/`. There is no framework. Browsing and downloading must work without JS. JS adds upload, multi-select, zip, search, the viewer and view switching.

**Tone:** a quiet file index, not an app.

- White page and hairline dividers.
- Small radii: 8 for controls, 4 for thumbnails.
- 36 px controls and a dense table.
- No coloured badge tiles, no pills, no floating bars, no dashed borders.
- Real thumbnails carry the colour. The photos in Figma are generated stand-ins, not app assets.

### W1 Folder share, desktop list (`23:122`), the default view

- **Header:** 64 px with a hairline below.
  - Left: the share name (App/Title M) followed on the same baseline by "from <owner first name>'s phone" (Web/Row, muted). Use "from a phone" when no owner name is set.
  - Right: a search field (260×36, radius 8, 1 px line border, placeholder "Search this share") and `Web/Button` Secondary "Download all" with the archive icon, which zips the current folder.
  - When uploads are allowed, a `Web/Button` Primary "Upload" replaces "Download all", and "Download all" moves to the toolbar overflow.
- **Toolbar:** 60 px.
  - Left: a breadcrumb: `Family photos / 2026 / Eid in Sylhet`. The separators are "/" in the line colour, earlier segments are muted links, and the last segment is App/Label in ink.
  - Right, with nothing selected: "48 items, 1.2 GB" (muted), a Quiet "Newest first" button that cycles through Newest first, Oldest first, Name and Size, a 1 px divider, and the view toggle (list and grid, 32 px squares; the active one gets a sunken fill, radius 6).
  - Right, with a selection: "3 selected, 10.9 MB" (muted), Primary "Download as zip" with the download icon, and Quiet "Clear". These replace the item count and sort button inline. Selection never appears as a floating bar.
- **Table:**
  - A header row of 36 px, hairlines above and below, App/Caption muted labels: checkbox, Name, Kind, Size (right-aligned), Modified.
  - Rows use the `Web/File row` component: 52 px, a hairline below, a 16 px checkbox, a 32 px thumbnail (radius 4), Name (Web/Row, ink, truncated), Kind (muted), Size (right-aligned, muted) and Modified (muted).
  - Column widths: Kind 140, Size 90, Modified 140, and Name takes the rest.
  - Thumbnails show the server image for photos and videos, and a 16 px muted icon on sunken for folders and other files.
  - Hover gives the row a sunken background. Selected rows get primary-soft at 30% and a checked box.
  - Clicking a row opens it. Clicking the checkbox (or Space on a focused row) selects it, and Shift-click selects a range.
- **Footer:** caption text. Left: "Showing 10 of 48 items, 1.2 GB". Right: "Served by Pocket Server".
- **Paging:** load more rows with infinite scroll in pages of 100. Without JS, show "Next 100" links.
- **Mobile, under 720 px:**
  - The header shows only the name and a search icon button.
  - The table drops the Kind and Modified columns; the size moves under the name as a caption.
  - The selection actions go into a full-width toolbar row.

### W1d Uploading, desktop (`27:195`), and W1e drag to upload (`27:460`)

These apply to a Folder share with "Allow uploads" on, and to anyone signed in to it, including the owner from their own laptop or another phone.

**Header:** Primary "Upload" (upload icon) sits next to Secondary "Download all". Upload opens the system file picker. Holding Alt while clicking, or using the small menu next to it, picks a folder instead (`webkitdirectory`).

**Dragging files over the window (W1e):** the table area becomes the drop target. It gets a 1.5 px primary border, radius 8, surface at 86% over the rows, and a centred upload icon with this copy:
- "Drop to upload into <current folder name>"
- "Folders keep their structure. Existing files are never replaced."

Dropping a folder recreates its subfolders.

**Upload panel (W1d):** pinned bottom-right, 380 wide, radius 8, 1 px line border and a soft shadow. The shadow is the one exception to the no-shadow rule.
- **Head:**
  - "Uploading to <folder>", with Quiet "Hide" on the right, which collapses the panel to its head;
  - "N of M sent. About X minutes left." The estimate uses the last 30 s of throughput.
- **Rows:** name and size, a 2 px progress line while sending, and a status:

  | Status | Look |
  |---|---|
  | "Sent" | primary, with a check |
  | "62%. Picks up again if the connection drops" | muted |
  | "Saved as Notes v2 (2).pdf, that name was taken" | muted |
  | "Waiting" | muted |
  | "Failed. Try again" | brick, with a link to retry |

- **Foot:** Quiet "Cancel the rest".
- **Finishing:** when every file is sent, the head reads "5 files uploaded". The panel closes by itself after 6 s, and the new files appear in the table marked "Just now" in the Modified column.

**Leaving or reloading the page mid-upload:** the browser's leave-page warning appears. After a reload, the panel offers "Resume 1 unfinished upload".

**Phones:** the same page on a phone shows "Upload" in the header menu, which opens the native picker (photos, files or camera). The panel becomes a bottom sheet at full width.

### W1b Photo folder, desktop gallery (`23:314`)

- **When it's shown:** this is the default when 80% or more of a folder's files are images or videos. The toggle remembers the choice per share in `localStorage`.
- **Header and toolbar:** the same as W1. The grid toggle is active.
- **Grid:**
  - 3 columns at 1280 px (auto-fill with a 320 px minimum), 6 px gaps, tiles at 4:3, radius 4, the image cropped to fill, and no captions.
  - Video tiles show a small chip at the bottom left with the video icon and the duration, white on ink at 62%.
  - On hover, a 96 px bottom shade (ink from 0 to 60%) shows the file name in white App/Label, plus a checkbox at the top left.
  - Tiles that haven't loaded yet are plain sunken rectangles, with no spinner or shimmer.
- Clicking a tile opens the viewer (W1c).

### W1c Photo viewer, desktop (`22:249`), using the dark tokens

- **Page:** full-window overlay on the dark `bg` token.
- **Top bar:** 60 px.
  - Left: close (x) and the file name (App/Label), followed by "4.2 MB, 22 Nov at 06:41" (muted).
  - Right: "2 of 48" (muted) and Secondary "Download".
- **Stage:** the image fitted inside the remaining space with no frame, plus previous and next buttons (40 px circles on `surface`).
- **Video and audio:** shown in the same viewer with native `<video controls>` and `<audio controls>`. Seeking relies on Range support.
- **Hint:** "Arrow keys to move between photos. Esc to close." in caption text. Hide it after the first use, remembered in `localStorage`.
- **Keyboard:** left and right arrows move between files, Esc closes, D downloads.

### W2 Sign in, mobile (`22:278`)

Shown when the share has a password and no valid session. The desktop version is the same column, centred at 360 px wide.

- **Heading:**
  - an 18 px muted lock icon;
  - the share name (App/Title L);
  - "Shared from <owner>'s phone. Enter the password from your pass." (App/Body S, muted).
- **Form:**
  - "Password" (App/Label);
  - a 44 px input, radius 8, 1 px border in ink at 35%, value in Code/Address;
  - helper text: "Spaces and capitals don't matter.";
  - a full-width 44 px Primary button: "Open".
- **Errors:** replace the helper text with a brick-coloured caption:
  - wrong password: "That password doesn't match. Check the pass and try again."
  - blocked: "Too many tries from this network. Try again in 15 minutes."
- **Footer:** a small live LED and "Served from an Android phone by Pocket Server".
- **Session:** the session lasts 30 days. There is no "remember me" checkbox.

### W3 Drop box, mobile (`22:305`)

- **Heading:**
  - "Drop box" (App/Caption, muted; plain text, not a pill);
  - "Send files to <owner>" (App/Display);
  - "Files go straight to <owner>'s phone. Others using this link can't see them." (App/Body S, muted).
- **Drop area:**
  - sunken at 35%, 1 px line border, radius 8, 32 px vertical padding;
  - a 20 px muted upload icon, "Drop files here" (App/Body), and "or choose files" (App/Label, primary), which opens the file picker. Folder upload is also supported.
- **Caption under the area:** "Large files go up in parts and resume if your connection drops."
- **Uploads list:**
  - Head: "Uploads", with "1 of 3 sent" on the right.
  - Rows: name (Web/Row) and size (caption), a 2 px progress line (track `line`, bar `primary`) while sending, and a status caption:

    | Status | Look |
    |---|---|
    | "Sent" | primary, with a 14 px check |
    | "46%. Picks up again if interrupted" | muted |
    | "Waiting" | muted |
    | "Renamed to Brief (2).pdf, a file with that name was already there" | muted |

- **Footer:** "This link works until 12 Dec.", shown only when there is an expiry.

### Ended page

Shown for an expired or revoked share or guest link. It uses the W2 layout, without the form.

- **Title:** "This link has ended"
- **Body:** "Ask <owner> for a new pass or link."

### Error pages

Error pages use the same shell, with one short sentence that says what happened and what to do:

| Status | Message |
|---|---|
| 404 | "That file or folder isn't here anymore." |
| 403 | "This share doesn't allow that." |
| 500 | "The phone couldn't finish that. Try again in a moment." |
