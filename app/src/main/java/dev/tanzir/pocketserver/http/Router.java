package dev.tanzir.pocketserver.http;

import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Routes incoming HTTP requests for one share based on path, share kind, auth, and reach rules.
 */
public final class Router {
    private static final DateTimeFormatter EXPIRY_FMT =
            DateTimeFormatter.ofPattern("d MMM", Locale.US).withZone(ZoneId.systemDefault());

    @FunctionalInterface
    public interface ExtensionHandler {
        Response handle(Request request, AuthGate.Session session, ShareDescriptor share,
                        ShareStorage storage, Pages pages) throws IOException;
    }

    private final ShareDescriptor share;
    private final ShareStorage storage;
    private final AuthGate authGate;
    private final Pages pages;
    private final ActivityLog activityLog;
    private final ListingHandler listingHandler;
    private final UploadHandler uploadHandler;
    private final ZipHandler zipHandler;
    private final ThumbHandler thumbHandler;
    private final WebDavHandler webDavHandler;

    private volatile Predicate<Request> reachPredicate = req -> true;
    private volatile BooleanSupplier hotSupplier = () -> false;
    private volatile FileHandler.DownloadCallback downloadCallback;
    private volatile ExtensionHandler extensionHandler;
    private volatile GuestDownloadRecorder guestDownloadRecorder;

    @FunctionalInterface
    public interface GuestDownloadRecorder {
        void onGuestDownload(String guestLinkId);
    }

    public Router(ShareDescriptor share, ShareStorage storage, AuthGate authGate, Pages pages) {
        this(share, storage, authGate, pages, null, null, null);
    }

    public Router(ShareDescriptor share, ShareStorage storage, AuthGate authGate, Pages pages,
                  File activityDir, File uploadsStateFile, File cacheDir) {
        this.share = share;
        this.storage = storage;
        this.authGate = authGate;
        this.pages = pages;
        this.activityLog = new ActivityLog(activityDir, share.id);
        this.listingHandler = new ListingHandler(share, storage);
        this.uploadHandler = new UploadHandler(share, storage, uploadsStateFile,
                this.activityLog, this::isHot, System::currentTimeMillis);
        this.uploadHandler.setListener(new UploadHandler.UploadListener() {
            @Override
            public void onUploadComplete(String shareId, String finalName, String finalPath, Request request) {
            }

            @Override
            public void onStorageMutated() {
                listingHandler.invalidateSearchIndex();
            }
        });
        this.zipHandler = new ZipHandler(share, storage, this.activityLog, this::isHot);
        this.thumbHandler = new ThumbHandler(share, storage, cacheDir);
        this.webDavHandler = new WebDavHandler(share, storage, authGate, this.activityLog);

        this.authGate.setListener(new AuthGate.Listener() {
            @Override
            public void onBlocked(String maskedIp, Request request) {
                activityLog.recordBlocked(maskedIp, request);
            }

            @Override
            public void onGuestLinkUsed(String guestLinkId, String label, Request request) {
                activityLog.recordGuestLinkUsed(label, request);
            }

            @Override
            public void onGuestLinkDownload(String guestLinkId) {
                GuestDownloadRecorder r = guestDownloadRecorder;
                if (r != null) r.onGuestDownload(guestLinkId);
            }

            @Override
            public ShareDescriptor.GuestLinkRecord findGuestLinkByHash(String tokenHash) {
                return null;
            }
        });
    }

    public ShareDescriptor share() { return share; }
    public ShareStorage storage() { return storage; }
    public AuthGate authGate() { return authGate; }
    public Pages pages() { return pages; }
    public ActivityLog activityLog() { return activityLog; }
    public UploadHandler uploadHandler() { return uploadHandler; }
    public ListingHandler listingHandler() { return listingHandler; }

    public void setReachPredicate(Predicate<Request> predicate) {
        this.reachPredicate = predicate == null ? req -> true : predicate;
    }

    public void setHotSupplier(BooleanSupplier supplier) {
        this.hotSupplier = supplier == null ? () -> false : supplier;
    }

    public void setDownloadCallback(FileHandler.DownloadCallback callback) {
        this.downloadCallback = callback;
    }

    public void setGuestDownloadRecorder(GuestDownloadRecorder recorder) {
        this.guestDownloadRecorder = recorder;
    }

    public void setExtensionHandler(ExtensionHandler handler) {
        this.extensionHandler = handler;
    }

    public boolean isHot() {
        return hotSupplier.getAsBoolean();
    }

    public Response route(Request request) {
        try {
            return dispatch(request);
        } catch (ShareStorage.InvalidPathException e) {
            return pages.renderError(share, 400, "400", "That address isn't valid.");
        } catch (Exception e) {
            return pages.renderStandardError(share, 500);
        }
    }

    private Response dispatch(Request request) throws IOException {
        String rawPath = request.rawPath;

        // 1. Validate path syntax & traversal first on every route
        List<String> segments = ShareStorage.parseAndValidatePath(rawPath);
        String normalizedPath = ShareStorage.joinPath(segments);

        // 2. Reach enforcement
        if (!reachPredicate.test(request)) {
            return pages.renderError(share, 403, "403", "This share isn't open to your network.");
        }

        // 3. Unauthenticated system routes
        if ("/_ps/health".equals(normalizedPath)) {
            if (!"GET".equalsIgnoreCase(request.method) && !"HEAD".equalsIgnoreCase(request.method)) {
                return pages.renderError(share, 405, "405", "Method not allowed.");
            }
            Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put("ok", true);
            payload.put("version", share.versionName);
            String host = request.hostWithoutPort();
            if (!host.isEmpty()) payload.put("host", host);
            Response r = Response.json(200, MiniJson.stringify(payload)).header("Cache-Control", "no-store");
            return "HEAD".equalsIgnoreCase(request.method)
                    ? Response.empty(200).header("Content-Type", "application/json; charset=utf-8")
                            .header("Content-Length", String.valueOf(r.bodyBytes.length))
                            .header("Cache-Control", "no-store")
                    : r;
        }

        if (normalizedPath.startsWith("/_ps/static/")) {
            return handleStatic(normalizedPath, request);
        }

        // 4. Share expiry check
        if (share.isExpired(System.currentTimeMillis())) {
            return pages.renderEnded(share);
        }

        // 5. Sign-in and guest link entry
        if ("/_ps/login".equals(normalizedPath)) {
            if ("POST".equalsIgnoreCase(request.method)) {
                return authGate.handleLoginPost(request, pages);
            }
            if ("GET".equalsIgnoreCase(request.method)) {
                String next = request.queryParams().getOrDefault("next", "/");
                boolean blocked = authGate.isBlocked(request.clientIp);
                String err = blocked ? "Too many tries from this network. Try again in 15 minutes." : null;
                Response r = pages.renderSignIn(share, next, err, blocked);
                if (blocked) r.header("Retry-After", "900");
                return r;
            }
            return pages.renderError(share, 405, "405", "Method not allowed.");
        }

        if (normalizedPath.startsWith("/g/") && segments.size() == 2) {
            if (!"GET".equalsIgnoreCase(request.method)) {
                return pages.renderError(share, 405, "405", "Method not allowed.");
            }
            return authGate.handleGuestLink(segments.get(1), request, pages);
        }

        // 6. WebDAV (handles its own Basic auth challenge ONLY under /_ps/dav/)
        if ("/_ps/dav".equals(normalizedPath) || normalizedPath.startsWith("/_ps/dav/")) {
            return webDavHandler.handle(normalizedPath, request, pages);
        }

        // 6b. Extension routes that handle their own auth (e.g. Website deploy & forms in M5b)
        if (extensionHandler != null && share.kind == ShareKind.WEBSITE
                && (normalizedPath.startsWith("/_ps/forms/") || normalizedPath.startsWith("/_ps/deploy")
                || normalizedPath.startsWith("/_ps/preview/"))) {
            Response ext = extensionHandler.handle(request, null, share, storage, pages);
            if (ext != null) return ext;
        }

        // 7. Authentication gate
        AuthGate.Session session = authGate.authenticate(request);
        if (session == null) {
            if (authGate.isBlocked(request.clientIp)) {
                return pages.renderSignIn(share, request.rawTarget,
                        "Too many tries from this network. Try again in 15 minutes.", true)
                        .header("Retry-After", "900");
            }
            if (normalizedPath.startsWith("/_ps/api/") || normalizedPath.startsWith("/_ps/upload")) {
                return Response.json(401, "{\"error\":\"Sign in required\"}").header("Cache-Control", "no-store");
            }
            return pages.renderSignIn(share, request.rawTarget, null, false);
        }

        // 8. CSRF check on all state-changing methods (skip when forwarding to local app, which owns its own CSRF)
        if (share.forwardLocalPort <= 0 && isStateChanging(request.method) && !authGate.verifyCsrf(request, session)) {
            return pages.renderStandardError(share, 403);
        }

        if ("/_ps/logout".equals(normalizedPath) && "POST".equalsIgnoreCase(request.method)) {
            return authGate.handleLogout(request);
        }

        // 8b. Agent access (/llms.txt) behind normal share auth, read-only, never exposes passwords
        if (share.agentAccess && "/llms.txt".equals(normalizedPath)) {
            return handleLlmsTxt(request);
        }

        // 8c. Localhost app forwarding (M7: Forward to an app on this phone)
        if (share.forwardLocalPort >= 1024 && share.forwardLocalPort <= 65535) {
            return LocalProxyHandler.forward(share.forwardLocalPort, request, share, pages);
        }

        // 9. Built-in /_ps/* file feature routes
        if ("/_ps/upload".equals(normalizedPath) || normalizedPath.startsWith("/_ps/upload/")) {
            return uploadHandler.handle(normalizedPath, request, session, pages);
        }
        if ("/_ps/zip".equals(normalizedPath)) {
            return zipHandler.handle(request, session, pages);
        }
        if ("/_ps/thumb".equals(normalizedPath)) {
            return thumbHandler.handle(request, session, pages);
        }
        if ("/_ps/api/list".equals(normalizedPath) && "GET".equalsIgnoreCase(request.method)) {
            return listingHandler.handleJsonList(request, session, pages);
        }
        if ("/_ps/api/search".equals(normalizedPath) && "GET".equalsIgnoreCase(request.method)) {
            return listingHandler.handleSearch(request, session, pages);
        }
        if ("/_ps/api/mkdir".equals(normalizedPath) && "POST".equalsIgnoreCase(request.method)) {
            return listingHandler.handleMkdir(request, session, pages);
        }
        if ("/_ps/api/rename".equals(normalizedPath) && "POST".equalsIgnoreCase(request.method)) {
            return listingHandler.handleRename(request, session, pages);
        }
        if ("/_ps/api/delete".equals(normalizedPath) && "POST".equalsIgnoreCase(request.method)) {
            return listingHandler.handleDelete(request, session, pages);
        }

        // 10. Extension handlers (M5b/M7)
        if (extensionHandler != null) {
            Response ext = extensionHandler.handle(request, session, share, storage, pages);
            if (ext != null) return ext;
        }

        // 11. Kind-specific core routes
        return switch (share.kind) {
            case DROPBOX -> handleDropbox(normalizedPath, request, session);
            case WEBSITE -> handleWebsite(normalizedPath, request, session);
            case FOLDER -> handleFolder(rawPath, normalizedPath, request, session);
        };
    }

    private Response handleStatic(String normalizedPath, Request request) throws IOException {
        if (!"GET".equalsIgnoreCase(request.method) && !"HEAD".equalsIgnoreCase(request.method)) {
            return pages.renderError(share, 405, "405", "Method not allowed.");
        }
        String prefix = "/_ps/static/";
        String rest = normalizedPath.substring(prefix.length());
        int slash = rest.indexOf('/');
        String rel = (slash > 0 && rest.startsWith("v")) ? rest.substring(slash + 1) : rest;
        byte[] data = pages.loadStaticAsset(rel);
        if (data == null) {
            return pages.renderStandardError(share, 404);
        }
        String mime = Mime.forFilename(rel);
        Response r = Response.bytes(200, mime, "HEAD".equalsIgnoreCase(request.method) ? new byte[0] : data)
                .header("Cache-Control", "public, max-age=31536000, immutable");
        if ("HEAD".equalsIgnoreCase(request.method)) {
            r.header("Content-Length", String.valueOf(data.length));
        }
        return r;
    }

    private Response handleFolder(String rawPath, String normalizedPath, Request request,
                                  AuthGate.Session session) throws IOException {
        if (!"GET".equalsIgnoreCase(request.method) && !"HEAD".equalsIgnoreCase(request.method)) {
            return pages.renderError(share, 405, "405", "Method not allowed.");
        }
        if (session.uploadOnly) {
            if ("/".equals(normalizedPath)) {
                activityLog.recordOpen(request, session);
                return pages.renderDropbox(share, session.csrf, expiryLine());
            }
            return pages.renderStandardError(share, 404);
        }
        if (normalizedPath.startsWith("/_ps/")) {
            return pages.renderStandardError(share, 404);
        }

        ShareStorage.Entry entry = storage.stat(normalizedPath);
        if (entry == null || ListingHandler.isPartFile(entry.name())) {
            return pages.renderStandardError(share, 404);
        }
        if (entry.isDir()) {
            if (!rawPath.endsWith("/")) {
                String target = ShareStorage.percentEncodePath(normalizedPath) + "/";
                if (!request.queryString.isEmpty()) target += "?" + request.queryString;
                return Response.redirect(301, target);
            }
            activityLog.recordOpen(request, session);
            return listingHandler.renderFolder(normalizedPath, request, session, pages);
        }
        return FileHandler.serveFile(share, storage, entry, request, session, (e, req, sess) -> {
            activityLog.recordDownload(e.name(), req);
            if (sess != null && sess.guestLinkId != null) {
                authGate.recordGuestDownload(sess.guestLinkId);
            }
            FileHandler.DownloadCallback cb = downloadCallback;
            if (cb != null) cb.onComplete(e, req, sess);
        });
    }

    private Response handleDropbox(String normalizedPath, Request request, AuthGate.Session session) {
        if ("/".equals(normalizedPath) && ("GET".equalsIgnoreCase(request.method) || "HEAD".equalsIgnoreCase(request.method))) {
            activityLog.recordOpen(request, session);
            return pages.renderDropbox(share, session != null ? session.csrf : "", expiryLine());
        }
        return pages.renderStandardError(share, 404);
    }

    private Response handleWebsite(String normalizedPath, Request request,
                                   AuthGate.Session session) throws IOException {
        if (!"GET".equalsIgnoreCase(request.method) && !"HEAD".equalsIgnoreCase(request.method)) {
            return pages.renderError(share, 405, "405", "Method not allowed.");
        }
        if (normalizedPath.startsWith("/_ps/")) {
            return pages.renderStandardError(share, 404);
        }
        ShareStorage.Entry entry = storage.stat(normalizedPath);
        if (entry != null && entry.isDir()) {
            String indexPath = "/".equals(normalizedPath) ? "/index.html" : normalizedPath + "/index.html";
            entry = storage.stat(indexPath);
        }
        if (entry == null || entry.isDir()) {
            ShareStorage.Entry custom404 = storage.stat("/404.html");
            if (custom404 != null && !custom404.isDir()) {
                Response r = FileHandler.serveFile(share, storage, custom404, request, session, null);
                Response wrapped = Response.stream(404, Mime.forFilename("404.html"),
                        r.contentLength, r.headOnly, r.streamWriter);
                wrapped.header("Cache-Control", "no-store");
                return wrapped;
            }
            return pages.renderStandardError(share, 404);
        }
        return FileHandler.serveFile(share, storage, entry, request, session, downloadCallback);
    }

    private Response handleLlmsTxt(Request request) {
        if (!"GET".equalsIgnoreCase(request.method) && !"HEAD".equalsIgnoreCase(request.method)) {
            return pages.renderError(share, 405, "405", "Method not allowed.");
        }
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(share.name).append("\n\n");
        sb.append("> Served by Pocket Server (").append(share.kind.name().toLowerCase(Locale.ROOT)).append(" share).\n\n");
        sb.append("## Read-only access\n");
        if (share.kind == ShareKind.FOLDER) {
            sb.append("- List directory JSON: GET /_ps/api/list?path=/&limit=200\n");
            sb.append("- Search files JSON: GET /_ps/api/search?q=<term>\n");
            sb.append("- Download file: GET /<path>\n");
            sb.append("- WebDAV (read-only): /_ps/dav/\n");
            if (storage != null) {
                try {
                    List<ShareStorage.Entry> top = storage.list("/");
                    if (!top.isEmpty()) {
                        sb.append("\n## Top-level entries\n");
                        int max = Math.min(50, top.size());
                        for (int i = 0; i < max; i++) {
                            ShareStorage.Entry e = top.get(i);
                            if (ListingHandler.isPartFile(e.name())) continue;
                            sb.append("- ").append(e.name()).append(e.isDir() ? "/" : "").append("\n");
                        }
                    }
                } catch (IOException ignored) {
                }
            }
        } else if (share.kind == ShareKind.WEBSITE) {
            sb.append("- Static website served at /\n");
            if (share.formsEnabled) {
                sb.append("- Form endpoint: POST /_ps/forms/<name>\n");
            }
        } else if (share.kind == ShareKind.DROPBOX) {
            sb.append("- Upload-only drop box.\n");
        }
        byte[] data = sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Response r = Response.bytes(200, "text/plain; charset=utf-8",
                "HEAD".equalsIgnoreCase(request.method) ? new byte[0] : data)
                .header("Cache-Control", "private, no-store");
        if ("HEAD".equalsIgnoreCase(request.method)) {
            r.header("Content-Length", String.valueOf(data.length));
        }
        return r;
    }

    private String expiryLine() {
        if (share.expiresAt == null || share.expiresAt <= 0) return "";
        return "This link works until " + EXPIRY_FMT.format(Instant.ofEpochMilli(share.expiresAt)) + ".";
    }

    private static boolean isStateChanging(String method) {
        return "POST".equalsIgnoreCase(method)
                || "PATCH".equalsIgnoreCase(method)
                || "DELETE".equalsIgnoreCase(method)
                || "PUT".equalsIgnoreCase(method);
    }
}
