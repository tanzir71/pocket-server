package dev.tanzir.pocketserver.http;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Handles a single client TCP socket with HTTP/1.1 keep-alive, strict header limits,
 * chunked request/response framing, and standard security headers.
 */
public final class Connection {
    public static final int MAX_REQUESTS_PER_CONNECTION = 100;
    public static final int IDLE_TIMEOUT_MS = 15_000;
    public static final int HEADER_TIMEOUT_MS = 30_000;
    public static final int BODY_TIMEOUT_MS = 60_000;
    public static final int MAX_REQUEST_LINE_BYTES = 8 * 1024;
    public static final int MAX_HEADERS_BYTES = 32 * 1024;
    public static final int MAX_HEADER_COUNT = 100;

    private static final String CSP_OWN_HTML =
            "default-src 'self'; img-src 'self' data: blob:; media-src 'self' blob:; "
                    + "style-src 'self'; script-src 'self'; frame-ancestors 'none'; "
                    + "base-uri 'none'; form-action 'self'";

    private final Socket socket;
    private final HttpServer.RequestHandler handler;
    private final HttpServer.ClientConnectionTracker clientTracker;

    public Connection(Socket socket, HttpServer.RequestHandler handler,
                      HttpServer.ClientConnectionTracker clientTracker) {
        this.socket = socket;
        this.handler = handler;
        this.clientTracker = clientTracker;
    }

    public void run() {
        InetAddress remote = socket.getInetAddress();
        String trackedClient = null;
        try {
            socket.setTcpNoDelay(true);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 16 * 1024);
            BufferedOutputStream out = new BufferedOutputStream(socket.getOutputStream(), 32 * 1024);

            for (int reqCount = 0; reqCount < MAX_REQUESTS_PER_CONNECTION; reqCount++) {
                socket.setSoTimeout(reqCount == 0 ? HEADER_TIMEOUT_MS : IDLE_TIMEOUT_MS);

                // Peek for EOF before reading request line
                in.mark(1);
                int firstByte;
                try {
                    firstByte = in.read();
                } catch (SocketTimeoutException timeout) {
                    return;
                }
                if (firstByte < 0) return;
                in.reset();

                socket.setSoTimeout(HEADER_TIMEOUT_MS);
                String requestLine;
                try {
                    requestLine = readLine(in, MAX_REQUEST_LINE_BYTES);
                } catch (LineTooLongException e) {
                    writeResponse(out, Response.text(414, "Request URI too long").closeAfter(), false);
                    return;
                }
                if (requestLine == null) return;
                // Skip optional leading empty CRLF per RFC 9112
                if (requestLine.isEmpty()) {
                    reqCount--;
                    continue;
                }

                String[] parts = requestLine.split(" ");
                if (parts.length != 3 || !parts[2].startsWith("HTTP/")) {
                    writeResponse(out, Response.text(400, "Bad request").closeAfter(), false);
                    return;
                }
                String method = parts[0].toUpperCase(Locale.ROOT);
                String target = parts[1];
                String version = parts[2];

                Map<String, List<String>> headers = new LinkedHashMap<>();
                int headerBytes = 0;
                int headerCount = 0;
                while (true) {
                    String line;
                    try {
                        line = readLine(in, MAX_HEADERS_BYTES - headerBytes);
                    } catch (LineTooLongException e) {
                        writeResponse(out, Response.text(431, "Request headers too large").closeAfter(), false);
                        return;
                    }
                    if (line == null) return;
                    if (line.isEmpty()) break;
                    headerBytes += line.length() + 2;
                    headerCount++;
                    if (headerBytes > MAX_HEADERS_BYTES || headerCount > MAX_HEADER_COUNT) {
                        writeResponse(out, Response.text(431, "Request headers too large").closeAfter(), false);
                        return;
                    }
                    int colon = line.indexOf(':');
                    if (colon <= 0) {
                        writeResponse(out, Response.text(400, "Malformed header").closeAfter(), false);
                        return;
                    }
                    String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String val = line.substring(colon + 1).trim();
                    headers.computeIfAbsent(name, ignored -> new ArrayList<>()).add(val);
                }

                boolean chunked = isChunked(headers);
                long contentLength = -1;
                if (!chunked) {
                    List<String> cls = headers.get("content-length");
                    if (cls != null && !cls.isEmpty()) {
                        try {
                            contentLength = Long.parseLong(cls.get(0).trim());
                            if (contentLength < 0) {
                                writeResponse(out, Response.text(400, "Invalid Content-Length").closeAfter(), false);
                                return;
                            }
                        } catch (NumberFormatException e) {
                            writeResponse(out, Response.text(400, "Invalid Content-Length").closeAfter(), false);
                            return;
                        }
                    } else {
                        contentLength = 0;
                    }
                }

                InputStream bodyStream;
                BoundedInputStream bounded = null;
                ChunkedInputStream chunkedIn = null;
                if (chunked) {
                    chunkedIn = new ChunkedInputStream(in);
                    bodyStream = chunkedIn;
                } else {
                    bounded = new BoundedInputStream(in, contentLength);
                    bodyStream = bounded;
                }

                Request request = new Request(method, target, version, headers, remote,
                        bodyStream, contentLength, chunked);

                // Per-client 8-connection cap
                if (trackedClient == null && clientTracker != null) {
                    if (!clientTracker.acquire(request.clientIp)) {
                        writeResponse(out, Response.text(503, "Too many connections")
                                .header("Retry-After", "5").closeAfter(), false);
                        return;
                    }
                    trackedClient = request.clientIp;
                }

                socket.setSoTimeout(BODY_TIMEOUT_MS);
                Response response = handler.handle(request);
                if (response == null) {
                    response = Response.text(500, "Internal Server Error").closeAfter();
                }

                boolean clientWantsKeepAlive = wantsKeepAlive(version, headers);
                boolean atLimit = (reqCount + 1 >= MAX_REQUESTS_PER_CONNECTION);
                boolean canKeepAlive = clientWantsKeepAlive && !atLimit && !response.closeConnection;

                // Ensure any unread request body is drained before reusing keep-alive socket
                if (canKeepAlive) {
                    if (!drainQuietly(bounded, chunkedIn)) {
                        canKeepAlive = false;
                    }
                }

                writeResponse(out, response, canKeepAlive);
                if (!canKeepAlive) return;
            }
        } catch (IOException ignored) {
            // Client disconnected or timed out
        } finally {
            if (trackedClient != null && clientTracker != null) {
                clientTracker.release(trackedClient);
            }
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static boolean drainQuietly(BoundedInputStream bounded, ChunkedInputStream chunked) {
        try {
            byte[] scratch = new byte[4096];
            if (bounded != null) {
                if (bounded.remaining() > 64 * 1024) return false;
                while (bounded.read(scratch) >= 0) {
                    // drain
                }
            } else if (chunked != null && !chunked.isEof()) {
                int drained = 0;
                int n;
                while ((n = chunked.read(scratch)) >= 0) {
                    drained += n;
                    if (drained > 64 * 1024) return false;
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static void writeResponse(OutputStream out, Response response, boolean keepAlive) throws IOException {
        StringBuilder head = new StringBuilder(256);
        head.append("HTTP/1.1 ").append(response.status).append(' ').append(response.reason).append("\r\n");

        if (!response.hasHeader("Server")) {
            head.append("Server: PocketServer/2\r\n");
        }
        if (!response.hasHeader("X-Content-Type-Options")) {
            head.append("X-Content-Type-Options: nosniff\r\n");
        }
        if (!response.hasHeader("Referrer-Policy")) {
            head.append("Referrer-Policy: no-referrer\r\n");
        }
        if (response.isOwnHtml) {
            if (!response.hasHeader("Content-Security-Policy")) {
                head.append("Content-Security-Policy: ").append(CSP_OWN_HTML).append("\r\n");
            }
            if (!response.hasHeader("X-Frame-Options")) {
                head.append("X-Frame-Options: DENY\r\n");
            }
        }

        boolean noBodyStatus = response.status == 204 || response.status == 304
                || (response.status >= 100 && response.status < 200);
        boolean useChunked = !noBodyStatus && response.contentLength < 0 && !response.headOnly;

        for (Map.Entry<String, List<String>> entry : response.headers.entrySet()) {
            String key = entry.getKey();
            if ("Connection".equalsIgnoreCase(key) || "Transfer-Encoding".equalsIgnoreCase(key)) continue;
            if ("Content-Length".equalsIgnoreCase(key) && useChunked) continue;
            for (String value : entry.getValue()) {
                head.append(key).append(": ").append(value).append("\r\n");
            }
        }

        if (useChunked) {
            head.append("Transfer-Encoding: chunked\r\n");
        } else if (!noBodyStatus && !response.hasHeader("Content-Length") && response.contentLength >= 0) {
            head.append("Content-Length: ").append(response.contentLength).append("\r\n");
        }

        head.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n");
        head.append("\r\n");

        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (!noBodyStatus && !response.headOnly) {
            if (response.bodyBytes != null) {
                if (response.bodyBytes.length > 0) {
                    out.write(response.bodyBytes);
                }
            } else if (response.streamWriter != null) {
                if (useChunked) {
                    ChunkedOutputStream cos = new ChunkedOutputStream(out);
                    response.streamWriter.writeTo(cos);
                    cos.finish();
                } else {
                    response.streamWriter.writeTo(out);
                }
            }
        }
        out.flush();
    }

    private static boolean wantsKeepAlive(String version, Map<String, List<String>> headers) {
        List<String> conn = headers.get("connection");
        if (conn != null) {
            for (String v : conn) {
                String lower = v.toLowerCase(Locale.ROOT);
                if (lower.contains("close")) return false;
                if (lower.contains("keep-alive")) return true;
            }
        }
        return "HTTP/1.1".equalsIgnoreCase(version);
    }

    private static boolean isChunked(Map<String, List<String>> headers) {
        List<String> te = headers.get("transfer-encoding");
        if (te == null) return false;
        for (String v : te) {
            if (v.toLowerCase(Locale.ROOT).contains("chunked")) return true;
        }
        return false;
    }

    private static String readLine(InputStream in, int maxBytes) throws IOException, LineTooLongException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        while (true) {
            int b = in.read();
            if (b < 0) {
                return buf.size() == 0 ? null : new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
            }
            if (b == '\n') {
                byte[] bytes = buf.toByteArray();
                int len = bytes.length;
                if (len > 0 && bytes[len - 1] == '\r') len--;
                return new String(bytes, 0, len, StandardCharsets.ISO_8859_1);
            }
            if (buf.size() >= maxBytes) {
                throw new LineTooLongException();
            }
            buf.write(b);
        }
    }

    private static final class LineTooLongException extends Exception {}

    private static final class BoundedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;

        BoundedInputStream(InputStream in, long remaining) {
            this.in = in;
            this.remaining = remaining;
        }

        long remaining() {
            return remaining;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            int b = in.read();
            if (b >= 0) remaining--;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int toRead = (int) Math.min(len, remaining);
            int n = in.read(b, off, toRead);
            if (n > 0) remaining -= n;
            return n;
        }
    }

    private static final class ChunkedOutputStream extends OutputStream {
        private final OutputStream out;
        private boolean finished;

        ChunkedOutputStream(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (len <= 0) return;
            String header = Integer.toHexString(len) + "\r\n";
            out.write(header.getBytes(StandardCharsets.ISO_8859_1));
            out.write(b, off, len);
            out.write('\r');
            out.write('\n');
        }

        void finish() throws IOException {
            if (!finished) {
                finished = true;
                out.write("0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
            }
        }
    }
}
