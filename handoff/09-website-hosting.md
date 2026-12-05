# 09: Website hosting

Pocket Server is sold on three jobs, not on photo sharing: host a website, share folders and collect uploads. This file specifies the website job. Build it in milestone **M5b**, after M5 and before release.

## Positioning (use this honesty in copy)

| Use case | Who serves it better |
|---|---|
| A busy public brochure site | Free static hosts (Cloudflare Pages, GitHub Pages) have a global CDN and better uptime |
| A site that needs a server: forms that land with you, private or LAN-only pages, content already on the phone, sites bigger than free-host limits, instant updates with no build platform, no account, no business-use clauses | Pocket Server |

Pocket Server also puts Cloudflare's cache in front of public sites, so a traffic spike mostly never reaches the phone.

What we deliberately don't do:

- No PHP, Node or MySQL. The apps that bundle them are the ones users complain about: outdated runtimes, processes killed by Android, admin/admin defaults.
- No builds on the phone. People upload built output.

## Figma frames

| Frame | Node |
|---|---|
| 02 New share (Website selected) | `7:174` |
| 03 Who can open it (website on own domain, Forms on) | `7:269` |
| 04b Share detail, website | `32:572` |
| 05b Update site sheet | `32:761` |
| 10 Form messages | `32:824` |
| W4 Deploy page, desktop (owner) | `33:1089` |
| Landing "Publishing" section | `33:1307` |

## 1. Public routing: one host-routed listener

Today each share has its own port and its own tunnel ingress rule. For public shares of every kind, change this to:

- **One public web listener,** on an internal port (default 8090, loopback only). It picks the share by the `Host` header. Shares keep their own ports for LAN and Tailscale.
- **Tunnel ingress:**
  - one rule per public hostname to `http://127.0.0.1:8090`;
  - a catch-all `http_status:404`.
- **DNS:** one proxied CNAME per hostname, as now. A free zone created after 1 Sep 2024 allows only 200 DNS records, so show a warning in the domain screen at 150.
- **Unknown `Host`:** reply 404 with the error page.
- **Host header:** always set `originRequest.httpHostHeader` to the hostname on each ingress rule, so routing doesn't depend on cloudflared's default behaviour. On connect, a health request through each public hostname must echo that hostname in `/_ps/health`.

## 2. Where website files live: releases

Website shares have two content modes:

| Mode | Behaviour | Default for |
|---|---|---|
| **Releases** | Each deploy is copied into app-private storage at `filesDir/sites/<shareId>/releases/<n>/`. `filesDir/sites/<shareId>/site.json` holds `{ "live": n, "releases": [...] }`. Serving reads plain `java.io.File`, which is fast, and never touches SAF | new websites |
| **Live folder** | Serves straight from the picked SAF folder, as in 1.1. Edits on the phone go live at once | migrated shares, and anyone who picks it in Site settings |

Release rules:

- **Numbering:** release numbers only go up.
- **Release record:** `{n, createdAt, source: "phone-folder|phone-zip|browser|api|github", sourceDetail, files, bytes, sha256Index}`.
- **Publishing is atomic:** write the new `site.json` to a temp file, then rename it.
- **Keep the last 10 releases.** The number is a setting, from 3 to 30. Never delete the live release or the one before it.
- **Rollback** sets `live` to an older release. It copies nothing.
- **Changes view:** a SHA-256 index per release lets the deploy page show "3 changed, 2 added, 1 removed" against the live release.
- **Limits:**
  - 20,000 files and 1 GB per release (a warning at 500 MB);
  - symlinks refused;
  - paths validated with the same `validName` rules as the server;
  - nothing under `/_ps/`.

## 3. Ways to deploy (the "uploading from other devices" UX)

| Route | Where | How it works |
|---|---|---|
| A folder on this phone | 05b sheet | SAF tree picker. Copy into a new release. Show progress with a file count |
| A .zip file | 05b sheet | SAF document picker. Unzip into a new release. Reject zip-slip entries (`..`, absolute paths) and entries over the limits. If the zip has a single top-level folder, unwrap it |
| From your computer | 05b sheet, then W4 | Opens the deploy page at `/_ps/deploy`. It is always available on the share's LAN and Tailscale addresses. On the public hostname it exists only when "Deploy page on the internet" is turned on in Site settings, which is off by default; otherwise the public path returns 404. Sign in with the 6-digit **deploy code** shown in the sheet: valid 10 minutes, single use, giving a 2-hour deploy session. Five wrong attempts from any client void the code, and the owner gets a fresh one in the app. Then drop a folder (`webkitdirectory`, sent through the resumable upload protocol into a staging release) or a zip |
| HTTP / curl | W4 "Other ways" | `PUT /_ps/deploy` with a zip body and `Authorization: Bearer <deploy token>`. `?publish=1` publishes at once. The response is `{ "release": 15, "files": 41, "bytes": 5138022, "preview": "…/_ps/preview/15/", "live": false }`. Bodies over 95 MB must use the chunked upload API with `?deploy=1`, then `POST /_ps/deploy/<n>/publish` |
| Pull from GitHub | Site settings | The owner sets a repo, branch and folder in the repo (default `/`, also `dist`, `public` or `_site`). Every 15 minutes the app calls `GET https://api.github.com/repos/{owner}/{repo}/commits/{branch}`. If the SHA changed, it downloads the zipball for that SHA, takes the folder, and makes a release with `sourceDetail = "<branch> <sha7>"`. Auto-publish is on by default. Private repos accept an optional fine-grained token stored in `SecretStore`. No webhook in v2 |

Deploy tokens. The token API works on the public hostname too, because a 32-byte token can't be guessed:

- One deploy token per website share, created in Site settings with "Create deploy token".
- It is shown once, and stored as a SHA-256 hash.
- It can be revoked.

Preview:

- `/_ps/preview/<n>/` serves a release that isn't live, to anyone with a deploy session or the owner's app open on the LAN.
- It is always sent with `X-Robots-Tag: noindex` and `Cache-Control: private, no-store`.

Publish (W4, the 04b roll-back buttons and the app) does three things:

1. Switches `live`.
2. Purges changed URLs at Cloudflare (section 6).
3. Logs a `PUBLISHED` activity event: "Release 15 published from a browser".

## 4. Serving rules for website shares (Cloudflare Pages behaviour is the reference)

- **Clean URLs (default on):**
  - `/about` serves `about.html` or `about/index.html`;
  - `/about.html` returns 308 to `/about`;
  - a folder without a trailing slash returns 308 to the slashed path.
- **Single-page app (default off):** an unknown path with no file extension serves `/index.html` with status 200.
- **Missing pages:** serve the nearest `404.html`, walking up the folders, with status 404. If there is none, serve the standard error page.
- **`_headers` and `_redirects`** in the site root, in Cloudflare Pages format:
  - up to 100 header rules;
  - up to 2,000 static plus 100 dynamic redirects;
  - support `*` splats, `:placeholder` and status codes 301, 302, 303, 307, 308 and 200 (rewrite);
  - parse errors are shown on the deploy page and in 04b, and the line is skipped.
- **Precompressed files:** if `x.br` or `x.gz` sits next to `x` and the request's `Accept-Encoding` allows it, serve the compressed file with `Content-Encoding` and `Vary: Accept-Encoding`. Never compress on the fly; Cloudflare compresses at the edge.
- **Validators:** strong ETags in double quotes (the SHA-256 prefix from the release index), `Last-Modified`, and 304s.
- **Cache headers from the phone:**

  | Response | `Cache-Control` |
  |---|---|
  | HTML | `public, max-age=60, stale-while-revalidate=86400, stale-if-error=86400` |
  | File names with an 8+ character hex or base36 hash (`app.3f9a1c2e.js`) | `public, max-age=31536000, immutable` |
  | Other files | `public, max-age=86400, stale-while-revalidate=604800` |
  | Password-protected website shares | `private, no-store`, plus `X-Robots-Tag: noindex` |

  Never send `s-maxage` or `must-revalidate`; they disable Cloudflare's stale serving.
- **Default headers:**

  ```
  X-Content-Type-Options: nosniff
  Referrer-Policy: strict-origin-when-cross-origin
  X-Frame-Options: SAMEORIGIN
  ```

  A site's `_headers` file can override them. Don't add a CSP to website shares.
- **Large video:** if a release contains video files over 50 MB, show the media note on publish: "Cloudflare's free plan isn't meant for streaming video. Host films in a Folder share for My devices."

## 5. Forms (on by default for websites)

- **Endpoint:** `POST /_ps/forms/<name>`. `<name>` is 1–40 characters from `[a-z0-9-]`. A site uses it with `<form method="post" action="/_ps/forms/contact">`.
- **Accepts:** `application/x-www-form-urlencoded` and `multipart/form-data`, text fields only, up to 32 KB in total. File fields are rejected with 413 in v2.
- **Spam protection:**
  - a honeypot field `_gotcha`: if it's filled in, reply 200 and store nothing;
  - 5 posts per minute per client, then 429;
  - same-origin `Origin` or `Referer` required.
- **Redirect:** an optional `_redirect` field (same-origin path only). Otherwise show a small built-in page: "Thanks. Your message reached <site name>." with a link back.
- **Storage:** Android's framework SQLite, in `filesDir/forms.db`:

  ```sql
  CREATE TABLE submissions(
    id INTEGER PRIMARY KEY,
    share_id TEXT NOT NULL,
    form TEXT NOT NULL,
    created INTEGER NOT NULL,
    fields TEXT NOT NULL,        -- JSON object
    client TEXT,                 -- masked IP, e.g. 103.4.118.x
    user_agent TEXT,
    read INTEGER NOT NULL DEFAULT 0
  );
  CREATE INDEX idx_sub_share_created ON submissions(share_id, created DESC);
  ```

- **Notification** (channel "Messages"): "Portfolio: new message from Rafi Ahmed". The name comes from a field called `name`, then `email`, then "someone".
- **Inbox (screen 10):** newest first, with unread dots, tap to read, swipe to delete, and "Export as CSV" through the share sheet (columns are the union of field names across rows).
- **Retention:** keep 5,000 submissions per share. Delete the oldest read ones first.
- **Pages:** POST isn't cached by Cloudflare, and the thank-you page sends `Cache-Control: no-store`.

### "Can it support SQLite?"

Yes, in three layers:

1. **Forms**, above. They are stored in SQLite and are required in v2.
2. **Site data**, optional and still read-only in v2. The owner can drop `data/*.json` into a release and the site fetches them as static files. A writeable data API waits for layer 3.
3. **Functions**, optional, after release (milestone M8): files in `functions/` run Workers-style handlers, `export default { async fetch(request, env) {…} }`. They run on **QuickJS-ng**, embedded through JNI, inside an `android:isolatedProcess` service. Inside that service the code can't open sockets or app files, and reaches data only through IPC host APIs:
   - `env.DB`, a scoped SQLite database per share (prepared statements, 10 MB default);
   - `env.KV`;
   - `env.FORMS`;
   - `env.notify()`.

   Limits: 50 ms CPU and 64 MB per request. This adds about 1 MB per ABI. Write the design notes, but don't build it unless M0–M7 are green.

## 6. Cloudflare: cache, purge and visit counts

- **Token permissions** (update the template on screen 07). In addition to Tunnel Edit, DNS Edit and Zone Read, the token needs:
  - Zone → Cache Rules → Edit
  - Zone → Cache Purge → Purge
  - Zone → Analytics → Read
- **Cache Rule:** on connecting a domain, and whenever website hostnames change, upsert one Cache Rule named `pocket-server-sites` through the Rulesets API (`http_request_cache_settings` phase). Settings:
  - expression `(http.host in {"work.tanziro.com" …})`, listing every public Website hostname, never Folder or Drop box hostnames;
  - `cache: true`;
  - edge TTL "respect origin";
  - browser TTL "respect origin".
- **Tiered Cache and Always Online:** turn on Smart Tiered Cache for the zone if the token allows it; if the API refuses, skip it silently. Leave Always Online off, because it disables stale-while-revalidate.
- **Check the rule works:**
  1. After publishing, fetch the site's `/` twice through the public hostname.
  2. If the second response has `CF-Cache-Status: HIT`, show "Caching: working" in Site settings.
  3. If not, try a single Page Rule `work.tanziro.com/*`, set to Cache Level "Cache Everything" with origin cache control, and check again.
  4. If that still fails, show "Not cached. Every visit reaches the phone." and record it in `PROGRESS.md` under "Needs a device", since behaviour on the free plan varies.
- **Purge after publish:**
  - Up to 30 changed paths: purge their URLs with `POST /zones/{id}/purge_cache {"files": [...]}`. Include the clean-URL variants: `/about`, `/about/` and `/about.html`.
  - More than 30: purge by hostname (`{"hosts": [...]}`), which the free plan allows at 5 per minute.
  - A rollback purges by hostname.
- **Visits (04b "This week"):** read Cloudflare's GraphQL Analytics API for the website's hostname for the last 7 days: requests, plus cached requests to compute "From cache". If the API isn't available, show the phone's own count with the caption "Seen by the phone (cached visits not counted)".

## 7. App UI

- **02 New share:** Website is first in the list. Folder validation: "Needs an index.html. Found one, plus 38 other files." or the error from `03-product-spec.md`. Choosing a folder creates release 1 from it.
- **03 Who can open it, for a website:** the access group is:
  - "Password", default **off** for websites: "Off. Anyone with the address can open the site.";
  - "Forms", default on: "Form posts save to this phone and notify you.";
  - "Link expires", default off: "Never. Turn on for a temporary preview."

  Update the password rule in `03-product-spec.md`. Folder and Drop box shares with public reach still need a password or guest links. Website shares may be open.
- **04b Website detail:**
  - Pass with no password block, plus "Update site" (opens 05b) and "Pause".
  - "This week": Visits, From cache and Messages.
  - "Releases": the last three, the live one tagged "Live", the others with "Roll back". Rolling back asks: "Roll back to release 13? Visitors see it right away. Release 14 stays available."
  - "Form messages": the two newest, and "Open inbox", which opens 10.
  - "Site settings" summary, with "Edit" opening the settings screen below.
  - Addresses.
- **05b Update site:** three routes as rows (folder, zip, GitHub), then a "From your computer" block. The block shows:
  - the deploy address, with a copy icon. It is the LAN address by default, the Tailscale address when the phone isn't on Wi-Fi, or the public address when internet deploys are on;
  - the line "Deploys from the internet are off." when that setting is off;
  - a fresh 6-digit deploy code that expires after 10 minutes.
- **Site settings screen** (not drawn; use Toggle rows and Field):
  - Content mode: Releases or Live folder.
  - Clean URLs, Single-page app and Forms toggles.
  - Releases to keep.
  - Caching status, with "Check again".
  - Deploy token ("Create deploy token" or "Revoke").
  - "Deploy page on the internet" (default off).
  - "Copy instructions for a coding agent": a short plain-text guide to the token API, ready to paste into an agent's prompt. It contains no token.
  - GitHub source: repo, branch, folder, auto-publish, last checked.
  - "Delete all form messages", which needs confirmation.
- **10 Form messages:** as drawn. The footer caption is "Stored in an SQLite file on this phone. Spam is filtered with a hidden field and rate limits."
- **Activity events added:** `PUBLISHED`, `ROLLED_BACK`, `FORM` ("New message on contact"), and `GITHUB_PULL` ("Pulled gh-pages 4f2a91c").

## 8. W4 deploy page (owner, desktop; mobile collapses to one column)

- **Header:** "<site> deploys", "Signed in with a deploy code until 15:40", and Secondary "Open site".
- **Left column:**
  - **Drop area** (hairline, sunken at 35%): "Drop the built site folder or a .zip", the link "or choose files", and the caption "Nothing is built on the phone. Drop the output folder, such as dist, public or _site."
  - **New release block** (after an upload):
    - "Release 15" with a Neutral tag "Ready to check", and "41 files, 4.9 MB";
    - "3 changed, 2 added, 1 removed", then a list of paths in mono with a Changed, Added or Removed label;
    - "Preview" with the preview link;
    - Primary "Publish release 15" and Quiet "Discard";
    - caption: "Publishing switches the site in one step and clears Cloudflare's cache for changed pages."
- **Right column:**
  - **"Releases"** (last 10): the new one marked "Not published", the live one with a "Live" tag, the others with "Roll back".
  - **"Other ways to deploy":** the curl snippet, the GitHub source line, and "Make a deploy token in the app under <site>, Site settings."

## 9. Tests (JVM, required in M5b)

- **Host routing:** two hostnames go to two shares, and an unknown host returns 404.
- **Clean URLs:** 308 redirects, folder index, nearest 404.
- **SPA fallback:** on and off.
- **`_redirects` and `_headers`:** parsing and matching, including splats, placeholders, the limits, and skipping bad lines.
- **Precompressed selection:** `br` preferred to `gzip`, and `Vary` is set.
- **Cache headers:** per type, including hashed asset names.
- **Releases:**
  - create, publish and rollback;
  - publish is atomic: a crash between writing and renaming leaves the old live release;
  - retention keeps live and live−1.
- **Zip import:** zip-slip rejected, single top folder unwrapped, limits enforced.
- **Deploy auth:** code expiry and single use; token hash and revoke; a preview without a session returns 403.
- **Forms:** honeypot, rate limit, size limit, same-origin, and the `_redirect` checks. Run storage against a `FormStore` interface with a JVM implementation (`org.xerial:sqlite-jdbc` as `testImplementation` only).
- **GitHub poller:** same SHA means no release; a new SHA creates a release from the configured folder. Use a fake HTTP client and a fixture zipball.
- **Cloudflare:** Rulesets upsert payload, purge payload selection (files vs hosts) and GraphQL response parsing, against fixtures.
