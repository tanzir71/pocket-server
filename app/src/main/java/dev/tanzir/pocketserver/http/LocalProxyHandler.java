package dev.tanzir.pocketserver.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Forwards authenticated requests for a share to a local app listening on 127.0.0.1:<port>
 * (e.g. a Termux Node, Python, or PHP server), behind Pocket Server's tunnel, passes, and auth.
 */
public final class LocalProxyHandler {
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 60_000;
    private static final int MAX_FORWARD_BODY_BYTES = 32 * 1024 * 1024;
    private static final Set<String> HOP_BY_HOP = Set.of(
            "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
            "te", "trailers", "transfer-encoding", "upgrade", "host", "content-length"
    );

    private LocalProxyHandler() {}

    public static Response forward(int targetPort, Request request, ShareDescriptor share, Pages pages) {
        if (targetPort < 1024 || targetPort > 65535) {
            return pages.renderError(share, 503, "503", "Forwarding port is out of range.");
        }
        HttpURLConnection conn = null;
        try {
            String targetUrl = "http://127.0.0.1:" + targetPort + request.rawTarget;
            conn = (HttpURLConnection) URI.create(targetUrl).toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod(request.method.toUpperCase(Locale.ROOT));

            for (Map.Entry<String, List<String>> e : request.headers.entrySet()) {
                String k = e.getKey().toLowerCase(Locale.ROOT);
                if (HOP_BY_HOP.contains(k)) continue;
                for (String v : e.getValue()) {
                    conn.addRequestProperty(e.getKey(), v);
                }
            }
            conn.setRequestProperty("X-Forwarded-For", request.clientIp);
            conn.setRequestProperty("X-Forwarded-Proto", request.isHttps ? "https" : "http");
            String host = request.header("Host");
            if (host != null && !host.isBlank()) {
                conn.setRequestProperty("X-Forwarded-Host", host);
            }

            if (hasRequestBody(request)) {
                conn.setDoOutput(true);
                byte[] body = request.readBodyBytes(MAX_FORWARD_BODY_BYTES);
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body);
                }
            }

            int status = conn.getResponseCode();
            InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            byte[] respBytes = new byte[0];
            if (in != null && !"HEAD".equalsIgnoreCase(request.method)) {
                try (InputStream is = in) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = is.read(buf)) >= 0) baos.write(buf, 0, n);
                    respBytes = baos.toByteArray();
                }
            }

            String ct = conn.getContentType();
            Response resp = Response.bytes(status, ct, respBytes);
            for (Map.Entry<String, List<String>> e : conn.getHeaderFields().entrySet()) {
                String name = e.getKey();
                if (name == null) continue;
                String lower = name.toLowerCase(Locale.ROOT);
                if (HOP_BY_HOP.contains(lower) || "content-type".equals(lower)) continue;
                for (String v : e.getValue()) {
                    resp.addHeader(name, v);
                }
            }
            if ("HEAD".equalsIgnoreCase(request.method)) {
                String cl = conn.getHeaderField("Content-Length");
                if (cl != null) resp.header("Content-Length", cl);
            }
            return resp;
        } catch (Request.BodyTooLargeException e) {
            return pages.renderError(share, 413, "413", "Request body is too large.");
        } catch (IOException e) {
            return pages.renderError(share, 503, "503",
                    "The local app on port " + targetPort + " isn't answering.");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean hasRequestBody(Request request) {
        String m = request.method.toUpperCase(Locale.ROOT);
        if ("GET".equals(m) || "HEAD".equals(m) || "OPTIONS".equals(m)) return false;
        return request.chunked || request.contentLength > 0;
    }
}
