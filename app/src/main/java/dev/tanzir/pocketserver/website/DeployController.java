package dev.tanzir.pocketserver.website;

import dev.tanzir.pocketserver.http.MiniJson;
import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.Request;
import dev.tanzir.pocketserver.http.Response;
import dev.tanzir.pocketserver.http.ShareDescriptor;
import dev.tanzir.pocketserver.http.ShareStorage;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Handles /_ps/deploy*, /_ps/preview/<n>/* for website shares:
 * - 6-digit single-use deploy codes (10 min expiry, 5 wrong attempts void code) -> 2-hour deploy session
 * - 32-byte Bearer deploy tokens (stored as SHA-256 hash, works on public hostname too)
 * - PUT /_ps/deploy (zip upload, optional ?publish=1)
 * - Folder staged uploads from W4 deploy page
 * - Publish, rollback, discard, and authenticated preview with noindex/no-store
 */
public final class DeployController {
    public static final long CODE_TTL_MS = 10L * 60L * 1000L;
    public static final long SESSION_TTL_MS = 2L * 60L * 60L * 1000L;
    public static final int MAX_WRONG_CODE_ATTEMPTS = 5;
    public static final int MAX_DIRECT_ZIP_BYTES = 95 * 1024 * 1024;
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneId.systemDefault());

    public record DeployCode(String code, long expiresAtMs) {}

    public interface PublishCallback {
        void onPublished(int releaseNumber, ReleaseManager.ReleaseDiff diff, String sourceLabel, boolean isRollback);
    }

    private record DeploySession(String token, long expiresAtMs) {}

    private final ReleaseManager releaseManager;
    private final WebsiteHandler websiteHandler;
    private final LongSupplier clockMs;
    private final BooleanSupplier internetDeploysSupplier;
    private final Supplier<String> deployTokenHashSupplier;
    private final IntSupplier releasesToKeepSupplier;
    private final Supplier<String> githubSummarySupplier;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, DeploySession> sessions = new ConcurrentHashMap<>();

    private String activeCode;
    private long activeCodeExpiresAt;
    private int wrongAttempts;
    private volatile PublishCallback publishCallback;

    public DeployController(
            ReleaseManager releaseManager,
            WebsiteHandler websiteHandler,
            BooleanSupplier internetDeploysSupplier,
            Supplier<String> deployTokenHashSupplier,
            IntSupplier releasesToKeepSupplier,
            Supplier<String> githubSummarySupplier,
            LongSupplier clockMs
    ) {
        this.releaseManager = releaseManager;
        this.websiteHandler = websiteHandler;
        this.internetDeploysSupplier = internetDeploysSupplier == null ? () -> false : internetDeploysSupplier;
        this.deployTokenHashSupplier = deployTokenHashSupplier == null ? () -> "" : deployTokenHashSupplier;
        this.releasesToKeepSupplier = releasesToKeepSupplier == null ? () -> 10 : releasesToKeepSupplier;
        this.githubSummarySupplier = githubSummarySupplier == null ? () -> "" : githubSummarySupplier;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
    }

    public void setPublishCallback(PublishCallback callback) {
        this.publishCallback = callback;
    }

    public synchronized DeployCode generateDeployCode() {
        int num = random.nextInt(1_000_000);
        activeCode = String.format(Locale.US, "%06d", num);
        activeCodeExpiresAt = clockMs.getAsLong() + CODE_TTL_MS;
        wrongAttempts = 0;
        return new DeployCode(activeCode, activeCodeExpiresAt);
    }

    public static String generateRawDeployToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String hashDeployToken(String rawToken) {
        if (rawToken == null || rawToken.isEmpty()) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public Response handle(String normalizedPath, Request request, ShareDescriptor share,
                           ShareStorage liveStorage, Pages pages) throws IOException {
        if (normalizedPath.startsWith("/_ps/preview/")) {
            return handlePreview(normalizedPath, request, share, pages);
        }
        if ("/_ps/deploy".equals(normalizedPath) || normalizedPath.startsWith("/_ps/deploy/")) {
            return handleDeploy(normalizedPath, request, share, liveStorage, pages);
        }
        return null;
    }

    private Response handlePreview(String normalizedPath, Request request, ShareDescriptor share, Pages pages) throws IOException {
        boolean hasAuth = isBearerAuthenticated(request) || getValidSession(request, share) != null;
        if (!hasAuth) {
            return pages.renderError(share, 403, "403", "Preview requires a deploy session.")
                    .header("Cache-Control", "private, no-store")
                    .header("X-Robots-Tag", "noindex");
        }
        String rest = normalizedPath.substring("/_ps/preview/".length());
        int slash = rest.indexOf('/');
        String numStr = slash >= 0 ? rest.substring(0, slash) : rest;
        int releaseNum;
        try {
            releaseNum = Integer.parseInt(numStr);
        } catch (NumberFormatException e) {
            return pages.renderStandardError(share, 404);
        }
        if (slash < 0 && !request.rawPath.endsWith("/")) {
            return Response.redirect(308, "/_ps/preview/" + releaseNum + "/");
        }
        String prefix = "/_ps/preview/" + releaseNum;
        String strippedRaw = request.rawPath.length() > prefix.length()
                ? request.rawPath.substring(prefix.length()) : "/";
        if (strippedRaw.isEmpty()) strippedRaw = "/";
        return websiteHandler.handlePreview(request, strippedRaw, releaseNum, share, pages);
    }

    private Response handleDeploy(String normalizedPath, Request request, ShareDescriptor share,
                                  ShareStorage liveStorage, Pages pages) throws IOException {
        boolean bearer = isBearerAuthenticated(request);

        // On public hostname without Bearer token, /_ps/deploy exists only when internetDeploys is on
        if (request.fromCloudflare && !bearer && !internetDeploysSupplier.getAsBoolean()) {
            return pages.renderStandardError(share, 404);
        }

        // Login with 6-digit deploy code
        if ("/_ps/deploy/login".equals(normalizedPath) && "POST".equalsIgnoreCase(request.method)) {
            return handleCodeLogin(request, share);
        }

        // Direct PUT /_ps/deploy with zip body
        if ("/_ps/deploy".equals(normalizedPath) && "PUT".equalsIgnoreCase(request.method)) {
            if (!bearer && getValidSession(request, share) == null) {
                return Response.json(401, "{\"error\":\"Deploy sign-in required\"}")
                        .header("Cache-Control", "no-store");
            }
            return handleZipDeploy(request, bearer ? "api" : "browser");
        }

        // Browser W4 deploy page
        if ("/_ps/deploy".equals(normalizedPath) && "GET".equalsIgnoreCase(request.method)) {
            DeploySession sess = getValidSession(request, share);
            if (!bearer && sess == null) {
                return renderCodeLoginPage(share, null);
            }
            return renderDeployPage(share, pages, sess);
        }

        // All remaining /_ps/deploy/* endpoints require Bearer or deploy session
        DeploySession sess = getValidSession(request, share);
        if (!bearer && sess == null) {
            return Response.json(401, "{\"error\":\"Deploy sign-in required\"}")
                    .header("Cache-Control", "no-store");
        }

        if ("/_ps/deploy/state".equals(normalizedPath) && "GET".equalsIgnoreCase(request.method)) {
            return handleStateJson(share, liveStorage, sess);
        }

        // Folder staged upload endpoints for W4 webkitdirectory
        if ("/_ps/deploy/stage".equals(normalizedPath) && "POST".equalsIgnoreCase(request.method)) {
            int n = releaseManager.nextReleaseNumber();
            File dir = releaseManager.releaseDir(n);
            if (!dir.mkdirs() && !dir.isDirectory()) {
                return Response.json(500, "{\"error\":\"Could not create staging folder\"}");
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("release", n);
            return Response.json(200, MiniJson.stringify(out)).header("Cache-Control", "no-store");
        }

        String[] parts = normalizedPath.split("/");
        // /_ps/deploy/<n>/<action> -> ["", "_ps", "deploy", "<n>", "<action>"]
        if (parts.length == 5 && "POST".equalsIgnoreCase(request.method)) {
            int relNum;
            try {
                relNum = Integer.parseInt(parts[3]);
            } catch (NumberFormatException e) {
                return Response.json(400, "{\"error\":\"Invalid release number\"}");
            }
            String action = parts[4];
            if ("publish".equals(action)) {
                return handlePublish(relNum, bearer ? "API" : "a browser", false);
            }
            if ("rollback".equals(action)) {
                return handlePublish(relNum, bearer ? "API" : "a browser", true);
            }
            if ("discard".equals(action)) {
                releaseManager.discard(relNum);
                return Response.json(200, "{\"ok\":true}").header("Cache-Control", "no-store");
            }
            if ("file".equals(action)) {
                return handleStageFile(relNum, request);
            }
            if ("finish".equals(action)) {
                ReleaseManager.ReleaseMeta meta = releaseManager.finalizeStagedDirectory(
                        relNum, "browser", "Folder drop");
                return releaseJsonResponse(meta, false);
            }
        }

        return pages.renderStandardError(share, 404);
    }

    private Response handleCodeLogin(Request request, ShareDescriptor share) throws IOException {
        byte[] raw = request.readBodyBytes(4096);
        Map<String, String> form = Request.parseFormUrlEncoded(new String(raw, StandardCharsets.UTF_8));
        String submitted = form.getOrDefault("code", "").replaceAll("\\s+", "");

        long now = clockMs.getAsLong();
        boolean ok;
        String errorMsg = "Wrong code. Check the app and try again.";
        synchronized (this) {
            if (activeCode == null || now > activeCodeExpiresAt) {
                activeCode = null;
                ok = false;
                errorMsg = "That deploy code expired. Get a fresh one in the app.";
            } else if (MessageDigest.isEqual(
                    activeCode.getBytes(StandardCharsets.UTF_8),
                    submitted.getBytes(StandardCharsets.UTF_8))) {
                // Single use: clear code immediately on success
                activeCode = null;
                wrongAttempts = 0;
                ok = true;
            } else {
                wrongAttempts++;
                if (wrongAttempts >= MAX_WRONG_CODE_ATTEMPTS) {
                    activeCode = null;
                    errorMsg = "Too many wrong tries. Get a fresh code in the app.";
                }
                ok = false;
            }
        }

        if (!ok) {
            return renderCodeLoginPage(share, errorMsg);
        }

        String sessionToken = generateRawDeployToken();
        long expiresAt = now + SESSION_TTL_MS;
        sessions.put(sessionToken, new DeploySession(sessionToken, expiresAt));
        String cookie = cookieName(share) + "=" + sessionToken
                + "; Path=/_ps/; HttpOnly; SameSite=Lax; Max-Age=" + (SESSION_TTL_MS / 1000L);
        return Response.redirect(303, "/_ps/deploy")
                .header("Set-Cookie", cookie)
                .header("Cache-Control", "no-store");
    }

    private Response handleZipDeploy(Request request, String source) throws IOException {
        if (request.contentLength > MAX_DIRECT_ZIP_BYTES) {
            return Response.json(413, "{\"error\":\"Zip over 95 MB. Use chunked upload with ?deploy=1.\"}");
        }
        byte[] zipBytes;
        try {
            zipBytes = request.readBodyBytes(MAX_DIRECT_ZIP_BYTES);
        } catch (Request.BodyTooLargeException e) {
            return Response.json(413, "{\"error\":\"Zip over 95 MB. Use chunked upload with ?deploy=1.\"}");
        }
        ReleaseManager.ReleaseMeta meta;
        try {
            meta = releaseManager.importZip(new ByteArrayInputStream(zipBytes), source, "zip upload");
        } catch (IOException e) {
            return Response.json(400, MiniJson.stringify(Map.of("error",
                    e.getMessage() == null ? "Invalid zip" : e.getMessage())));
        }
        boolean publishNow = "1".equals(request.queryParams().get("publish"));
        if (publishNow) {
            ReleaseManager.ReleaseDiff diff = releaseManager.diffAgainstLive(meta.n());
            releaseManager.publish(meta.n(), releasesToKeepSupplier.getAsInt());
            PublishCallback cb = publishCallback;
            if (cb != null) cb.onPublished(meta.n(), diff, "api".equals(source) ? "API" : "a browser", false);
        }
        return releaseJsonResponse(meta, publishNow);
    }

    private Response handleStageFile(int relNum, Request request) throws IOException {
        String relPath = request.queryParams().get("path");
        if (relPath == null || relPath.isBlank()) {
            return Response.json(400, "{\"error\":\"Missing path\"}");
        }
        List<String> segs;
        try {
            segs = ShareStorage.parseAndValidatePath(relPath);
        } catch (ShareStorage.InvalidPathException e) {
            return Response.json(400, "{\"error\":\"Invalid path\"}");
        }
        if (segs.isEmpty() || "_ps".equals(segs.get(0))) {
            return Response.json(400, "{\"error\":\"Invalid path\"}");
        }
        File out = releaseManager.releaseDir(relNum);
        for (String s : segs) out = new File(out, s);
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();

        try (FileOutputStream fos = new FileOutputStream(out)) {
            if (request.body != null) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = request.body.read(buf)) >= 0) {
                    fos.write(buf, 0, n);
                }
            }
        }
        return Response.json(200, "{\"ok\":true}").header("Cache-Control", "no-store");
    }

    private Response handlePublish(int relNum, String sourceLabel, boolean isRollback) throws IOException {
        ReleaseManager.ReleaseDiff diff = releaseManager.diffAgainstLive(relNum);
        releaseManager.publish(relNum, releasesToKeepSupplier.getAsInt());
        PublishCallback cb = publishCallback;
        if (cb != null) cb.onPublished(relNum, diff, sourceLabel, isRollback);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("live", relNum);
        return Response.json(200, MiniJson.stringify(out)).header("Cache-Control", "no-store");
    }

    private Response handleStateJson(ShareDescriptor share, ShareStorage liveStorage, DeploySession sess) {
        ReleaseManager.SiteManifest m = releaseManager.loadManifest();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("siteName", share.name);
        out.put("live", m.live());
        out.put("sessionUntil", sess != null ? TIME_FMT.format(Instant.ofEpochMilli(sess.expiresAtMs)) : "");
        out.put("hostname", share.hostname);
        out.put("githubSummary", githubSummarySupplier.get());
        out.put("parseErrors", websiteHandler.currentParseErrors(liveStorage));

        List<Map<String, Object>> rels = new ArrayList<>();
        int limit = Math.min(10, m.releases().size());
        ReleaseManager.ReleaseMeta pending = null;
        for (int i = 0; i < limit; i++) {
            ReleaseManager.ReleaseMeta r = m.releases().get(i);
            if (pending == null && r.n() > m.live()) pending = r;
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("n", r.n());
            rm.put("createdAt", r.createdAt());
            rm.put("source", r.source());
            rm.put("sourceDetail", r.sourceDetail());
            rm.put("files", r.files());
            rm.put("bytes", r.bytes());
            rm.put("isLive", r.n() == m.live());
            rm.put("hasLargeVideo", r.hasLargeVideo());
            rels.add(rm);
        }
        out.put("releases", rels);

        if (pending != null) {
            ReleaseManager.ReleaseDiff diff = releaseManager.diffAgainstLive(pending.n());
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("n", pending.n());
            pm.put("files", pending.files());
            pm.put("bytes", pending.bytes());
            pm.put("preview", "/_ps/preview/" + pending.n() + "/");
            pm.put("hasLargeVideo", pending.hasLargeVideo());
            pm.put("changed", diff.changed());
            pm.put("added", diff.added());
            pm.put("removed", diff.removed());
            out.put("pending", pm);
        }
        return Response.json(200, MiniJson.stringify(out)).header("Cache-Control", "no-store");
    }

    private Response releaseJsonResponse(ReleaseManager.ReleaseMeta meta, boolean live) {
        ReleaseManager.ReleaseDiff diff = releaseManager.diffAgainstLive(meta.n());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("release", meta.n());
        out.put("files", meta.files());
        out.put("bytes", meta.bytes());
        out.put("preview", "/_ps/preview/" + meta.n() + "/");
        out.put("live", live);
        out.put("hasLargeVideo", meta.hasLargeVideo());
        out.put("changed", diff.changed());
        out.put("added", diff.added());
        out.put("removed", diff.removed());
        return Response.json(200, MiniJson.stringify(out)).header("Cache-Control", "no-store");
    }

    private Response renderDeployPage(ShareDescriptor share, Pages pages, DeploySession sess) throws IOException {
        byte[] raw = pages.loadStaticAsset("deploy.html");
        if (raw == null) {
            return Response.ownHtml(200, "<!doctype html><html><body><h1>" + escapeHtml(share.name) + " deploys</h1></body></html>")
                    .header("Cache-Control", "private, no-store")
                    .header("X-Robots-Tag", "noindex");
        }
        String html = new String(raw, StandardCharsets.UTF_8)
                .replace("{{SITE_NAME}}", escapeHtml(share.name))
                .replace("{{SESSION_UNTIL}}", sess != null ? TIME_FMT.format(Instant.ofEpochMilli(sess.expiresAtMs)) : "")
                .replace("{{ASSET_VER}}", share.versionName);
        return Response.ownHtml(200, html)
                .header("Cache-Control", "private, no-store")
                .header("X-Robots-Tag", "noindex");
    }

    private Response renderCodeLoginPage(ShareDescriptor share, String error) {
        String safeName = escapeHtml(share.name == null || share.name.isBlank() ? "Website" : share.name);
        String errBlock = error == null ? "" : "<p class=\"err\">" + escapeHtml(error) + "</p>";
        String html = "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + safeName + " deploys</title>"
                + "<style>"
                + "body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;"
                + "background:#141312;color:#EDEAE4;font-family:system-ui,-apple-system,sans-serif;padding:24px;}"
                + ".card{max-width:380px;width:100%;background:#1C1B19;border:1px solid #2C2A27;border-radius:14px;padding:28px;}"
                + "h1{margin:0 0 8px;font-size:20px;font-weight:500;}"
                + "p{margin:0 0 18px;color:#A6A19A;font-size:14px;line-height:1.5;}"
                + ".err{color:#E06050;margin:0 0 14px;font-size:13px;}"
                + "input{width:100%;box-sizing:border-box;padding:12px 14px;border-radius:8px;border:1px solid #2C2A27;"
                + "background:#141312;color:#EDEAE4;font-size:20px;letter-spacing:4px;text-align:center;font-family:monospace;}"
                + "button{margin-top:14px;width:100%;padding:12px;border:0;border-radius:8px;background:#2E7D64;"
                + "color:#FFFFFF;font-size:15px;font-weight:500;cursor:pointer;}"
                + "</style></head><body><main class=\"card\">"
                + "<h1>" + safeName + " deploys</h1>"
                + "<p>Enter the 6-digit deploy code from Pocket Server on your phone.</p>"
                + errBlock
                + "<form method=\"post\" action=\"/_ps/deploy/login\">"
                + "<input name=\"code\" inputmode=\"numeric\" pattern=\"[0-9 ]{6,8}\" maxlength=\"8\" autocomplete=\"one-time-code\" placeholder=\"000 000\" autofocus required>"
                + "<button type=\"submit\">Continue</button>"
                + "</form></main></body></html>";
        int status = error == null ? 200 : 401;
        return Response.ownHtml(status, html)
                .header("Cache-Control", "private, no-store")
                .header("X-Robots-Tag", "noindex");
    }

    private boolean isBearerAuthenticated(Request request) {
        String storedHash = deployTokenHashSupplier.get();
        if (storedHash == null || storedHash.isEmpty()) return false;
        String auth = request.header("Authorization");
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) return false;
        String token = auth.substring(7).trim();
        if (token.isEmpty()) return false;
        String providedHash = hashDeployToken(token);
        return MessageDigest.isEqual(
                storedHash.getBytes(StandardCharsets.UTF_8),
                providedHash.getBytes(StandardCharsets.UTF_8));
    }

    private DeploySession getValidSession(Request request, ShareDescriptor share) {
        String token = request.cookie(cookieName(share));
        if (token == null || token.isEmpty()) return null;
        DeploySession s = sessions.get(token);
        if (s == null) return null;
        if (clockMs.getAsLong() > s.expiresAtMs) {
            sessions.remove(token);
            return null;
        }
        return s;
    }

    public static String cookieName(ShareDescriptor share) {
        String id = share.id == null ? "site" : share.id.replaceAll("[^a-zA-Z0-9]", "");
        if (id.length() > 8) id = id.substring(0, 8);
        return "ps_deploy_" + id;
    }

    private static String escapeHtml(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
