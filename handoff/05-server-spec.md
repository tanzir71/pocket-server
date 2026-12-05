# 05: HTTP server spec (rewrite of `LanHttpServer`)

Stay in Java with no server framework. Each share still listens on its own port, and cloudflared and Tailscale reach those ports exactly as they do in 1.1. The rewrite separates the HTTP core from Android storage, so that almost everything can be tested on the JVM.

## Package layout (`dev.tanzir.pocketserver.http`)

| Class | Role |
|---|---|
| `HttpServer` | Accept loop for one share and one port. Hands connections to a shared executor |
| `Connection` | Reads requests in a keep-alive loop and writes responses. Handles timeouts and limits |
| `Request`, `Response` | Parsed request (method, path, query, headers, body stream) and a response builder |
| `ChunkedInputStream` | Decodes `Transfer-Encoding: chunked` request bodies (cloudflared may send them) |
| `Router` | Sends each request to a handler based on share kind and path |
| `AuthGate` | Sessions, sign-in, guest links, Basic fallback, rate limiting, CSRF |
| `FileHandler` | GET and HEAD for files: Range, ETag, conditional requests |
| `ListingHandler` | HTML and JSON listings, search |
| `UploadHandler` | Resumable chunked uploads |
| `ZipHandler` | Streaming zip of a selection or a folder |
| `ThumbHandler` | Thumbnails with a disk cache |
| `Pages` | HTML templates (sign-in, folder, drop box, ended, errors), loaded from `assets/web/*.html` with `{{placeholders}}` and every value HTML-escaped |
| `Mime` | Extension-to-type table |
| `ShareStorage` (interface) | `list`, `stat`, `openRead`, `create`, `openWrite(offset)`, `mkdir`, `rename`, `delete`, `uniqueName`, `thumbnail` |
| `SafStorage` | Android implementation using `DocumentsContract` |
| `FileStorage` | `java.io.File` implementation, used by the JVM tests |
| `ActivityLog` | Ring buffer of 500 events per share, persisted as JSON lines in `filesDir/activity/<shareId>.jsonl`, rotated at 1 MB |

Static visitor assets live in `app/src/main/assets/web/`: `app.css`, `app.js`, `icons.svg`, and `fonts/*.woff2`. They are served under `/_ps/static/v<versionName>/…` with `Cache-Control: public, max-age=31536000, immutable`.

## Connection handling

- **Keep-alive.** HTTP/1.1 keeps connections open by default. Close a connection when:
  - the client sends `Connection: close`;
  - the connection has served 100 requests;
  - there is a protocol error.
- **Timeouts:**
  - 15 s idle between requests;
  - 30 s to read headers;
  - 60 s between body reads.
- **Limits:**
  - a request line of 8 KB;
  - headers totalling 32 KB;
  - 100 headers.

  Exceeding them returns 431 or 414, then closes the connection.
- **Executor.** One `ThreadPoolExecutor` is shared by all shares: core 4, max 48, with a `SynchronousQueue`. When it rejects work, reply `503` with `Retry-After: 5`.
- **Per client.** A client may hold at most 8 open connections, counted by client identity (see AuthGate).
- **Thermal slow-down.** When `HealthMonitor.isHot()` is true:
  - new upload sessions and zips get `503` with the page "The phone is cooling down. Try again in a few minutes.";
  - the max pool size drops to 8.
- **Responses** with a known size send `Content-Length`. Streams without a known size, such as zips, use `Transfer-Encoding: chunked`.
- **Headers on every response:**

  ```
  Server: PocketServer/2
  X-Content-Type-Options: nosniff
  Referrer-Policy: no-referrer
  ```

- **Extra headers on Pocket Server's own HTML pages**, but not on Website-kind content:

  ```
  Content-Security-Policy: default-src 'self'; img-src 'self' data: blob:; media-src 'self' blob:; style-src 'self'; script-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'
  X-Frame-Options: DENY
  ```

## Storage (`SafStorage`)

- **Listing.** List a folder with one query: `DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)`, with a projection of `COLUMN_DOCUMENT_ID`, `COLUMN_DISPLAY_NAME`, `COLUMN_MIME_TYPE`, `COLUMN_SIZE`, `COLUMN_LAST_MODIFIED` and `COLUMN_FLAGS`. Sort the results in Java. Never call `DocumentFile.listFiles()` or `findFile()` in request paths. They make one IPC call per property and are about 500× slower on big folders.
- **Path resolution.** Resolve a path to a document ID segment by segment. Keep an LRU cache of `(shareId, path) → docId` with 2,000 entries, and invalidate it on any write in that folder.
- **Validation.** Every path segment must pass `validName`: not empty, not `.` or `..`, no `/`, `\` or NUL, at most 255 bytes UTF-8. Decode percent-encoding once. A decoded segment that contains `/` is rejected.
- **Reading for Range.**
  1. Open the file with `openFileDescriptor(uri, "r")`.
  2. If `getStatSize() >= 0`, the descriptor is seekable: use its `FileChannel` and call `position(start)`.
  3. Otherwise it is a pipe: serve `200` without `Accept-Ranges`.
- **Writing at an offset.** Use `openFileDescriptor(uri, "rw")`, then call `FileChannel.position(offset)`. If the provider refuses `"rw"`, fall back to `openOutputStream(uri, "wa")` (append), which only works when the offset equals the current size.
- **Unique names.** `uniqueName(dir, name)` returns `name`, or `name (2).ext`, `name (3).ext` and so on. Uploads never overwrite.

## Auth (`AuthGate`)

- **Sessions.** The cookie is `ps_<shareId8>=<token>`, where the token is 32 random bytes in base64url. Store only `SHA-256(token)`, mapped to:

  ```
  {shareId, created, expires, guestLinkId?, uploadOnly, csrf}
  ```

  - Sessions are persisted to `filesDir/sessions/<shareId>.json` so a restart doesn't sign visitors out.
  - Each share keeps at most 500 sessions; the oldest are evicted first.
  - Cookie attributes: `HttpOnly; SameSite=Lax; Path=/; Max-Age=2592000` (30 days). Add `Secure` when the request came through Cloudflare, meaning `CF-Visitor` contains `https` or `X-Forwarded-Proto: https`.
- **Sign-in.**
  - `GET` of any HTML path without a session, on a share that has a password, returns `200` with the sign-in page (W2). There is no `WWW-Authenticate` pop-up.
  - `POST /_ps/login` with `password=…` (form-encoded):
    1. Strip spaces and compare case-insensitively against the share password in constant time (`MessageDigest.isEqual` on PBKDF2 output).
    2. On success, return `303` to the original path (`next`, which must be same-origin and start with `/`).
    3. On failure, return `200` with the error message.
- **Password storage:**
  - for display on the pass: the password encrypted with `SecretStore` (AES-GCM, Keystore);
  - for checking: `PBKDF2WithHmacSHA256`, 120,000 iterations, a 16-byte salt and a 32-byte key, stored in the share record.

  Migrate 1.1's plain-text passwords on first launch, then remove the plain-text field.
- **Basic fallback.** Still accept `Authorization: Basic <any user>:<password>`, for curl, wget and WebDAV clients. Never send a challenge on HTML routes. Send one only under `/_ps/dav/`.
- **Guest links.** `GET /g/<token>` checks that the link is not revoked, not past its time expiry, and under its download limit.
  - If it is valid, create a session with `guestLinkId`, plus `uploadOnly` if the link has it, and return `303 /`.
  - Otherwise return the "This link has ended" page with status `410`.

  Downloads through guest-link sessions increment the link's counter.
- **Rate limiting.** Keep the 1.1 rule: 10 failures per minute per client blocks that client for 15 minutes with `429`, `Retry-After: 900` and the friendly page. It applies to the login form, Basic auth and invalid guest tokens.
  - **Client identity:** use `CF-Connecting-IP` only when the socket peer is loopback, because that traffic comes from cloudflared. Otherwise use the peer IP.
  - **Log:** a `BLOCKED` activity event, with the last octet masked.
- **CSRF.**
  - Every `POST`, `PATCH` and `DELETE` except `/_ps/login` must carry the header `X-PS-CSRF: <session csrf>`. The value is embedded in pages as `<meta name="ps-csrf">`.
  - Also reject requests whose `Origin` is present and doesn't match `Host`.

## Routes

These are relative to a share's root. Paths under `/_ps/` are reserved.

### All kinds

| Method and path | Behaviour |
|---|---|
| `GET /_ps/static/v<ver>/*` | Static assets, no auth |
| `GET /_ps/login`, `POST /_ps/login`, `POST /_ps/logout` | Sign-in and sign-out |
| `GET /g/<token>` | Guest link entry |
| `GET /_ps/health` | `{"ok":true,"version":"2.0.0"}`, no auth. Used by the app to test reachability through each route |

### FOLDER

| Method and path | Behaviour |
|---|---|
| `GET /<dir>/` | HTML listing (W1). `?view=list` switches to list view, `?sort=new\|old\|name\|size` sorts. A path without a trailing slash that names a folder gets `301` to the slash form |
| `GET /<file>` | The file, with Range and conditional support (below). `?dl=1` adds `Content-Disposition: attachment` |
| `GET /_ps/api/list?path=/x&sort=new` | JSON listing (format below) |
| `GET /_ps/api/search?q=…&path=/` | Up to 200 matches on file name (case-insensitive substring, then word prefix). It walks the folder at most 8 levels deep, reads at most 20,000 entries and stops after 5 s. Keep the results as an index per share in memory for 10 minutes; any upload or rename clears it |
| `GET /_ps/thumb?path=…&s=256` | JPEG thumbnail. `s` is one of 128, 256 or 512 |
| `GET /_ps/zip?path=/dir` | Zip of a folder |
| `POST /_ps/zip` | Form field `paths` (repeatable). Zip of a selection, at most 5,000 entries |
| `POST /_ps/upload`, `PATCH /_ps/upload/<id>`, `HEAD /_ps/upload/<id>`, `DELETE /_ps/upload/<id>` | Only when uploads are allowed |
| `POST /_ps/api/mkdir` | `{path, name}`. Only when uploads are allowed |
| `POST /_ps/api/rename` | `{path, name}`. Only when delete and rename are allowed |
| `POST /_ps/api/delete` | `{paths:[…]}`. Only when delete and rename are allowed. Permanent (SAF has no trash). The web UI confirms first with "Delete 3 files from <owner>'s phone? This can't be undone." |

Upload-only guest sessions on a FOLDER share see the drop box page (W3) instead of the listing.

### DROPBOX

| Method and path | Behaviour |
|---|---|
| `GET /` | Drop box page (W3) |
| Upload routes | Allowed. Files go into the share root with unique names |
| Everything else | Listing, search, thumbnails, zip and file `GET` return `404` |

### WEBSITE

Public website traffic arrives through the single host-routed listener described in `09-website-hosting.md`, which also defines releases, clean URLs, SPA fallback, `_headers` and `_redirects`, precompressed files, cache headers, deploy routes (`/_ps/deploy`, `/_ps/preview/<n>/`) and forms (`/_ps/forms/<name>`). The table below is the minimum. Where they differ, `09` wins.

| Method and path | Behaviour |
|---|---|
| `GET /<path>` | Serves the file. A folder path serves its `index.html`. A missing file returns `404` with the folder's `404.html` if one exists, otherwise the standard error page |
| Other | There is no listing and no upload. Only `GET` and `HEAD` are allowed; anything else gets `405` |

Website content is served with its real MIME type, including `text/html`, and without Pocket Server's CSP. When the share has no password, send `Cache-Control: public, max-age=300`.

## File responses (`FileHandler`)

- **Validators:**
  - `ETag: "<size>-<lastModifiedMillis>"`
  - `Last-Modified` in IMF-fixdate format
  - `Accept-Ranges: bytes` (only when the descriptor is seekable)
- **Conditional requests.** `If-None-Match` and `If-Modified-Since` produce `304`. `If-Range` falls back to a full `200` when the validator doesn't match.
- **Ranges.** Support a single range only: `bytes=a-b`, `bytes=a-` or `bytes=-n`.
  - A satisfiable range returns `206` with `Content-Range: bytes a-b/size`.
  - A range beyond the end returns `416` with `Content-Range: bytes */size`.
  - Multiple ranges return a full `200`.
- **Copying.** Copy with a 256 KB buffer.
- **Caching.** `Cache-Control: private, max-age=0, must-revalidate`. FOLDER shares always need a session or are on LAN, so caches must never store them.
- **Active content.** In FOLDER shares, `.html`, `.htm`, `.svg`, `.xhtml` and `.xml` are always served with `Content-Disposition: attachment`. This stops visitor-uploaded HTML from running scripts with the share's cookie. Website shares are the only place HTML runs.
- **Logging.** Log a `DOWNLOAD` event when a full `200` body or a range ending at the last byte completes. Never log one per range request.

## JSON listing format

```json
{
  "share": "Family photos",
  "path": "/2026/Eid in Sylhet/",
  "canUpload": false,
  "items": [
    { "name": "Courtyard", "type": "dir", "items": 14, "mtime": 1764900000000 },
    { "name": "IMG_2041.jpg", "type": "file", "size": 4404019, "mime": "image/jpeg",
      "mtime": 1764900000000, "thumb": "/_ps/thumb?path=%2F2026%2FEid%20in%20Sylhet%2FIMG_2041.jpg&s=256" },
    { "name": "Dinner.mp4", "type": "file", "size": 197132288, "mime": "video/mp4",
      "mtime": 1764900000000, "durationMs": 134000, "thumb": "…" }
  ]
}
```

- Fill in `durationMs` only when it is cheap to get from MediaStore. Otherwise leave it out.
- `items` on a folder entry is the child count. Leave it out when the count would need an extra query for more than 200 folders.

## Resumable uploads (`UploadHandler`)

The design keeps every request under Cloudflare's 100 MB free-plan request cap, survives dropped connections and page reloads, and never overwrites a file. The header names follow tus (`Upload-Offset`, `Upload-Length`) to keep things familiar, but the protocol is deliberately small.

### `POST /_ps/upload`

Body:

```json
{ "path": "/sub/dir/", "name": "Shoot_RAW.zip", "size": 1932735283, "mtime": 1764900000000 }
```

The server does the following:

1. Checks permission and the free space on the phone. If there isn't room, it returns `507` with the page "The phone is out of space."
2. Creates any missing folders listed in `relativeDir` (for folder uploads).
3. Creates the target document with the temporary name `.<name>.pspart`.
4. Records `{id, shareId, docId, dirDocId, finalName, size, offset:0, created}` in `filesDir/uploads.json`.
5. Returns:

```json
{ "id": "u_8f…", "offset": 0, "chunk": 33554432 }
```

### `PATCH /_ps/upload/<id>`

- **Headers:** `Upload-Offset: N`, `Content-Length: ≤ 33554432`, `X-PS-CSRF`.
- **Offset mismatch:** if `N` isn't equal to the stored offset, return `409` with `Upload-Offset: <stored>`.
- **Otherwise:** write the body at `N` and return `204` with `Upload-Offset: N+len`.
- **Last chunk** (offset reaches `size`):
  1. Rename `.<name>.pspart` to `uniqueName(dir, name)`.
  2. Log an `UPLOAD` event and post a phone notification for Drop box shares: "Client uploads: Brief_v3.pdf received".
  3. Return `200 {"done":true,"name":"Shoot_RAW (2).zip"}`.

### Other upload routes

- `HEAD /_ps/upload/<id>` returns `204` with `Upload-Offset` and `Upload-Length`.
- `DELETE /_ps/upload/<id>` cancels the upload and deletes the part file.
- **Clean-up:** part files that haven't been touched for 24 h are deleted by the service on start and every 6 hours.

### Client (`app.js`)

- Upload files three at a time, each in 32 MiB slices.
- Retry a failed slice after 1 s, 2 s, 4 s, 8 s, then every 30 s while the page is open.
- After any error, `HEAD` first to get the true offset.
- Save `{id, name, size, lastModified}` in `localStorage`, so a reload offers "Resume 1 unfinished upload".
- **Folder uploads:**
  - `<input webkitdirectory>` and drag-and-drop with `webkitGetAsEntry` send `relativeDir`;
  - the server creates subfolders with `mkdir` semantics.

## Zip (`ZipHandler`)

- Stream with `java.util.zip.ZipOutputStream` and `Deflater.NO_COMPRESSION`. Media is already compressed, and level 0 needs no CRC computed in advance.
- Set the entry time from `mtime`. ZIP64 is automatic.
- The file name is `<share name> <folder or "selection">.zip`.
- Log one `ZIP` event with the number of files.
- If the client disconnects, stop reading files at once.

## Thumbnails (`ThumbHandler`)

- **Getting the image:**
  - API 29+: `ContentResolver.loadThumbnail(uri, new Size(s, s), signal)`.
  - Below 29: images use `BitmapFactory` with `inSampleSize`; video uses `MediaMetadataRetriever.getFrameAtTime(1_000_000)`.
- **Encoding:** JPEG at quality 80.
- **Cache:** `cacheDir/thumbs/<shareId>/<sha1(docId|mtime|s)>.jpg`, with an LRU cap of 200 MB.
- **Concurrency:** at most 2 thumbnails generate at once. Other requests wait for up to 10 s, then get `503`, and the client shows the icon tile.

## Mime

Use a built-in table:

| Group | Types |
|---|---|
| Images | jpg/jpeg, png, webp, gif, heic, heif, avif |
| Video | mp4, m4v, webm, mkv (`video/x-matroska`), mov (`video/quicktime`) |
| Audio | mp3, m4a, aac, flac, ogg, opus, wav |
| Documents | pdf, txt and md (`text/plain; charset=utf-8`), json, csv |
| Archives | zip, apk (`application/vnd.android.package-archive`) |
| Web (Website kind) | html, css, js (`text/javascript`), woff2, svg, ico, webmanifest |

For anything else, use `MimeTypeMap`, and finally `application/octet-stream`.

## Optional (milestone 6, only if every earlier milestone is green)

- **WebDAV, read-only,** at `/_ps/dav/`.
  - Methods: `OPTIONS` (`DAV: 1`), `PROPFIND` (Depth 0 and 1), `GET` and `HEAD`.
  - Basic auth with the share password.
  - If uploads are allowed, also `PUT` (single request up to 100 MB) and `MKCOL`.
  - `DELETE` and `MOVE` only when delete and rename are allowed.
- **Agent access** (share setting, default off). Adds `GET /llms.txt`, a plain-text description of the share and the JSON listing API, behind the same auth. It is read-only and never exposes the password.

## JVM tests (required)

Use `FileStorage` with a temp folder and a real `HttpServer` on port 0. Drive it with raw sockets for exact control. The tests must cover at least:

- **Ranges:** `206` for `0-99`, `-100` and `100-`; `416` past the end; `If-Range` mismatch returns `200`; multiple ranges return `200`.
- **Keep-alive:** two requests on one socket; `Connection: close` is honoured.
- **Conditional requests:** `304` for both `If-None-Match` and `If-Modified-Since`.
- **Sign-in:** a wrong password returns `200` with the error; the right password returns `303` plus a cookie; the cookie grants access; spaces and case don't matter.
- **Rate limiting:** 10 failures produce `429`.
- **CSRF:** a missing token returns `403`.
- **Guest links:** time expiry returns `410`; the download limit is enforced; an upload-only guest gets W3.
- **Uploads:**
  - init, three patches, finish;
  - an offset mismatch returns `409`;
  - a restarted server still resumes an upload;
  - an existing name becomes `name (2).ext`;
  - a part file never appears in listings;
  - `chunked` request bodies decode.
- **Zip:** `ZipInputStream` reads back exactly the selected names and bytes.
- **Path traversal:** `/../`, `%2e%2e`, `%2F` inside a segment, a backslash and NUL all return `400`.
- **Drop box:** listing, file `GET` and search all return `404`.
- **Website:** `/` serves `index.html`; a missing path returns `404` with `404.html`; `PUT` returns `405`.
- **Active content:** in a FOLDER share, `.html` is served with `Content-Disposition: attachment`.
- **Limits:** headers over 32 KB return `431`.
