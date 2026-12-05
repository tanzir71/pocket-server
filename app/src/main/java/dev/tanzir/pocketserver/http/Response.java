package dev.tanzir.pocketserver.http;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Response {
    @FunctionalInterface
    public interface BodyWriter {
        void writeTo(OutputStream out) throws IOException;
    }

    public final int status;
    public final String reason;
    public final Map<String, List<String>> headers = new LinkedHashMap<>();
    public final byte[] bodyBytes;
    public final BodyWriter streamWriter;
    public final long contentLength; // >= 0 for known length, -1 for chunked
    public final boolean headOnly;
    public boolean isOwnHtml;
    public boolean closeConnection;

    private Response(int status, String reason, byte[] bodyBytes, BodyWriter streamWriter,
                     long contentLength, boolean headOnly) {
        this.status = status;
        this.reason = reason;
        this.bodyBytes = bodyBytes;
        this.streamWriter = streamWriter;
        this.contentLength = contentLength;
        this.headOnly = headOnly;
    }

    public static Response empty(int status) {
        return new Response(status, reasonFor(status), new byte[0], null, 0, false);
    }

    public static Response bytes(int status, String contentType, byte[] data) {
        Response r = new Response(status, reasonFor(status), data, null, data.length, false);
        if (contentType != null) r.header("Content-Type", contentType);
        return r;
    }

    public static Response text(int status, String text) {
        return bytes(status, "text/plain; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
    }

    public static Response json(int status, String json) {
        return bytes(status, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
    }

    public static Response ownHtml(int status, String html) {
        Response r = bytes(status, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8));
        r.isOwnHtml = true;
        return r;
    }

    public static Response stream(int status, String contentType, long contentLength,
                                  boolean headOnly, BodyWriter writer) {
        Response r = new Response(status, reasonFor(status), null, writer, contentLength, headOnly);
        if (contentType != null) r.header("Content-Type", contentType);
        return r;
    }

    public static Response redirect(int status, String location) {
        return empty(status).header("Location", location);
    }

    public Response header(String name, String value) {
        // Replace existing header case-insensitively
        headers.keySet().removeIf(k -> k.equalsIgnoreCase(name));
        List<String> list = new ArrayList<>();
        list.add(value);
        headers.put(name, list);
        return this;
    }

    public Response addHeader(String name, String value) {
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                entry.getValue().add(value);
                return this;
            }
        }
        List<String> list = new ArrayList<>();
        list.add(value);
        headers.put(name, list);
        return this;
    }

    public boolean hasHeader(String name) {
        for (String k : headers.keySet()) {
            if (k.equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    public Response closeAfter() {
        this.closeConnection = true;
        return this;
    }

    public static String reasonFor(int status) {
        return switch (status) {
            case 200 -> "OK";
            case 201 -> "Created";
            case 204 -> "No Content";
            case 206 -> "Partial Content";
            case 207 -> "Multi-Status";
            case 301 -> "Moved Permanently";
            case 302 -> "Found";
            case 303 -> "See Other";
            case 304 -> "Not Modified";
            case 307 -> "Temporary Redirect";
            case 308 -> "Permanent Redirect";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 409 -> "Conflict";
            case 410 -> "Gone";
            case 411 -> "Length Required";
            case 413 -> "Content Too Large";
            case 414 -> "URI Too Long";
            case 416 -> "Range Not Satisfiable";
            case 429 -> "Too Many Requests";
            case 431 -> "Request Header Fields Too Large";
            case 500 -> "Internal Server Error";
            case 503 -> "Service Unavailable";
            case 507 -> "Insufficient Storage";
            default -> "Status";
        };
    }
}
