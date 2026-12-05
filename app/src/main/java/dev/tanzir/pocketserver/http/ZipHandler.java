package dev.tanzir.pocketserver.http;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Streams a zip archive of a folder (GET /_ps/zip?path=/dir) or selection (POST /_ps/zip).
 * Uses Deflater.NO_COMPRESSION (level 0) so media streams quickly without recompressing.
 */
public final class ZipHandler {
    public static final int MAX_ENTRIES = 5_000;
    private static final int COPY_BUFFER_SIZE = 128 * 1024;

    private final ShareDescriptor share;
    private final ShareStorage storage;
    private final ActivityLog activityLog;
    private final BooleanSupplier hotSupplier;

    public ZipHandler(ShareDescriptor share, ShareStorage storage,
                      ActivityLog activityLog, BooleanSupplier hotSupplier) {
        this.share = share;
        this.storage = storage;
        this.activityLog = activityLog;
        this.hotSupplier = hotSupplier == null ? () -> false : hotSupplier;
    }

    public Response handle(Request request, AuthGate.Session session, Pages pages) throws IOException {
        if (share.kind != ShareKind.FOLDER || (session != null && session.uploadOnly)) {
            return pages.renderStandardError(share, 404);
        }
        if (hotSupplier.getAsBoolean()) {
            return pages.renderStandardError(share, 503).header("Retry-After", "120");
        }

        List<String> targetPaths = new ArrayList<>();
        String zipLabel;

        if ("GET".equalsIgnoreCase(request.method)) {
            String dirPath = request.queryParams().getOrDefault("path", "/");
            List<String> segs = ShareStorage.parseAndValidatePath(dirPath.startsWith("/") ? dirPath : "/" + dirPath);
            String normalized = ShareStorage.joinPath(segs);
            ShareStorage.Entry dir = storage.stat(normalized);
            if (dir == null || !dir.isDir()) {
                return pages.renderStandardError(share, 404);
            }
            targetPaths.add(normalized);
            zipLabel = segs.isEmpty() ? "all" : segs.get(segs.size() - 1);
        } else if ("POST".equalsIgnoreCase(request.method)) {
            byte[] body;
            try {
                body = request.readBodyBytes(512 * 1024);
            } catch (Request.BodyTooLargeException e) {
                return pages.renderError(share, 413, "413", "Selection too large.");
            }
            String contentType = request.header("Content-Type");
            if (contentType != null && contentType.contains("application/json")) {
                Map<String, Object> obj = MiniJson.parseObject(new String(body, StandardCharsets.UTF_8));
                Object rawPaths = obj.get("paths");
                if (rawPaths instanceof List<?> list) {
                    for (Object item : list) {
                        if (item instanceof String s && !s.isEmpty()) targetPaths.add(s);
                    }
                }
            } else {
                Map<String, List<String>> form = Request.parseFormUrlEncodedMulti(new String(body, StandardCharsets.UTF_8));
                List<String> paths = form.get("paths");
                if (paths != null) targetPaths.addAll(paths);
            }
            if (targetPaths.isEmpty()) {
                return pages.renderError(share, 400, "400", "No files selected.");
            }
            zipLabel = "selection";
        } else {
            return pages.renderError(share, 405, "405", "Method not allowed.");
        }

        List<ZipItem> items = new ArrayList<>();
        for (String raw : targetPaths) {
            List<String> segs = ShareStorage.parseAndValidatePath(raw.startsWith("/") ? raw : "/" + raw);
            String norm = ShareStorage.joinPath(segs);
            ShareStorage.Entry entry = storage.stat(norm);
            if (entry == null || ListingHandler.isPartFile(entry.name())) continue;
            if (entry.isDir()) {
                String basePrefix = targetPaths.size() == 1 && "GET".equalsIgnoreCase(request.method)
                        ? "" : entry.name() + "/";
                collectDirectory(norm, basePrefix, items);
            } else {
                items.add(new ZipItem(entry.name(), entry));
            }
            if (items.size() > MAX_ENTRIES) {
                return pages.renderError(share, 400, "400", "Too many files selected (limit is 5,000).");
            }
        }

        String fileName = share.name + " " + zipLabel + ".zip";
        Response resp = Response.stream(200, "application/zip", -1, false, out -> {
            ZipOutputStream zos = new ZipOutputStream(out);
            zos.setLevel(Deflater.NO_COMPRESSION);
            byte[] buf = new byte[COPY_BUFFER_SIZE];
            int writtenFiles = 0;
            for (ZipItem item : items) {
                ZipEntry ze = new ZipEntry(item.zipPath());
                if (item.entry().lastModified() > 0) {
                    ze.setTime(item.entry().lastModified());
                }
                zos.putNextEntry(ze);
                try (ShareStorage.ReadHandle rh = storage.openRead(item.entry().path());
                     InputStream is = rh.streamFrom(0)) {
                    int n;
                    while ((n = is.read(buf)) >= 0) {
                        zos.write(buf, 0, n);
                    }
                }
                zos.closeEntry();
                writtenFiles++;
            }
            zos.finish();
            zos.flush();
            if (activityLog != null) {
                activityLog.recordZip(writtenFiles, request);
            }
        });
        resp.header("Content-Disposition", FileHandler.contentDispositionAttachment(fileName));
        resp.header("Cache-Control", "no-store");
        return resp;
    }

    private void collectDirectory(String dirPath, String zipPrefix, List<ZipItem> out) throws IOException {
        if (out.size() >= MAX_ENTRIES) return;
        for (ShareStorage.Entry child : storage.list(dirPath)) {
            if (ListingHandler.isPartFile(child.name())) continue;
            if (out.size() >= MAX_ENTRIES) return;
            if (child.isDir()) {
                collectDirectory(child.path(), zipPrefix + child.name() + "/", out);
            } else {
                out.add(new ZipItem(zipPrefix + child.name(), child));
            }
        }
    }

    private record ZipItem(String zipPath, ShareStorage.Entry entry) {}
}
