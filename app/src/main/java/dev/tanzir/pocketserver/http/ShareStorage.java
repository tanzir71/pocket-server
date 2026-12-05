package dev.tanzir.pocketserver.http;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public interface ShareStorage {

    record Entry(
            String name,
            String path,
            boolean isDir,
            long size,
            long lastModified,
            String mime,
            String docId,
            int childCount,
            long durationMs
    ) {
        public Entry(String name, String path, boolean isDir, long size, long lastModified, String mime) {
            this(name, path, isDir, size, lastModified, mime, null, -1, -1);
        }
    }

    interface ReadHandle extends Closeable {
        long size();
        boolean isSeekable();
        InputStream streamFrom(long offset) throws IOException;
    }

    interface WriteHandle extends Closeable {
        void write(byte[] buffer, int off, int len) throws IOException;
        void flush() throws IOException;
    }

    final class InvalidPathException extends IllegalArgumentException {
        public InvalidPathException(String message) {
            super(message);
        }
    }

    Entry stat(String normalizedPath) throws IOException;

    List<Entry> list(String normalizedDirPath) throws IOException;

    ReadHandle openRead(String normalizedPath) throws IOException;

    Entry create(String normalizedDirPath, String name, String mime) throws IOException;

    WriteHandle openWrite(String normalizedPath, long offset) throws IOException;

    Entry mkdir(String normalizedDirPath, String name) throws IOException;

    Entry rename(String normalizedPath, String newName) throws IOException;

    boolean delete(String normalizedPath) throws IOException;

    String uniqueName(String normalizedDirPath, String desiredName) throws IOException;

    byte[] thumbnail(String normalizedPath, int sizePx) throws IOException;

    default long usableSpaceBytes() {
        return Long.MAX_VALUE;
    }

    static boolean validName(String name) {
        if (name == null || name.isEmpty()) return false;
        if (".".equals(name) || "..".equals(name)) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\' || c == '\0') return false;
        }
        return name.getBytes(StandardCharsets.UTF_8).length <= 255;
    }

    /**
     * Validates a raw URL path (before percent-decoding) and returns clean segments.
     * Decodes percent-encoding ONCE per segment; rejects traversal, backslashes, NULs,
     * and encoded slashes (%2F / %2f) inside a segment.
     */
    static List<String> parseAndValidatePath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty() || rawPath.charAt(0) != '/') {
            throw new InvalidPathException("Path must start with /");
        }
        if (rawPath.indexOf('\\') >= 0 || rawPath.indexOf('\0') >= 0) {
            throw new InvalidPathException("Forbidden character in path");
        }
        List<String> segments = new ArrayList<>();
        int start = 1;
        int len = rawPath.length();
        while (start < len) {
            int slash = rawPath.indexOf('/', start);
            int end = slash < 0 ? len : slash;
            String rawSeg = rawPath.substring(start, end);
            if (!rawSeg.isEmpty()) {
                String decoded = percentDecodeOnce(rawSeg);
                if (!validName(decoded)) {
                    throw new InvalidPathException("Invalid path segment");
                }
                segments.add(decoded);
            } else if (slash >= 0) {
                // Reject empty double-slash traversal tricks? Normalizing // -> / is harmless,
                // except we keep clean segments.
            }
            if (slash < 0) break;
            start = slash + 1;
        }
        return segments;
    }

    static String joinPath(List<String> segments) {
        if (segments.isEmpty()) return "/";
        StringBuilder sb = new StringBuilder();
        for (String seg : segments) {
            sb.append('/').append(seg);
        }
        return sb.toString();
    }

    static String percentDecodeOnce(String raw) {
        int len = raw.length();
        byte[] out = new byte[len];
        int outLen = 0;
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c == '%') {
                if (i + 2 >= len) throw new InvalidPathException("Incomplete percent encoding");
                int hi = hexDigit(raw.charAt(i + 1));
                int lo = hexDigit(raw.charAt(i + 2));
                if (hi < 0 || lo < 0) throw new InvalidPathException("Invalid percent encoding");
                int b = (hi << 4) | lo;
                if (b == 0) throw new InvalidPathException("NUL byte in path");
                out[outLen++] = (byte) b;
                i += 2;
            } else {
                if (c < 0x80) {
                    out[outLen++] = (byte) c;
                } else {
                    byte[] utf8 = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                    if (outLen + utf8.length > out.length) {
                        byte[] grown = new byte[Math.max(out.length * 2, outLen + utf8.length)];
                        System.arraycopy(out, 0, grown, 0, outLen);
                        out = grown;
                    }
                    System.arraycopy(utf8, 0, out, outLen, utf8.length);
                    outLen += utf8.length;
                }
            }
        }
        return new String(out, 0, outLen, StandardCharsets.UTF_8);
    }

    static String percentEncodeSegment(String segment) {
        byte[] bytes = segment.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int u = b & 0xFF;
            if ((u >= 'a' && u <= 'z') || (u >= 'A' && u <= 'Z') || (u >= '0' && u <= '9')
                    || u == '-' || u == '.' || u == '_' || u == '~') {
                sb.append((char) u);
            } else {
                sb.append('%');
                sb.append(HEX[(u >>> 4) & 0x0F]);
                sb.append(HEX[u & 0x0F]);
            }
        }
        return sb.toString();
    }

    static String percentEncodePath(String normalizedPath) {
        if (normalizedPath == null || normalizedPath.isEmpty() || "/".equals(normalizedPath)) {
            return "/";
        }
        boolean trailingSlash = normalizedPath.endsWith("/");
        String[] parts = normalizedPath.split("/");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            sb.append('/').append(percentEncodeSegment(part));
        }
        if (sb.length() == 0) sb.append('/');
        else if (trailingSlash) sb.append('/');
        return sb.toString();
    }

    static String[] splitNameAndExtension(String desiredName) {
        int dot = desiredName.lastIndexOf('.');
        if (dot > 0 && dot < desiredName.length() - 1) {
            return new String[]{desiredName.substring(0, dot), desiredName.substring(dot)};
        }
        return new String[]{desiredName, ""};
    }

    char[] HEX = "0123456789ABCDEF".toCharArray();

    private static int hexDigit(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    /** Utility wrapper for a SeekableByteChannel as an InputStream starting at a given offset. */
    static InputStream channelInputStream(SeekableByteChannel channel, long offset) throws IOException {
        channel.position(offset);
        return new InputStream() {
            private final byte[] one = new byte[1];

            @Override
            public int read() throws IOException {
                int n = read(one, 0, 1);
                return n < 0 ? -1 : (one[0] & 0xFF);
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) return 0;
                return channel.read(ByteBuffer.wrap(b, off, len));
            }

            @Override
            public void close() throws IOException {
                channel.close();
            }
        };
    }

    static WriteHandle outputStreamWriteHandle(OutputStream out) {
        return new WriteHandle() {
            @Override
            public void write(byte[] buffer, int off, int len) throws IOException {
                out.write(buffer, off, len);
            }

            @Override
            public void flush() throws IOException {
                out.flush();
            }

            @Override
            public void close() throws IOException {
                out.close();
            }
        };
    }
}
