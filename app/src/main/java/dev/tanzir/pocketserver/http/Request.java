package dev.tanzir.pocketserver.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class Request {
    public final String method;
    public final String rawTarget;
    public final String rawPath;
    public final String queryString;
    public final String httpVersion;
    public final Map<String, List<String>> headers;
    public final Map<String, String> cookies;
    public final InetAddress remoteAddress;
    public final String clientIp;
    public final boolean fromCloudflare;
    public final boolean isHttps;
    public final InputStream body;
    public final long contentLength;
    public final boolean chunked;

    public Request(
            String method,
            String rawTarget,
            String httpVersion,
            Map<String, List<String>> headers,
            InetAddress remoteAddress,
            InputStream body,
            long contentLength,
            boolean chunked
    ) {
        this.method = method;
        this.rawTarget = rawTarget;
        int q = rawTarget.indexOf('?');
        this.rawPath = q >= 0 ? rawTarget.substring(0, q) : rawTarget;
        this.queryString = q >= 0 ? rawTarget.substring(q + 1) : "";
        this.httpVersion = httpVersion;
        this.headers = headers;
        this.cookies = parseCookies(header("Cookie"));
        this.remoteAddress = remoteAddress;
        boolean loopback = remoteAddress != null && remoteAddress.isLoopbackAddress();
        String cfIp = header("CF-Connecting-IP");
        String cfRay = header("Cf-Ray");
        this.fromCloudflare = loopback && ((cfIp != null && !cfIp.isBlank()) || (cfRay != null && !cfRay.isBlank()));
        if (loopback && cfIp != null && !cfIp.isBlank()) {
            this.clientIp = cfIp.trim();
        } else {
            this.clientIp = remoteAddress != null ? remoteAddress.getHostAddress() : "0.0.0.0";
        }
        String cfVisitor = header("CF-Visitor");
        String xfp = header("X-Forwarded-Proto");
        this.isHttps = (cfVisitor != null && cfVisitor.toLowerCase(Locale.ROOT).contains("https"))
                || (xfp != null && "https".equalsIgnoreCase(xfp.trim()));
        this.body = body;
        this.contentLength = contentLength;
        this.chunked = chunked;
    }

    public String header(String name) {
        List<String> values = headers.get(name.toLowerCase(Locale.ROOT));
        return (values == null || values.isEmpty()) ? null : values.get(0);
    }

    public List<String> headers(String name) {
        List<String> values = headers.get(name.toLowerCase(Locale.ROOT));
        return values == null ? Collections.emptyList() : values;
    }

    public String cookie(String name) {
        return cookies.get(name);
    }

    public String hostWithoutPort() {
        String host = header("Host");
        if (host == null) return "";
        host = host.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            return end > 0 ? host.substring(0, end + 1) : host;
        }
        int colon = host.indexOf(':');
        return colon >= 0 ? host.substring(0, colon) : host;
    }

    public Map<String, String> queryParams() {
        return parseQuery(queryString);
    }

    public Map<String, List<String>> queryParamsMulti() {
        return parseQueryMulti(queryString, false);
    }

    public byte[] readBodyBytes(int maxBytes) throws IOException {
        if (body == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = body.read(buf)) >= 0) {
            total += n;
            if (total > maxBytes) {
                throw new BodyTooLargeException("Request body exceeds " + maxBytes + " bytes");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    public static final class BodyTooLargeException extends IOException {
        public BodyTooLargeException(String message) {
            super(message);
        }
    }

    public static Map<String, String> parseQuery(String query) {
        Map<String, List<String>> multi = parseQueryMulti(query, false);
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : multi.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                result.put(entry.getKey(), entry.getValue().get(0));
            }
        }
        return result;
    }

    public static Map<String, String> parseFormUrlEncoded(String form) {
        Map<String, List<String>> multi = parseQueryMulti(form, true);
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : multi.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                result.put(entry.getKey(), entry.getValue().get(0));
            }
        }
        return result;
    }

    public static Map<String, List<String>> parseFormUrlEncodedMulti(String form) {
        return parseQueryMulti(form, true);
    }

    private static Map<String, List<String>> parseQueryMulti(String query, boolean plusAsSpace) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (query == null || query.isEmpty()) return result;
        int start = 0;
        int len = query.length();
        while (start <= len) {
            int amp = query.indexOf('&', start);
            int end = amp < 0 ? len : amp;
            if (end > start) {
                String pair = query.substring(start, end);
                int eq = pair.indexOf('=');
                String k = eq >= 0 ? pair.substring(0, eq) : pair;
                String v = eq >= 0 ? pair.substring(eq + 1) : "";
                String key = decodeUrlComponent(k, plusAsSpace);
                String val = decodeUrlComponent(v, plusAsSpace);
                result.computeIfAbsent(key, ignored -> new ArrayList<>()).add(val);
            }
            if (amp < 0) break;
            start = amp + 1;
        }
        return result;
    }

    public static String decodeUrlComponent(String raw, boolean plusAsSpace) {
        int len = raw.length();
        ByteArrayOutputStream baos = new ByteArrayOutputStream(len);
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c == '+' && plusAsSpace) {
                baos.write(' ');
            } else if (c == '%' && i + 2 < len) {
                int hi = Character.digit(raw.charAt(i + 1), 16);
                int lo = Character.digit(raw.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    baos.write((hi << 4) | lo);
                    i += 2;
                } else {
                    baos.write(c);
                }
            } else if (c < 0x80) {
                baos.write(c);
            } else {
                byte[] utf8 = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                baos.write(utf8, 0, utf8.length);
            }
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseCookies(String header) {
        if (header == null || header.isEmpty()) return Collections.emptyMap();
        Map<String, String> map = new LinkedHashMap<>();
        for (String part : header.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                String k = part.substring(0, eq).trim();
                String v = part.substring(eq + 1).trim();
                if (!k.isEmpty()) map.put(k, v);
            }
        }
        return map;
    }

    public static String maskIp(String ip) {
        if (ip == null || ip.isEmpty()) return "unknown";
        int lastDot = ip.lastIndexOf('.');
        if (lastDot > 0) {
            return ip.substring(0, lastDot + 1) + "x";
        }
        int lastColon = ip.lastIndexOf(':');
        if (lastColon > 0) {
            return ip.substring(0, lastColon + 1) + "x";
        }
        return ip;
    }

    public static String deviceFromUserAgent(String ua) {
        if (ua == null || ua.isEmpty()) return "Computer";
        String lower = ua.toLowerCase(Locale.ROOT);
        if (lower.contains("ipad") || lower.contains("tablet")) return "Tablet";
        if (lower.contains("iphone") || lower.contains("android") || lower.contains("mobile")) return "Phone";
        if (lower.contains("macintosh") || lower.contains("windows") || lower.contains("linux")) return "Laptop";
        return "Computer";
    }
}
