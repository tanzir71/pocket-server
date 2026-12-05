# 07: Landing page (`/docs`, GitHub Pages)

The source is Figma page "Landing", frame `Landing — 1440` (`13:2`).

**Build rules:**
- Plain HTML, CSS and a small JS file. No framework and no build step.
- Self-hosted fonts.
- No analytics, trackers or external requests at all. Links to GitHub, Tailscale and Cloudflare are fine.

The page must work without JS. JS only fills in the latest release details from `release.json`.

## Files

```
docs/
  index.html
  privacy.html            update for v2 (below)
  styles.css              tokens from 04-design-system.md as CSS variables, light + dark
  app.js                  reads release.json, fills version/size/checksum/download URL (≤ 5 KB)
  release.json            written by scripts/publish-release.sh
  .nojekyll
  fonts/                  archivo-{300,400,500}.woff2, jetbrains-mono-{400,500}.woff2 (Latin subset)
  assets/icon.svg         app icon (keep the existing one)
  assets/og.png           1200×630 share image: the pass card on the bg colour with the headline
```

To make `og.png`, write `assets/og.svg` by hand: a pass card plus the headline, drawn with `<rect>`, `<text>` and an embedded QR path. Then convert it with `rsvg-convert` or ImageMagick if either is installed. If neither is installed, ship without `og.png`, remove the `og:image` tag, and note it in `PROGRESS.md`.

## `release.json` (v2 format)

```json
{
  "name": "Pocket Server",
  "version": "2.0.0",
  "minimumAndroid": "7.0",
  "builtAtUtc": "2026-12-20T10:00:00Z",
  "primary": "arm64-v8a",
  "releasesUrl": "https://github.com/tanzir71/pocket-server/releases",
  "assets": [
    { "abi": "arm64-v8a", "file": "pocket-server-2.0.0-arm64-v8a.apk",
      "url": "https://github.com/tanzir71/pocket-server/releases/download/v2.0.0/pocket-server-2.0.0-arm64-v8a.apk",
      "sizeBytes": 11534336, "sha256": "…" }
  ]
}
```

Until 2.0.0 is published, the file describes 1.1.0, with a single universal asset pointing at the v1.1.0 release.

## Sections and copy

The order and copy below match the Figma frame. Layout and spacing follow the frame at 1440 wide: content columns at 120 px side padding and section padding of 120 px top and bottom.

### 1. Nav

- **Left:** the brand mark (pine 34 px rounded square with the server icon) and "Pocket Server".
- **Right:** links "How it works" (#kinds), "Reach" (#reach), "Privacy" (#privacy), "Source code" (GitHub repo), and a primary button "Download APK" with the download icon, linking to #install.
- **Mobile:** links collapse into a single "Menu" button that opens a simple sheet. Use a `<details>` element for this, with no JS.

### 2. Hero

**Left column (660 px):**

- **H1 (Landing/Hero, Archivo Regular 60):** "Websites, file shares and drop boxes, served from a spare phone."
- **Lead:** "Pocket Server turns an old Android phone into a small, always-on server. Publish a site on your own domain with forms that land on the phone, hand out folders with a pass, and let clients send you files. On your Wi-Fi, your own devices or the open internet, with no hosting bill."
- **Buttons:**
  - Primary "Download for Android", linking to the primary asset URL;
  - Secondary "Read the source", linking to the repo.
- **Small print:** "Version 2.0 for Android 7 and newer. 11 MB, signed, checksum on GitHub." Version and size come from `release.json`.

**Right column (540 px), built in HTML and CSS, not as an image:**

- **Phone:** a black rounded rectangle, 300×620, radius 46, with a 6 px `#3A4540` border, on the right of the art area. It shows the standby content:
  - "9:41" in Archivo Light 48 at 42% white;
  - a live LED and "4 shares live";
  - one line per job, each with a muted sub-line: "Portfolio site" (312 visits today), "Client uploads" (3 new files), "Family photos" (24 downloads), "Contact form" (2 new messages);
  - "Up 14 days. 80%, 31 °C".
- **Two passes,** stacked at the bottom left and kept clear of the headline and of the phone's text:
  - behind: a Drop box pass, "Client uploads", with a password, rotated −12°;
  - in front: the "Portfolio" website pass, "Website. Open to anyone.", with no password block, rotated −4°.

  They use the same markup as the visitor pages' pass partial.
- **Motion:** none on load. With `prefers-reduced-motion: no-preference`, the pass may settle from −8° to −5° once, over 600 ms. That is the only animation on the page.

**Mobile (below 900 px):** stack the columns. The art scales to 320 px wide, the phone goes behind and the pass in front.

### 3. Fact strip

Three columns between hairlines:

| Title | Body |
|---|---|
| "No account, no middleman" | "Visitors connect to your phone. Pocket Server runs no cloud service of its own." |
| "Locked by default" | "Every new share is read-only and needs a password until you say otherwise." |
| "Open source" | "All of it, from the phone app to this page, lives in one public repository." |

### 4. Kinds (`id="kinds"`)

- **H2:** "One phone, three jobs"
- **Lead:** "Each share is a folder on the phone with a job and an address of its own. Run as many as you like at once."

Three columns. Each has a 370×230 mini illustration built in HTML and CSS, then an icon, a title and a body:

| Kind | Title | Body |
|---|---|---|
| Website | "Website" | "Publish a folder as a site on your own domain. Contact forms save to the phone and ping you, with no third-party service." |
| Drop box | "Drop box" | "Clients and family send files straight to your phone. They never see what anyone else sent." |
| Folder | "Folder to browse" | "Photos, films and documents open in the browser. Video seeks instantly, and any selection downloads as one zip." |

The website mini illustration shows `work.tanziro.com` in its address bar.

### 4b. Publishing (Figma `33:1307`), directly after Kinds

- **H2:** "Publish like a static host. Keep the server."
- **Lead:** "Send your built site from any computer or phone. Every release is kept, and the bits a static host can't do run on the phone itself."
- **Three columns** with a hairline above each, a primary icon, a Landing/Title and a Landing/Body:

| Icon | Title | Body |
|---|---|---|
| upload | "Drop a folder or a zip" | "From the deploy page in any browser, the phone's file picker, a one-line curl, or a GitHub branch the phone checks for you." |
| refresh | "Every release kept" | "Publishing switches the whole site at once. The last ten releases stay on the phone, so going back is one tap." |
| inbox | "Forms and data on the phone" | "Contact forms save to an SQLite file on the phone and notify you. Export them as CSV whenever you like." |

- **Command line** in a sunken code box (mono): `curl -T site.zip https://work.tanziro.com/_ps/deploy -H "Authorization: Bearer $POCKET_TOKEN"`

### 5. Reach (`id="reach"`)

- **H2:** "Choose how far it travels"
- **Lead:** "Every share has one reach. Start on your Wi-Fi and widen it when you need to. None of these touch your router."

A three-stop scale: circles joined by a line. The last circle is filled primary.

| Stop | Description | Needs |
|---|---|---|
| This Wi-Fi | "Anyone on the same network as the phone." | "Needs: Nothing to set up" |
| My devices | "Your laptops and phones, privately, through Tailscale." | "Needs: A free Tailscale account" |
| Anyone with the link | "A public HTTPS address that works behind carrier NAT." | "Needs: Your domain on Cloudflare, or a temporary quick address" |

### 6. Left alone

This section uses a true black background, which is the page's one bold section.

- **H2:** "Built to sit on a shelf for months"
- **Lead:** "Phones left on a charger swell, overheat and get put to sleep by the system. Pocket Server watches for all three."
- **Three items,** each with a lamp-green icon:

| Item | Body |
|---|---|
| "Battery guard" | "Points you to your phone's own charge limit, checks it is working, and warns when the battery runs warm." |
| "Comes back by itself" | "Restarts after power cuts and reboots, reconnects its tunnel and logs the gap so you can see it happened." |
| "Standby screen" | "A dim status that drifts every minute, so a shelved phone shows it is alive without burning in." |

- **Live line:** a live LED and "Up 14 days on a 2021 Pixel 6a. One 40-second gap after a power cut." This is example copy. Keep it, but mark it in an HTML comment as illustrative.

### 7. Privacy (`id="privacy"`)

Two columns.

- **Left H2:** "Private unless you say otherwise"
- **Left lead:** "Your files stay on the phone. Only the people you hand a pass to can open them."
- **Right:** five rows, each with a check icon and a hairline divider:
  1. "Only folders you pick are reachable. Nothing else on the phone is."
  2. "New shares are read-only and need a password."
  3. "Passwords and Cloudflare tokens are encrypted with Android Keystore."
  4. "Ten wrong passwords pause sign-in for 15 minutes."
  5. "No analytics, no ads, no account, no Pocket Server cloud."

### 8. Install (`id="install"`)

- **H2:** "Install it in a minute"
- **Numbered steps,** which are a real sequence:
  1. "Download the APK on the phone": "Use the button here, or add the repository to Obtainium for automatic updates."
  2. "Allow this one install": "Android asks once whether your browser may install apps. Say yes for this file."
  3. "Create a share": "Pick a folder, choose who can open it and send them the pass."
- **Download box:**
  - "Pocket Server 2.0"
  - "For 64-bit ARM phones running Android 7 or newer. 11 MB. Other builds are on the releases page." The words "releases page" link to `releasesUrl`.
  - The SHA-256 in mono, wrapped onto two lines.
  - Buttons: "Download APK" and "Add to Obtainium". The Obtainium button uses the "add app" link format documented in Obtainium's README for `https://github.com/tanzir71/pocket-server`. Check the format there. If you can't, link to the Obtainium README and note it.
- **Developer verification note,** under the box, only once Google's rollout reaches users (keep it in place but commented out until 2027): "If Android says this app is from an unverified developer, see the install notes on GitHub."

### 9. Questions

- **H2:** "What it is, and what it isn't"
- **Two-column grid:**

| Question | Answer |
|---|---|
| "Can it host my website?" | "Yes. Connect a domain you keep on Cloudflare, drop in the folder with your site and it is live on HTTPS. Updates are one more drop, and the last few versions stay ready to roll back." |
| "Is a phone better than free hosting?" | "For a busy public brochure site, a free static host has the edge on speed and uptime. A phone wins when the site needs a server: forms, private pages, local files, offline use or simply owning the machine." |
| "Is it a backup?" | "No. It shares folders that already live on the phone. Keep a copy of anything that matters somewhere else." |
| "Can I stream films to friends over the internet?" | "Over This Wi-Fi or My devices, yes. Cloudflare's free plan isn't meant for heavy video, so the app warns you first." |
| "Do I need to open ports on my router?" | "Never. Tailscale and Cloudflare connect outward from the phone, even on carrier NAT." |
| "Which phones work?" | "Android 7 or newer, and Android 8 or newer for Tailscale. An old phone with a healthy battery and a charger is ideal." |

### 10. Footer

- **Left:** "Pocket Server is made by Tanzir at tanziro.com", where "tanziro.com" links to https://tanziro.com.
- **Right:** "Source on GitHub", "Privacy note" and "Releases".

## Behaviour and quality

- **`app.js`:**
  1. Fetch `release.json`.
  2. Fill `[data-release=version|size|sha|url]` from the primary asset.
  3. Set every download link's `href` to that asset's URL.

  If the fetch fails, the static values in the HTML, which reflect the last release, stay.
- **Breakpoints:**
  - at least 1200 px: as designed;
  - 900–1199: columns narrow;
  - below 900: single column, with H1 at 38/42, H2 at 28/34, Lead at 17/26, Body at 16/25, and section padding 72;
  - below 480: 20 px side padding.
- **Accessibility:**
  - visible focus rings (2 px primary outline, 2 px offset);
  - a skip link;
  - landmarks;
  - `alt` text on illustrations, or `aria-hidden` on purely decorative markup.
- **Dark mode:** follow `prefers-color-scheme`, using the dark tokens. The "Left alone" section stays black in both modes.
- **Rules from `04-design-system.md`:**
  - nothing heavier than `font-weight: 500`;
  - no italics;
  - no all-caps labels;
  - no middle-dot meta strings;
  - lamp green only in LEDs and the "Left alone" icons.
- **Weight:** HTML + CSS + JS together under 120 KB before compression, excluding fonts. Fonts under 250 KB total.

## `privacy.html` (v2)

Update it to say the following:

- Pocket Server runs no service of its own and collects nothing.
- The activity list (opens, downloads, uploads, blocked sign-ins) stays on the phone. It keeps the last 500 events per share, and the owner can clear it.
- Visitors' IP addresses appear only in that on-phone list, with the last part masked for blocked sign-ins.
- Using My devices or Anyone with the link sends traffic through Tailscale or Cloudflare under their own privacy policies, linked from the page.
- The Cloudflare token is stored encrypted on the phone and used only to manage the owner's tunnel and DNS records.

## README.md (repo root)

Write it in the same plain voice. The sections are:

- what it is (2 sentences);
- screenshot: none until real ones exist; do not use Figma mockups as screenshots;
- install;
- build from source;
- project layout;
- privacy;
- contributing (issues welcome; no CLA);
- licence.
