package dev.tanzir.pocketserver.http;

import dev.tanzir.pocketserver.data.PasswordHasher;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Resumable chunked upload handler (POST/PATCH/HEAD/DELETE /_ps/upload).
 * Never overwrites existing files, keeps chunks <= 32 MiB for Cloudflare free-plan compatibility,
 * and persists upload state to filesDir/uploads.json so restarts resume seamlessly.
 */
public final class UploadHandler {
    public static final int CHUNK_SIZE = 32 * 1024 * 1024; // 32 MiB
    public static final long STALE_AGE_MS = 24L * 60L * 60L * 1000L;

    public interface UploadListener {
        void onUploadComplete(String shareId, String finalName, String finalPath, Request request);
        void onStorageMutated();
    }

    public static final class UploadRecord {
        public final String id;
        public final String shareId;
        public final String dirPath;
        public final String partName;
        public final String partPath;
        public final String finalName;
        public final long size;
        public long offset;
        public final long created;
        public long updated;

        public UploadRecord(String id, String shareId, String dirPath, String partName,
                            String partPath, String finalName, long size, long offset,
                            long created, long updated) {
            this.id = id;
            this.shareId = shareId;
            this.dirPath = dirPath;
            this.partName = partName;
            this.partPath = partPath;
            this.finalName = finalName;
            this.size = size;
            this.offset = offset;
            this.created = created;
            this.updated = updated;
        }
    }

    private final ShareDescriptor share;
    private final ShareStorage storage;
    private final File stateFile;
    private final LongSupplier clock;
    private final BooleanSupplier hotSupplier;
    private final ActivityLog activityLog;
    private final Map<String, UploadRecord> uploads = new LinkedHashMap<>();
    private volatile UploadListener listener;

    public UploadHandler(ShareDescriptor share, ShareStorage storage, File stateFile,
                         ActivityLog activityLog, BooleanSupplier hotSupplier, LongSupplier clock) {
        this.share = share;
        this.storage = storage;
        this.stateFile = stateFile;
        this.activityLog = activityLog;
        this.hotSupplier = hotSupplier == null ? () -> false : hotSupplier;
        this.clock = clock == null ? System::currentTimeMillis : clock;
        load();
    }

    public void setListener(UploadListener listener) {
        this.listener = listener;
    }

    public boolean canUpload(AuthGate.Session session) {
        if (share.kind == ShareKind.DROPBOX) return true;
        if (share.kind == ShareKind.FOLDER) {
            return share.allowUploads || (session != null && session.uploadOnly);
        }
        return false;
    }

    public Response handle(String normalizedPath, Request request, AuthGate.Session session, Pages pages) throws IOException {
        if (!canUpload(session)) {
            return pages.renderStandardError(share, 403);
        }
        if ("/_ps/upload".equals(normalizedPath)) {
            if (!"POST".equalsIgnoreCase(request.method)) {
                return pages.renderError(share, 405, "405", "Method not allowed.");
            }
            return handleInit(request, pages);
        }
        if (normalizedPath.startsWith("/_ps/upload/")) {
            String id = normalizedPath.substring("/_ps/upload/".length());
            if (id.isEmpty() || id.contains("/")) {
                return pages.renderStandardError(share, 404);
            }
            return switch (request.method.toUpperCase()) {
                case "PATCH" -> handlePatch(id, request, pages);
                case "HEAD" -> handleHead(id, pages);
                case "DELETE" -> handleDelete(id, pages);
                default -> pages.renderError(share, 405, "405", "Method not allowed.");
            };
        }
        return null;
    }

    private Response handleInit(Request request, Pages pages) throws IOException {
        if (hotSupplier.getAsBoolean()) {
            return pages.renderStandardError(share, 503).header("Retry-After", "120");
        }
        byte[] body;
        try {
            body = request.readBodyBytes(32 * 1024);
        } catch (Request.BodyTooLargeException e) {
            return pages.renderError(share, 413, "413", "Upload metadata too large.");
        }
        Map<String, Object> json;
        try {
            json = MiniJson.parseObject(new String(body, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return pages.renderError(share, 400, "400", "Invalid upload request.");
        }

        String rawDir = share.kind == ShareKind.DROPBOX ? "/" : MiniJson.optString(json, "path", "/");
        String relativeDir = MiniJson.optString(json, "relativeDir", "");
        String name = MiniJson.optString(json, "name", "");
        long size = MiniJson.optLong(json, "size", -1);

        if (!ShareStorage.validName(name) || size < 0) {
            return pages.renderError(share, 400, "400", "Invalid filename or size.");
        }
        if (ListingHandler.isPartFile(name)) {
            return pages.renderError(share, 400, "400", "Reserved filename.");
        }

        long available = storage.usableSpaceBytes();
        if (available < size) {
            return pages.renderStandardError(share, 507);
        }

        // Resolve target directory + create missing subfolders for relativeDir
        List<String> dirSegs = ShareStorage.parseAndValidatePath(rawDir.startsWith("/") ? rawDir : "/" + rawDir);
        String targetDir = ShareStorage.joinPath(dirSegs);
        if (storage.stat(targetDir) == null) {
            return pages.renderStandardError(share, 404);
        }
        if (!relativeDir.isEmpty()) {
            String cleanRel = relativeDir.startsWith("/") ? relativeDir : "/" + relativeDir;
            List<String> relSegs = ShareStorage.parseAndValidatePath(cleanRel);
            for (String seg : relSegs) {
                storage.mkdir(targetDir, seg);
                targetDir = "/".equals(targetDir) ? "/" + seg : targetDir + "/" + seg;
            }
        }

        String id = "u_" + PasswordHasher.randomTokenBase64Url(12);
        String partName = "." + name + "." + id + ".pspart";
        // Ensure partName fits 255 UTF-8 bytes
        if (partName.getBytes(StandardCharsets.UTF_8).length > 250) {
            partName = "." + id + ".pspart";
        }
        storage.create(targetDir, partName, "application/octet-stream");
        String partPath = "/".equals(targetDir) ? "/" + partName : targetDir + "/" + partName;

        long now = clock.getAsLong();
        UploadRecord rec = new UploadRecord(id, share.id, targetDir, partName, partPath, name, size, 0, now, now);

        // Zero-byte file finishes immediately if size == 0
        if (size == 0) {
            String finalUnique = finalizeUpload(rec, request);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", id);
            out.put("offset", 0);
            out.put("chunk", CHUNK_SIZE);
            out.put("done", true);
            out.put("name", finalUnique);
            return Response.json(200, MiniJson.stringify(out)).header("Cache-Control", "no-store");
        }

        synchronized (uploads) {
            uploads.put(id, rec);
            saveLocked();
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("offset", 0);
        out.put("chunk", CHUNK_SIZE);
        return Response.json(200, MiniJson.stringify(out)).header("Cache-Control", "no-store");
    }

    private Response handlePatch(String id, Request request, Pages pages) throws IOException {
        UploadRecord rec;
        synchronized (uploads) {
            rec = uploads.get(id);
        }
        if (rec == null || !share.id.equals(rec.shareId)) {
            return pages.renderStandardError(share, 404);
        }

        String offsetHeader = request.header("Upload-Offset");
        if (offsetHeader == null) {
            return pages.renderError(share, 400, "400", "Missing Upload-Offset header.");
        }
        long clientOffset;
        try {
            clientOffset = Long.parseLong(offsetHeader.trim());
        } catch (NumberFormatException e) {
            return pages.renderError(share, 400, "400", "Invalid Upload-Offset.");
        }

        synchronized (rec) {
            if (clientOffset != rec.offset) {
                return Response.empty(409)
                        .header("Upload-Offset", String.valueOf(rec.offset))
                        .header("Cache-Control", "no-store");
            }
            if (!request.chunked && request.contentLength > CHUNK_SIZE) {
                return pages.renderError(share, 413, "413", "Chunk exceeds 32 MiB limit.");
            }
            long written = 0;
            try (ShareStorage.WriteHandle writer = storage.openWrite(rec.partPath, rec.offset)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = request.body.read(buf)) >= 0) {
                    written += n;
                    if (written > CHUNK_SIZE || rec.offset + written > rec.size) {
                        return pages.renderError(share, 413, "413", "Chunk exceeds expected size.");
                    }
                    writer.write(buf, 0, n);
                }
                writer.flush();
            }
            rec.offset += written;
            rec.updated = clock.getAsLong();

            if (rec.offset >= rec.size) {
                String finalUnique = finalizeUpload(rec, request);
                synchronized (uploads) {
                    uploads.remove(id);
                    saveLocked();
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("done", true);
                out.put("name", finalUnique);
                return Response.json(200, MiniJson.stringify(out))
                        .header("Upload-Offset", String.valueOf(rec.offset))
                        .header("Cache-Control", "no-store");
            } else {
                synchronized (uploads) {
                    saveLocked();
                }
                return Response.empty(204)
                        .header("Upload-Offset", String.valueOf(rec.offset))
                        .header("Cache-Control", "no-store");
            }
        }
    }

    private Response handleHead(String id, Pages pages) {
        UploadRecord rec;
        synchronized (uploads) {
            rec = uploads.get(id);
        }
        if (rec == null || !share.id.equals(rec.shareId)) {
            return pages.renderStandardError(share, 404);
        }
        return Response.empty(204)
                .header("Upload-Offset", String.valueOf(rec.offset))
                .header("Upload-Length", String.valueOf(rec.size))
                .header("Cache-Control", "no-store");
    }

    private Response handleDelete(String id, Pages pages) throws IOException {
        UploadRecord rec;
        synchronized (uploads) {
            rec = uploads.remove(id);
            if (rec != null) saveLocked();
        }
        if (rec == null || !share.id.equals(rec.shareId)) {
            return pages.renderStandardError(share, 404);
        }
        try {
            storage.delete(rec.partPath);
        } catch (IOException ignored) {
        }
        return Response.empty(204).header("Cache-Control", "no-store");
    }

    private String finalizeUpload(UploadRecord rec, Request request) throws IOException {
        String unique = storage.uniqueName(rec.dirPath, rec.finalName);
        ShareStorage.Entry renamed = storage.rename(rec.partPath, unique);
        String finalName = renamed != null ? renamed.name() : unique;
        String finalPath = ("/".equals(rec.dirPath) ? "" : rec.dirPath) + "/" + finalName;
        if (activityLog != null) {
            activityLog.recordUpload(finalName, request);
        }
        UploadListener l = listener;
        if (l != null) {
            l.onStorageMutated();
            l.onUploadComplete(share.id, finalName, finalPath, request);
        }
        return finalName;
    }

    public int cleanupStale() {
        long cutoff = clock.getAsLong() - STALE_AGE_MS;
        int removed = 0;
        synchronized (uploads) {
            Iterator<Map.Entry<String, UploadRecord>> it = uploads.entrySet().iterator();
            while (it.hasNext()) {
                UploadRecord rec = it.next().getValue();
                if (share.id.equals(rec.shareId) && rec.updated < cutoff) {
                    try {
                        storage.delete(rec.partPath);
                    } catch (IOException ignored) {
                    }
                    it.remove();
                    removed++;
                }
            }
            if (removed > 0) saveLocked();
        }
        return removed;
    }

    @SuppressWarnings("unchecked")
    private void load() {
        if (stateFile == null || !stateFile.exists()) return;
        try {
            String raw = readUtf8(stateFile);
            List<Object> arr = MiniJson.parseArray(raw);
            synchronized (uploads) {
                for (Object item : arr) {
                    if (!(item instanceof Map<?, ?> mRaw)) continue;
                    Map<String, Object> m = (Map<String, Object>) mRaw;
                    String id = MiniJson.optString(m, "id", "");
                    String sid = MiniJson.optString(m, "shareId", "");
                    if (id.isEmpty()) continue;
                    UploadRecord rec = new UploadRecord(
                            id,
                            sid,
                            MiniJson.optString(m, "dirPath", "/"),
                            MiniJson.optString(m, "partName", ""),
                            MiniJson.optString(m, "partPath", ""),
                            MiniJson.optString(m, "finalName", ""),
                            MiniJson.optLong(m, "size", 0),
                            MiniJson.optLong(m, "offset", 0),
                            MiniJson.optLong(m, "created", 0),
                            MiniJson.optLong(m, "updated", 0)
                    );
                    uploads.put(id, rec);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveLocked() {
        if (stateFile == null) return;
        try {
            File parent = stateFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            List<Map<String, Object>> arr = new ArrayList<>();
            for (UploadRecord r : uploads.values()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", r.id);
                m.put("shareId", r.shareId);
                m.put("dirPath", r.dirPath);
                m.put("partName", r.partName);
                m.put("partPath", r.partPath);
                m.put("finalName", r.finalName);
                m.put("size", r.size);
                m.put("offset", r.offset);
                m.put("created", r.created);
                m.put("updated", r.updated);
                arr.add(m);
            }
            byte[] bytes = MiniJson.stringify(arr).getBytes(StandardCharsets.UTF_8);
            File tmp = new File(stateFile.getParentFile(), stateFile.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
                fos.getFD().sync();
            }
            if (!tmp.renameTo(stateFile)) {
                try (FileOutputStream fos = new FileOutputStream(stateFile)) {
                    fos.write(bytes);
                    fos.getFD().sync();
                }
                tmp.delete();
            }
        } catch (IOException ignored) {
        }
    }

    private static String readUtf8(File file) throws IOException {
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) >= 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
