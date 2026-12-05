package dev.tanzir.pocketserver.http;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Serves files with ETag, Last-Modified, conditional 304, single-range 206/416,
 * If-Range, 256 KB streaming buffer, and active-content attachment protection for FOLDER shares.
 */
public final class FileHandler {
    private static final int COPY_BUFFER_SIZE = 256 * 1024;
    private static final DateTimeFormatter HTTP_DATE =
            DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.US).withZone(ZoneOffset.UTC);

    public interface DownloadCallback {
        void onComplete(ShareStorage.Entry entry, Request request, AuthGate.Session session);
    }

    private FileHandler() {}

    public static Response serveFile(
            ShareDescriptor share,
            ShareStorage storage,
            ShareStorage.Entry entry,
            Request request,
            AuthGate.Session session,
            DownloadCallback onComplete
    ) throws IOException {
        boolean head = "HEAD".equalsIgnoreCase(request.method);
        long size = entry.size();
        long mtime = entry.lastModified();
        String etag = "\"" + size + "-" + mtime + "\"";
        String lastModified = formatHttpDate(mtime);
        String mime = Mime.forFilename(entry.name(), entry.mime());

        // Conditional requests: If-None-Match / If-Modified-Since
        String ifNoneMatch = request.header("If-None-Match");
        if (ifNoneMatch != null && etagMatches(ifNoneMatch, etag)) {
            return notModified(share, etag, lastModified);
        }
        String ifModifiedSince = request.header("If-Modified-Since");
        if (ifNoneMatch == null && ifModifiedSince != null && mtime > 0) {
            long ims = parseHttpDate(ifModifiedSince);
            if (ims > 0 && (mtime / 1000L) <= (ims / 1000L)) {
                return notModified(share, etag, lastModified);
            }
        }

        ShareStorage.ReadHandle handle = storage.openRead(entry.path());
        long actualSize = handle.size() >= 0 ? handle.size() : size;
        boolean seekable = handle.isSeekable() && actualSize >= 0;

        String rangeHeader = request.header("Range");
        boolean useRange = false;
        long rangeStart = 0;
        long rangeEnd = actualSize - 1;

        if (seekable && rangeHeader != null && !rangeHeader.isBlank()) {
            // Check If-Range validator first
            String ifRange = request.header("If-Range");
            boolean ifRangeOk = true;
            if (ifRange != null && !ifRange.isBlank()) {
                String trimmed = ifRange.trim();
                if (trimmed.startsWith("\"") || trimmed.startsWith("W/\"")) {
                    ifRangeOk = trimmed.equals(etag);
                } else {
                    long irTime = parseHttpDate(trimmed);
                    ifRangeOk = irTime > 0 && (mtime / 1000L) <= (irTime / 1000L);
                }
            }
            if (ifRangeOk) {
                RangeParse parsed = parseSingleRange(rangeHeader, actualSize);
                if (parsed.status == RangeStatus.UNSATISFIABLE) {
                    handle.close();
                    Response r = Response.empty(416)
                            .header("Content-Range", "bytes */" + actualSize)
                            .header("ETag", etag);
                    if (mtime > 0) r.header("Last-Modified", lastModified);
                    return r;
                } else if (parsed.status == RangeStatus.SINGLE) {
                    useRange = true;
                    rangeStart = parsed.start;
                    rangeEnd = parsed.end;
                }
                // MULTIPLE or INVALID falls back to full 200 per spec
            }
        }

        final long start = useRange ? rangeStart : 0;
        final long length = useRange ? (rangeEnd - rangeStart + 1) : actualSize;
        final boolean reachesEnd = actualSize == 0 || (start + length >= actualSize);

        if (head) {
            handle.close();
        }

        Response resp = Response.stream(
                useRange ? 206 : 200,
                mime,
                length,
                head,
                out -> {
                    try (ShareStorage.ReadHandle h = handle;
                         InputStream is = h.streamFrom(start)) {
                        byte[] buf = new byte[COPY_BUFFER_SIZE];
                        long remaining = length;
                        while (remaining < 0 || remaining > 0) {
                            int toRead = remaining < 0 ? buf.length : (int) Math.min(buf.length, remaining);
                            int n = is.read(buf, 0, toRead);
                            if (n < 0) break;
                            out.write(buf, 0, n);
                            if (remaining > 0) remaining -= n;
                        }
                        if (onComplete != null && reachesEnd) {
                            onComplete.onComplete(entry, request, session);
                        }
                    }
                }
        );

        resp.header("ETag", etag);
        if (mtime > 0) resp.header("Last-Modified", lastModified);
        if (seekable) resp.header("Accept-Ranges", "bytes");
        if (useRange) {
            resp.header("Content-Range", "bytes " + rangeStart + "-" + rangeEnd + "/" + actualSize);
        }

        // Cache-Control
        if (share.kind == ShareKind.WEBSITE && !share.passwordEnabled) {
            resp.header("Cache-Control", "public, max-age=300");
        } else {
            resp.header("Cache-Control", "private, max-age=0, must-revalidate");
        }

        // Content-Disposition: attachment for ?dl=1 or active web content in FOLDER shares
        boolean forceDownload = "1".equals(request.queryParams().get("dl"));
        if (share.kind == ShareKind.FOLDER && Mime.isActiveWebContent(entry.name())) {
            forceDownload = true;
        }
        if (forceDownload) {
            resp.header("Content-Disposition", contentDispositionAttachment(entry.name()));
        }

        return resp;
    }

    private static Response notModified(ShareDescriptor share, String etag, String lastModified) {
        Response r = Response.empty(304).header("ETag", etag);
        if (lastModified != null && !lastModified.isEmpty()) {
            r.header("Last-Modified", lastModified);
        }
        if (share.kind == ShareKind.WEBSITE && !share.passwordEnabled) {
            r.header("Cache-Control", "public, max-age=300");
        } else {
            r.header("Cache-Control", "private, max-age=0, must-revalidate");
        }
        return r;
    }

    private static boolean etagMatches(String header, String currentEtag) {
        if ("*".equals(header.trim())) return true;
        for (String part : header.split(",")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("W/")) trimmed = trimmed.substring(2).trim();
            if (trimmed.equals(currentEtag)) return true;
        }
        return false;
    }

    private enum RangeStatus { SINGLE, MULTIPLE_OR_IGNORE, UNSATISFIABLE }

    private record RangeParse(RangeStatus status, long start, long end) {}

    private static RangeParse parseSingleRange(String header, long totalSize) {
        String h = header.trim();
        if (!h.regionMatches(true, 0, "bytes=", 0, 6)) {
            return new RangeParse(RangeStatus.MULTIPLE_OR_IGNORE, 0, 0);
        }
        String spec = h.substring(6).trim();
        if (spec.contains(",")) {
            return new RangeParse(RangeStatus.MULTIPLE_OR_IGNORE, 0, 0);
        }
        if (totalSize <= 0) {
            return new RangeParse(RangeStatus.UNSATISFIABLE, 0, 0);
        }
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return new RangeParse(RangeStatus.MULTIPLE_OR_IGNORE, 0, 0);
        }
        String left = spec.substring(0, dash).trim();
        String right = spec.substring(dash + 1).trim();
        try {
            if (left.isEmpty()) {
                // Suffix range: bytes=-n
                long suffix = Long.parseLong(right);
                if (suffix <= 0) return new RangeParse(RangeStatus.UNSATISFIABLE, 0, 0);
                long start = Math.max(0, totalSize - suffix);
                return new RangeParse(RangeStatus.SINGLE, start, totalSize - 1);
            }
            long start = Long.parseLong(left);
            if (start < 0 || start >= totalSize) {
                return new RangeParse(RangeStatus.UNSATISFIABLE, 0, 0);
            }
            long end = right.isEmpty() ? totalSize - 1 : Math.min(Long.parseLong(right), totalSize - 1);
            if (end < start) {
                return new RangeParse(RangeStatus.UNSATISFIABLE, 0, 0);
            }
            return new RangeParse(RangeStatus.SINGLE, start, end);
        } catch (NumberFormatException e) {
            return new RangeParse(RangeStatus.MULTIPLE_OR_IGNORE, 0, 0);
        }
    }

    public static String formatHttpDate(long epochMillis) {
        if (epochMillis <= 0) return "";
        return HTTP_DATE.format(Instant.ofEpochMilli(epochMillis));
    }

    public static long parseHttpDate(String header) {
        try {
            return ZonedDateTime.parse(header.trim(), HTTP_DATE).toInstant().toEpochMilli();
        } catch (Exception ignored) {
            return -1;
        }
    }

    public static String contentDispositionAttachment(String filename) {
        String asciiFallback = filename.replaceAll("[^\\x20-\\x7E]", "_").replace("\"", "'");
        return "attachment; filename=\"" + asciiFallback + "\"; filename*=UTF-8''"
                + ShareStorage.percentEncodeSegment(filename);
    }
}
