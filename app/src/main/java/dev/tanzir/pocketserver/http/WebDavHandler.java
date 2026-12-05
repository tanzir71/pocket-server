package dev.tanzir.pocketserver.http;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * WebDAV endpoint at /_ps/dav/ (M7):
 * - Always requires AuthGate authentication (returning 401 with WWW-Authenticate Basic ONLY here).
 * - Supports OPTIONS (DAV: 1), PROPFIND (Depth 0 and 1), GET, HEAD.
 * - Supports PUT (<= 100 MB, non-overwriting uniqueName) and MKCOL when allowUploads is enabled.
 * - Supports DELETE and MOVE when allowModify is enabled.
 */
public final class WebDavHandler {
    private static final String DAV_PREFIX = "/_ps/dav";
    private static final long MAX_PUT_BYTES = 100L * 1024L * 1024L;

    private final ShareDescriptor share;
    private final ShareStorage storage;
    private final AuthGate authGate;
    private final ActivityLog activityLog;

    public WebDavHandler(ShareDescriptor share, ShareStorage storage, AuthGate authGate, ActivityLog activityLog) {
        this.share = share;
        this.storage = storage;
        this.authGate = authGate;
        this.activityLog = activityLog;
    }

    public Response handle(String normalizedPath, Request request, Pages pages) throws IOException {
        if (share.kind == ShareKind.DROPBOX) {
            return pages.renderStandardError(share, 404);
        }

        // Authenticate via AuthGate (Basic auth or session cookie); challenge with WWW-Authenticate ONLY under /_ps/dav/
        AuthGate.Session session = authGate.authenticate(request);
        if (session == null) {
            if (authGate.isBlocked(request.clientIp)) {
                return Response.text(429, "Too many wrong password tries. Try again in 15 minutes.")
                        .header("Retry-After", "900")
                        .header("Cache-Control", "no-store");
            }
            return Response.empty(401)
                    .header("WWW-Authenticate", "Basic realm=\"Pocket Server\", charset=\"UTF-8\"")
                    .header("Cache-Control", "no-store");
        }
        if (session.uploadOnly) {
            return pages.renderError(share, 403, "403", "WebDAV is not available on upload-only links.");
        }

        String relPath = stripDavPrefix(normalizedPath);
        String method = request.method.toUpperCase(Locale.ROOT);

        return switch (method) {
            case "OPTIONS" -> handleOptions();
            case "PROPFIND" -> handlePropfind(relPath, request, pages);
            case "GET", "HEAD" -> handleGetOrHead(relPath, request, session, pages);
            case "PUT" -> handlePut(relPath, request, pages);
            case "MKCOL" -> handleMkcol(relPath, pages);
            case "DELETE" -> handleDelete(relPath, pages);
            case "MOVE" -> handleMove(relPath, request, pages);
            default -> pages.renderError(share, 405, "405", "Method not allowed.");
        };
    }

    private Response handleOptions() {
        StringBuilder allow = new StringBuilder("OPTIONS, PROPFIND, GET, HEAD");
        if (share.kind == ShareKind.FOLDER && share.allowUploads) {
            allow.append(", PUT, MKCOL");
        }
        if (share.kind == ShareKind.FOLDER && share.allowModify) {
            allow.append(", DELETE, MOVE");
        }
        return Response.empty(200)
                .header("DAV", "1")
                .header("Allow", allow.toString())
                .header("MS-Author-Via", "DAV")
                .header("Cache-Control", "no-store");
    }

    private Response handlePropfind(String relPath, Request request, Pages pages) throws IOException {
        String depthRaw = request.header("Depth");
        String depth = (depthRaw == null || depthRaw.isBlank()) ? "1" : depthRaw.trim().toLowerCase(Locale.ROOT);
        if (!"0".equals(depth) && !"1".equals(depth)) {
            return pages.renderError(share, 403, "403", "Only Depth 0 and Depth 1 are supported.");
        }

        ShareStorage.Entry target = storage.stat(relPath);
        if (target == null || ListingHandler.isPartFile(target.name())) {
            return pages.renderStandardError(share, 404);
        }

        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        xml.append("<D:multistatus xmlns:D=\"DAV:\">\n");
        appendPropResponse(xml, target);

        if ("1".equals(depth) && target.isDir()) {
            for (ShareStorage.Entry child : storage.list(relPath)) {
                if (ListingHandler.isPartFile(child.name())) continue;
                appendPropResponse(xml, child);
            }
        }
        xml.append("</D:multistatus>\n");

        return Response.bytes(207, "application/xml; charset=utf-8", xml.toString().getBytes(StandardCharsets.UTF_8))
                .header("DAV", "1")
                .header("Cache-Control", "no-store");
    }

    private Response handleGetOrHead(String relPath, Request request, AuthGate.Session session, Pages pages) throws IOException {
        ShareStorage.Entry entry = storage.stat(relPath);
        if (entry == null || entry.isDir() || ListingHandler.isPartFile(entry.name())) {
            return pages.renderStandardError(share, 404);
        }
        return FileHandler.serveFile(share, storage, entry, request, session,
                (e, req, sess) -> activityLog.recordDownload(e.name(), req));
    }

    private Response handlePut(String relPath, Request request, Pages pages) throws IOException {
        if (share.kind != ShareKind.FOLDER || !share.allowUploads) {
            return pages.renderError(share, 403, "403", "Uploads are off on this share.");
        }
        if ("/".equals(relPath)) {
            return pages.renderError(share, 400, "400", "Cannot upload directly to root path.");
        }
        if (request.contentLength > MAX_PUT_BYTES) {
            return pages.renderError(share, 413, "413", "WebDAV PUT exceeds 100 MB.");
        }
        int lastSlash = relPath.lastIndexOf('/');
        String parentPath = lastSlash <= 0 ? "/" : relPath.substring(0, lastSlash);
        String name = relPath.substring(lastSlash + 1);
        if (!ShareStorage.validName(name) || ListingHandler.isPartFile(name)) {
            return pages.renderError(share, 400, "400", "Invalid file name.");
        }

        String finalName = storage.uniqueName(parentPath, name);
        String finalPath = "/".equals(parentPath) ? ("/" + finalName) : (parentPath + "/" + finalName);
        String mime = Mime.forFilename(finalName);
        storage.create(parentPath, finalName, mime);
        long written = 0;
        try (ShareStorage.WriteHandle out = storage.openWrite(finalPath, 0L)) {
            if (request.body != null) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = request.body.read(buf)) >= 0) {
                    written += n;
                    if (written > MAX_PUT_BYTES) {
                        storage.delete(finalPath);
                        return pages.renderError(share, 413, "413", "WebDAV PUT exceeds 100 MB.");
                    }
                    out.write(buf, 0, n);
                }
            }
            out.flush();
        }
        activityLog.recordUpload(finalName, request);
        return Response.empty(201).header("Cache-Control", "no-store");
    }

    private Response handleMkcol(String relPath, Pages pages) throws IOException {
        if (share.kind != ShareKind.FOLDER || !share.allowUploads) {
            return pages.renderError(share, 403, "403", "Uploads are off on this share.");
        }
        if ("/".equals(relPath)) {
            return pages.renderError(share, 405, "405", "Root collection already exists.");
        }
        if (storage.stat(relPath) != null) {
            return pages.renderError(share, 405, "405", "Target already exists.");
        }
        int lastSlash = relPath.lastIndexOf('/');
        String parentPath = lastSlash <= 0 ? "/" : relPath.substring(0, lastSlash);
        String name = relPath.substring(lastSlash + 1);
        if (!ShareStorage.validName(name)) {
            return pages.renderError(share, 400, "400", "Invalid folder name.");
        }
        storage.mkdir(parentPath, name);
        return Response.empty(201).header("Cache-Control", "no-store");
    }

    private Response handleDelete(String relPath, Pages pages) throws IOException {
        if (share.kind != ShareKind.FOLDER || !share.allowModify) {
            return pages.renderError(share, 403, "403", "Delete is off on this share.");
        }
        if ("/".equals(relPath)) {
            return pages.renderError(share, 403, "403", "Cannot delete root folder.");
        }
        if (!storage.delete(relPath)) {
            return pages.renderStandardError(share, 404);
        }
        return Response.empty(204).header("Cache-Control", "no-store");
    }

    private Response handleMove(String relPath, Request request, Pages pages) throws IOException {
        if (share.kind != ShareKind.FOLDER || !share.allowModify) {
            return pages.renderError(share, 403, "403", "Rename is off on this share.");
        }
        String destHeader = request.header("Destination");
        if (destHeader == null || destHeader.isBlank()) {
            return pages.renderError(share, 400, "400", "Missing Destination header.");
        }
        String destPath;
        try {
            URI uri = URI.create(destHeader.trim());
            destPath = uri.getRawPath();
        } catch (Exception e) {
            return pages.renderError(share, 400, "400", "Invalid Destination header.");
        }
        List<String> destSegs = ShareStorage.parseAndValidatePath(destPath);
        String destNorm = ShareStorage.joinPath(destSegs);
        if (!destNorm.startsWith(DAV_PREFIX + "/")) {
            return pages.renderError(share, 403, "403", "Destination must stay inside WebDAV.");
        }
        String destRel = stripDavPrefix(destNorm);
        int srcSlash = relPath.lastIndexOf('/');
        int dstSlash = destRel.lastIndexOf('/');
        String srcParent = srcSlash <= 0 ? "/" : relPath.substring(0, srcSlash);
        String dstParent = dstSlash <= 0 ? "/" : destRel.substring(0, dstSlash);
        if (!srcParent.equals(dstParent)) {
            return pages.renderError(share, 403, "403", "Cross-folder MOVE is not supported.");
        }
        String newName = destRel.substring(dstSlash + 1);
        if (!ShareStorage.validName(newName)) {
            return pages.renderError(share, 400, "400", "Invalid destination name.");
        }
        storage.rename(relPath, newName);
        return Response.empty(201).header("Cache-Control", "no-store");
    }

    private static void appendPropResponse(StringBuilder xml, ShareStorage.Entry entry) {
        String href = DAV_PREFIX + ShareStorage.percentEncodePath(entry.path());
        if (entry.isDir() && !href.endsWith("/")) href += "/";
        xml.append("  <D:response>\n");
        xml.append("    <D:href>").append(escapeXml(href)).append("</D:href>\n");
        xml.append("    <D:propstat>\n");
        xml.append("      <D:prop>\n");
        xml.append("        <D:displayname>").append(escapeXml(entry.name())).append("</D:displayname>\n");
        if (entry.isDir()) {
            xml.append("        <D:resourcetype><D:collection/></D:resourcetype>\n");
        } else {
            xml.append("        <D:resourcetype/>\n");
            xml.append("        <D:getcontentlength>").append(entry.size()).append("</D:getcontentlength>\n");
            xml.append("        <D:getcontenttype>").append(escapeXml(Mime.forFilename(entry.name(), entry.mime()))).append("</D:getcontenttype>\n");
            xml.append("        <D:getetag>\"").append(entry.size()).append('-').append(entry.lastModified()).append("\"</D:getetag>\n");
        }
        if (entry.lastModified() > 0) {
            xml.append("        <D:getlastmodified>").append(escapeXml(FileHandler.formatHttpDate(entry.lastModified()))).append("</D:getlastmodified>\n");
        }
        xml.append("      </D:prop>\n");
        xml.append("      <D:status>HTTP/1.1 200 OK</D:status>\n");
        xml.append("    </D:propstat>\n");
        xml.append("  </D:response>\n");
    }

    private static String stripDavPrefix(String normalizedPath) {
        if (DAV_PREFIX.equals(normalizedPath) || (DAV_PREFIX + "/").equals(normalizedPath)) {
            return "/";
        }
        String sub = normalizedPath.substring(DAV_PREFIX.length());
        return sub.isEmpty() ? "/" : sub;
    }

    private static String escapeXml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}
