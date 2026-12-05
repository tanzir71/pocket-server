package dev.tanzir.pocketserver.website;

import dev.tanzir.pocketserver.http.FileHandler;
import dev.tanzir.pocketserver.http.FileStorage;
import dev.tanzir.pocketserver.http.Mime;
import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.Request;
import dev.tanzir.pocketserver.http.Response;
import dev.tanzir.pocketserver.http.ShareDescriptor;
import dev.tanzir.pocketserver.http.ShareStorage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Serves static websites following Cloudflare Pages rules:
 * clean URLs, SPA fallback, nearest 404.html, _headers/_redirects,
 * precompressed .br/.gz selection, strong ETags, and stale-friendly Cache-Control.
 */
public final class WebsiteHandler {
    private static final int COPY_BUFFER_SIZE = 256 * 1024;
    // Matches filenames containing an 8+ char hex or base36 hash segment like app.3f9a1c2e.js or chunk-a1b2c3d4.css
    private static final Pattern HASHED_ASSET_PATTERN =
            Pattern.compile(".*[._-](?:[0-9a-f]{8,}|(?=[a-z0-9]{8,}[._-])[a-z0-9]*[0-9][a-z0-9]*)[._-][^./]+$",
                    Pattern.CASE_INSENSITIVE);

    private final ReleaseManager releaseManager;
    private volatile boolean liveFolderMode;
    private volatile int cachedRulesRelease = -1;
    private volatile long cachedRulesStamp = -1L;
    private volatile SiteRules cachedRules = SiteRules.empty();

    public WebsiteHandler(ReleaseManager releaseManager, boolean liveFolderMode) {
        this.releaseManager = releaseManager;
        this.liveFolderMode = liveFolderMode;
    }

    public void setLiveFolderMode(boolean liveFolderMode) {
        this.liveFolderMode = liveFolderMode;
    }

    public List<String> currentParseErrors(ShareStorage liveStorage) {
        if (liveFolderMode || releaseManager == null) {
            return loadRulesFromStorage(liveStorage, -1).parseErrors;
        }
        ReleaseManager.SiteManifest m = releaseManager.loadManifest();
        if (m.live() <= 0) return List.of();
        File dir = releaseManager.releaseDir(m.live());
        if (!dir.isDirectory()) return List.of();
        try {
            return loadRulesFromStorage(new FileStorage(dir), m.live()).parseErrors;
        } catch (IOException e) {
            return List.of();
        }
    }

    public Response handleLive(Request request, ShareDescriptor share, ShareStorage liveStorage, Pages pages) throws IOException {
        if (!liveFolderMode && releaseManager != null) {
            ReleaseManager.SiteManifest m = releaseManager.loadManifest();
            if (m.live() > 0) {
                ReleaseManager.ReleaseMeta meta = releaseManager.findRelease(m.live());
                File dir = releaseManager.releaseDir(m.live());
                if (dir.isDirectory()) {
                    Map<String, String> shaIdx = meta != null ? meta.sha256Index() : Collections.emptyMap();
                    return serveFromStorage(request, request.rawPath, share, new FileStorage(dir), shaIdx, m.live(), false, pages);
                }
            }
        }
        return serveFromStorage(request, request.rawPath, share, liveStorage, Collections.emptyMap(), -1, false, pages);
    }

    public Response handlePreview(Request request, String strippedRawPath, int releaseNumber,
                                  ShareDescriptor share, Pages pages) throws IOException {
        if (releaseManager == null) return pages.renderStandardError(share, 404);
        ReleaseManager.ReleaseMeta meta = releaseManager.findRelease(releaseNumber);
        File dir = releaseManager.releaseDir(releaseNumber);
        if (meta == null || !dir.isDirectory()) {
            return pages.renderStandardError(share, 404);
        }
        return serveFromStorage(request, strippedRawPath, share, new FileStorage(dir),
                meta.sha256Index(), releaseNumber, true, pages);
    }

    public Response serveFromStorage(
            Request request,
            String rawPath,
            ShareDescriptor share,
            ShareStorage storage,
            Map<String, String> sha256Index,
            int releaseCacheKey,
            boolean preview,
            Pages pages
    ) throws IOException {
        if (!"GET".equalsIgnoreCase(request.method) && !"HEAD".equalsIgnoreCase(request.method)) {
            return pages.renderError(share, 405, "405", "Method not allowed.");
        }
        List<String> segments = ShareStorage.parseAndValidatePath(rawPath);
        String normalizedPath = ShareStorage.joinPath(segments);
        if (normalizedPath.startsWith("/_ps/")) {
            return pages.renderStandardError(share, 404);
        }

        SiteRules rules = loadRulesFromStorage(storage, releaseCacheKey);

        // 1. Evaluate _redirects before file lookup
        SiteRules.RedirectMatch redir = rules.matchRedirect(normalizedPath);
        if (redir != null) {
            if (redir.status() == 200) {
                // Internal rewrite
                rawPath = redir.target();
                segments = ShareStorage.parseAndValidatePath(rawPath);
                normalizedPath = ShareStorage.joinPath(segments);
            } else {
                Response r = Response.redirect(redir.status(), redir.target());
                applyHeaders(r, normalizedPath, share, rules, preview, false, null);
                return r;
            }
        }

        // Never expose _headers or _redirects files directly
        if ("/_headers".equals(normalizedPath) || "/_redirects".equals(normalizedPath)) {
            return serveNotFound(request, normalizedPath, share, storage, sha256Index, rules, preview, pages);
        }

        // 2. Clean URLs redirects
        if (share.cleanUrls && !preview) {
            if ("/index.html".equals(normalizedPath)) {
                Response r = Response.redirect(308, appendQuery("/", request.queryString));
                applyHeaders(r, normalizedPath, share, rules, false, false, null);
                return r;
            }
            if (normalizedPath.endsWith("/index.html")) {
                String parent = normalizedPath.substring(0, normalizedPath.length() - "index.html".length());
                Response r = Response.redirect(308, appendQuery(parent, request.queryString));
                applyHeaders(r, normalizedPath, share, rules, false, false, null);
                return r;
            }
            if (normalizedPath.endsWith(".html") && normalizedPath.length() > 5) {
                ShareStorage.Entry htmlEntry = storage.stat(normalizedPath);
                if (htmlEntry != null && !htmlEntry.isDir()) {
                    String clean = normalizedPath.substring(0, normalizedPath.length() - 5);
                    Response r = Response.redirect(308, appendQuery(clean, request.queryString));
                    applyHeaders(r, normalizedPath, share, rules, false, false, null);
                    return r;
                }
            }
        }

        // 3. Resolve target file
        ShareStorage.Entry resolved = null;
        if ("/".equals(normalizedPath)) {
            resolved = statFile(storage, "/index.html");
        } else if (rawPath.endsWith("/")) {
            resolved = statFile(storage, normalizedPath + "/index.html");
        } else {
            ShareStorage.Entry exact = storage.stat(normalizedPath);
            if (exact != null && !exact.isDir()) {
                resolved = exact;
            } else if (share.cleanUrls) {
                ShareStorage.Entry cleanHtml = statFile(storage, normalizedPath + ".html");
                if (cleanHtml != null) {
                    resolved = cleanHtml;
                } else if (exact != null && exact.isDir()) {
                    // Folder without trailing slash -> 308 to slashed path
                    String target = ShareStorage.percentEncodePath(normalizedPath) + "/";
                    Response r = Response.redirect(308, appendQuery(target, request.queryString));
                    applyHeaders(r, normalizedPath, share, rules, preview, false, null);
                    return r;
                }
            } else if (exact != null && exact.isDir()) {
                String target = ShareStorage.percentEncodePath(normalizedPath) + "/";
                Response r = Response.redirect(308, appendQuery(target, request.queryString));
                applyHeaders(r, normalizedPath, share, rules, preview, false, null);
                return r;
            }
        }

        // 4. SPA fallback: unknown path with no file extension -> /index.html with 200
        if (resolved == null && share.spaMode && !hasFileExtension(normalizedPath)) {
            resolved = statFile(storage, "/index.html");
        }

        // 5. Missing page -> nearest 404.html or standard error page
        if (resolved == null) {
            return serveNotFound(request, normalizedPath, share, storage, sha256Index, rules, preview, pages);
        }

        return serveStaticFile(request, normalizedPath, resolved, 200, share, storage, sha256Index, rules, preview);
    }

    private Response serveNotFound(
            Request request,
            String normalizedPath,
            ShareDescriptor share,
            ShareStorage storage,
            Map<String, String> sha256Index,
            SiteRules rules,
            boolean preview,
            Pages pages
    ) throws IOException {
        ShareStorage.Entry custom404 = findNearest404(storage, normalizedPath);
        if (custom404 != null) {
            return serveStaticFile(request, normalizedPath, custom404, 404, share, storage, sha256Index, rules, preview);
        }
        Response r = pages.renderStandardError(share, 404);
        applyHeaders(r, normalizedPath, share, rules, preview, false, null);
        return r;
    }

    private ShareStorage.Entry findNearest404(ShareStorage storage, String normalizedPath) throws IOException {
        String dir = normalizedPath;
        if (!"/".equals(dir)) {
            ShareStorage.Entry cur = storage.stat(dir);
            if (cur == null || !cur.isDir()) {
                int slash = dir.lastIndexOf('/');
                dir = slash <= 0 ? "/" : dir.substring(0, slash);
            }
        }
        while (true) {
            String candidate = "/".equals(dir) ? "/404.html" : (dir + "/404.html");
            ShareStorage.Entry found = statFile(storage, candidate);
            if (found != null) return found;
            if ("/".equals(dir)) return null;
            int slash = dir.lastIndexOf('/');
            dir = slash <= 0 ? "/" : dir.substring(0, slash);
        }
    }

    private Response serveStaticFile(
            Request request,
            String requestPath,
            ShareStorage.Entry logicalEntry,
            int statusCode,
            ShareDescriptor share,
            ShareStorage storage,
            Map<String, String> sha256Index,
            SiteRules rules,
            boolean preview
    ) throws IOException {
        boolean head = "HEAD".equalsIgnoreCase(request.method);
        String mime = Mime.forFilename(logicalEntry.name(), logicalEntry.mime());

        // Precompressed selection: prefer .br over .gz when Accept-Encoding allows
        String acceptEncoding = request.header("Accept-Encoding");
        ShareStorage.Entry brEntry = statFile(storage, logicalEntry.path() + ".br");
        ShareStorage.Entry gzEntry = statFile(storage, logicalEntry.path() + ".gz");
        boolean hasCompressedVariant = brEntry != null || gzEntry != null;

        ShareStorage.Entry servedEntry = logicalEntry;
        String contentEncoding = null;
        if (brEntry != null && acceptsEncoding(acceptEncoding, "br")) {
            servedEntry = brEntry;
            contentEncoding = "br";
        } else if (gzEntry != null && acceptsEncoding(acceptEncoding, "gzip")) {
            servedEntry = gzEntry;
            contentEncoding = "gzip";
        }

        String etag = computeEtag(servedEntry, contentEncoding, sha256Index);
        long mtime = servedEntry.lastModified();
        String lastModified = FileHandler.formatHttpDate(mtime);

        // Conditional 304 (only on 200 responses)
        if (statusCode == 200) {
            String inm = request.header("If-None-Match");
            if (inm != null && etagMatches(inm, etag)) {
                Response r = Response.empty(304).header("ETag", etag);
                if (!lastModified.isEmpty()) r.header("Last-Modified", lastModified);
                if (hasCompressedVariant) r.header("Vary", "Accept-Encoding");
                applyHeaders(r, requestPath, share, rules, preview, true, logicalEntry.name());
                return r;
            }
            String ims = request.header("If-Modified-Since");
            if (inm == null && ims != null && mtime > 0) {
                long imsTime = FileHandler.parseHttpDate(ims);
                if (imsTime > 0 && (mtime / 1000L) <= (imsTime / 1000L)) {
                    Response r = Response.empty(304).header("ETag", etag);
                    if (!lastModified.isEmpty()) r.header("Last-Modified", lastModified);
                    if (hasCompressedVariant) r.header("Vary", "Accept-Encoding");
                    applyHeaders(r, requestPath, share, rules, preview, true, logicalEntry.name());
                    return r;
                }
            }
        }

        ShareStorage.ReadHandle handle = storage.openRead(servedEntry.path());
        long length = handle.size() >= 0 ? handle.size() : servedEntry.size();
        if (head) handle.close();

        Response resp = Response.stream(
                statusCode,
                mime,
                length,
                head,
                out -> {
                    try (ShareStorage.ReadHandle h = handle;
                         InputStream is = h.streamFrom(0)) {
                        byte[] buf = new byte[COPY_BUFFER_SIZE];
                        int n;
                        while ((n = is.read(buf)) >= 0) {
                            out.write(buf, 0, n);
                        }
                    }
                }
        );

        resp.header("ETag", etag);
        if (!lastModified.isEmpty()) resp.header("Last-Modified", lastModified);
        if (contentEncoding != null) {
            resp.header("Content-Encoding", contentEncoding);
        }
        if (hasCompressedVariant) {
            resp.header("Vary", "Accept-Encoding");
        }
        applyHeaders(resp, requestPath, share, rules, preview, statusCode == 200, logicalEntry.name());
        return resp;
    }

    private static void applyHeaders(
            Response resp,
            String requestPath,
            ShareDescriptor share,
            SiteRules rules,
            boolean preview,
            boolean cacheableStatus,
            String filename
    ) {
        // Default security headers (no CSP on website shares)
        resp.header("X-Content-Type-Options", "nosniff");
        resp.header("Referrer-Policy", "strict-origin-when-cross-origin");
        resp.header("X-Frame-Options", "SAMEORIGIN");

        // Cache-Control per 09-website-hosting §4 (never s-maxage or must-revalidate)
        if (preview || share.passwordEnabled) {
            resp.header("Cache-Control", "private, no-store");
            resp.header("X-Robots-Tag", "noindex");
        } else if (cacheableStatus && filename != null) {
            resp.header("Cache-Control", cacheControlFor(filename));
        } else {
            resp.header("Cache-Control", "no-store");
        }

        // Apply site's _headers (can override defaults)
        if (rules != null) {
            Map<String, String> custom = rules.matchHeaders(requestPath);
            for (Map.Entry<String, String> e : custom.entrySet()) {
                resp.header(e.getKey(), e.getValue());
            }
        }
    }

    public static String cacheControlFor(String filename) {
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            return "public, max-age=60, stale-while-revalidate=86400, stale-if-error=86400";
        }
        if (isHashedFilename(filename)) {
            return "public, max-age=31536000, immutable";
        }
        return "public, max-age=86400, stale-while-revalidate=604800";
    }

    public static boolean isHashedFilename(String filename) {
        if (filename == null || filename.isEmpty()) return false;
        return HASHED_ASSET_PATTERN.matcher(filename).matches();
    }

    static boolean acceptsEncoding(String acceptEncoding, String token) {
        if (acceptEncoding == null || acceptEncoding.isBlank()) return false;
        for (String part : acceptEncoding.split(",")) {
            String trimmed = part.trim().toLowerCase(Locale.ROOT);
            if (trimmed.isEmpty()) continue;
            String[] pieces = trimmed.split(";");
            String enc = pieces[0].trim();
            if (!enc.equals(token)) continue;
            double q = 1.0;
            for (int i = 1; i < pieces.length; i++) {
                String p = pieces[i].trim();
                if (p.startsWith("q=")) {
                    try {
                        q = Double.parseDouble(p.substring(2).trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            return q > 0.0;
        }
        return false;
    }

    private static String computeEtag(ShareStorage.Entry entry, String contentEncoding, Map<String, String> shaIdx) {
        String sha = shaIdx != null ? shaIdx.get(entry.path()) : null;
        if (sha != null && sha.length() >= 16) {
            String base = sha.substring(0, 16);
            return contentEncoding == null ? ("\"" + base + "\"") : ("\"" + base + "-" + contentEncoding + "\"");
        }
        String suffix = contentEncoding == null ? "" : ("-" + contentEncoding);
        return "\"" + entry.size() + "-" + entry.lastModified() + suffix + "\"";
    }

    private static boolean etagMatches(String header, String currentEtag) {
        if ("*".equals(header.trim())) return true;
        for (String part : header.split(",")) {
            String t = part.trim();
            if (t.startsWith("W/")) t = t.substring(2).trim();
            if (t.equals(currentEtag)) return true;
        }
        return false;
    }

    private static boolean hasFileExtension(String path) {
        int lastSlash = path.lastIndexOf('/');
        String last = lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
        if (last.isEmpty()) return false;
        int dot = last.lastIndexOf('.');
        return dot > 0 && dot < last.length() - 1;
    }

    private static ShareStorage.Entry statFile(ShareStorage storage, String path) throws IOException {
        ShareStorage.Entry e = storage.stat(path);
        return (e != null && !e.isDir()) ? e : null;
    }

    private SiteRules loadRulesFromStorage(ShareStorage storage, int releaseKey) {
        try {
            if (releaseKey > 0 && cachedRulesRelease == releaseKey) {
                return cachedRules;
            }
            ShareStorage.Entry hEntry = statFile(storage, "/_headers");
            ShareStorage.Entry rEntry = statFile(storage, "/_redirects");
            long stamp = (hEntry != null ? hEntry.lastModified() : 0L) * 31L
                    + (rEntry != null ? rEntry.lastModified() : 0L);
            if (releaseKey <= 0 && cachedRulesRelease == -1 && cachedRulesStamp == stamp) {
                return cachedRules;
            }
            String headersText = hEntry != null ? readSmallText(storage, "/_headers", 128 * 1024) : null;
            String redirectsText = rEntry != null ? readSmallText(storage, "/_redirects", 512 * 1024) : null;
            SiteRules parsed = SiteRules.parse(headersText, redirectsText);
            cachedRulesRelease = releaseKey;
            cachedRulesStamp = stamp;
            cachedRules = parsed;
            return parsed;
        } catch (IOException e) {
            return SiteRules.empty();
        }
    }

    private static String readSmallText(ShareStorage storage, String path, int maxBytes) throws IOException {
        try (ShareStorage.ReadHandle h = storage.openRead(path);
             InputStream is = h.streamFrom(0)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = is.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) break;
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String appendQuery(String target, String queryString) {
        return (queryString == null || queryString.isEmpty()) ? target : (target + "?" + queryString);
    }
}
