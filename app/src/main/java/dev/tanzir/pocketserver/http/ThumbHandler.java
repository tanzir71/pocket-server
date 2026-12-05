package dev.tanzir.pocketserver.http;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Generates and caches JPEG thumbnails (128, 256, 512 px) with a 200 MB LRU disk cap
 * and at most 2 concurrent generations.
 */
public final class ThumbHandler {
    public static final long MAX_CACHE_BYTES = 200L * 1024L * 1024L;
    private static final Semaphore GENERATION_SLOTS = new Semaphore(2);

    private final ShareDescriptor share;
    private final ShareStorage storage;
    private final File cacheDir;

    public ThumbHandler(ShareDescriptor share, ShareStorage storage, File cacheRootDir) {
        this.share = share;
        this.storage = storage;
        this.cacheDir = cacheRootDir == null ? null : new File(new File(cacheRootDir, "thumbs"), share.id);
    }

    public Response handle(Request request, AuthGate.Session session, Pages pages) throws IOException {
        if (share.kind != ShareKind.FOLDER || (session != null && session.uploadOnly)) {
            return pages.renderStandardError(share, 404);
        }
        Map<String, String> q = request.queryParams();
        String rawPath = q.get("path");
        if (rawPath == null || rawPath.isEmpty()) {
            return pages.renderError(share, 400, "400", "Missing path.");
        }
        int size = parseSize(q.get("s"));
        List<String> segs = ShareStorage.parseAndValidatePath(rawPath.startsWith("/") ? rawPath : "/" + rawPath);
        String normPath = ShareStorage.joinPath(segs);
        ShareStorage.Entry entry = storage.stat(normPath);
        if (entry == null || entry.isDir() || ListingHandler.isPartFile(entry.name())) {
            return pages.renderStandardError(share, 404);
        }

        String keySeed = (entry.docId() != null ? entry.docId() : entry.path())
                + "|" + entry.lastModified() + "|" + size;
        String cacheName = sha1Hex(keySeed) + ".jpg";
        File cachedFile = cacheDir == null ? null : new File(cacheDir, cacheName);

        if (cachedFile != null && cachedFile.exists() && cachedFile.isFile()) {
            cachedFile.setLastModified(System.currentTimeMillis());
            byte[] data = readBytes(cachedFile);
            return Response.bytes(200, "image/jpeg", data)
                    .header("Cache-Control", "private, max-age=86400");
        }

        boolean acquired;
        try {
            acquired = GENERATION_SLOTS.tryAcquire(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            acquired = false;
        }
        if (!acquired) {
            return Response.text(503, "Thumbnail queue busy").header("Retry-After", "2");
        }
        try {
            byte[] jpeg = storage.thumbnail(normPath, size);
            if (jpeg == null || jpeg.length == 0) {
                return pages.renderStandardError(share, 404);
            }
            if (cachedFile != null) {
                writeCache(cachedFile, jpeg);
            }
            return Response.bytes(200, "image/jpeg", jpeg)
                    .header("Cache-Control", "private, max-age=86400");
        } finally {
            GENERATION_SLOTS.release();
        }
    }

    private void writeCache(File target, byte[] data) {
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(data);
            }
            trimCache(parent);
        } catch (IOException ignored) {
        }
    }

    private static void trimCache(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= MAX_CACHE_BYTES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (File f : files) {
            if (total <= MAX_CACHE_BYTES * 8 / 10) break;
            long len = f.length();
            if (f.delete()) total -= len;
        }
    }

    private static int parseSize(String s) {
        if ("128".equals(s)) return 128;
        if ("512".equals(s)) return 512;
        return 256;
    }

    private static String sha1Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(input.hashCode());
        }
    }

    private static byte[] readBytes(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) f.length());
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) >= 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
