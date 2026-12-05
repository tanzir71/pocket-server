package dev.tanzir.pocketserver.http;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Routes incoming HTTP requests for one share based on path, share kind, auth, and reach rules.
 */
public final class Router {
    @FunctionalInterface
    public interface ExtensionHandler {
        Response handle(Request request, AuthGate.Session session, ShareDescriptor share,
                        ShareStorage storage, Pages pages) throws IOException;
    }

    private final ShareDescriptor share;
    private final ShareStorage storage;
    private final AuthGate authGate;
    private final Pages pages;
    private volatile Predicate<Request> reachPredicate = req -> true;
    private volatile BooleanSupplier hotSupplier = () -> false;
    private volatile FileHandler.DownloadCallback downloadCallback;
    private volatile ExtensionHandler extensionHandler;

    public Router(ShareDescriptor share, ShareStorage storage, AuthGate authGate, Pages pages) {
        this.share = share;
        this.storage = storage;
        this.authGate = authGate;
        this.pages = pages;
    }

    public ShareDescriptor share() {
        return share;
    }

    public ShareStorage storage() {
        return storage;
    }

    public AuthGate authGate() {
        return authGate;
    }

    public Pages pages() {
        return pages;
    }

    public void setReachPredicate(Predicate<Request> predicate) {
        this.reachPredicate = predicate == null ? req -> true : predicate;
    }

    public void setHotSupplier(BooleanSupplier supplier) {
        this.hotSupplier = supplier == null ? () -> false : supplier;
    }

    public void setDownloadCallback(FileHandler.DownloadCallback callback) {
        this.downloadCallback = callback;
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

        // 6. Authentication gate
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

        // 7. CSRF check on all state-changing methods (POST, PATCH, DELETE)
        if (isStateChanging(request.method) && !authGate.verifyCsrf(request, session)) {
            return pages.renderStandardError(share, 403);
        }

        if ("/_ps/logout".equals(normalizedPath) && "POST".equalsIgnoreCase(request.method)) {
            return authGate.handleLogout(request);
        }

        // 8. Extension handlers (M2 uploads, zip, thumbs, list/search API, M5b forms/deploy)
        if (extensionHandler != null) {
            Response ext = extensionHandler.handle(request, session, share, storage, pages);
            if (ext != null) return ext;
        }

        // 9. Kind-specific core routes
        return switch (share.kind) {
            case DROPBOX -> handleDropbox(normalizedPath, request);
            case WEBSITE -> handleWebsite(normalizedPath, request, session);
            case FOLDER -> handleFolder(rawPath, normalizedPath, request, session);
        };
    }

    private Response handleStatic(String normalizedPath, Request request) throws IOException {
        if (!"GET".equalsIgnoreCase(request.method) && !"HEAD".equalsIgnoreCase(request.method)) {
            return pages.renderError(share, 405, "405", "Method not allowed.");
        }
        // Format: /_ps/static/v<ver>/<rest>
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
            // Upload-only guest sessions see dropbox (handled by M2 extension or fallback)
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
            return ListingHandler.renderFolder(share, storage, normalizedPath, request, session, pages);
        }
        return FileHandler.serveFile(share, storage, entry, request, session, downloadCallback);
    }

    private Response handleDropbox(String normalizedPath, Request request) {
        // Dropbox never lists or serves files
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

    private static boolean isStateChanging(String method) {
        return "POST".equalsIgnoreCase(method)
                || "PATCH".equalsIgnoreCase(method)
                || "DELETE".equalsIgnoreCase(method)
                || "PUT".equalsIgnoreCase(method);
    }
}
