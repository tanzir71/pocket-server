package dev.tanzir.pocketserver.website;

import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.Request;
import dev.tanzir.pocketserver.http.Response;
import dev.tanzir.pocketserver.http.ShareDescriptor;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Handles POST /_ps/forms/<name> for website shares.
 * Enforces form name syntax, same-origin Origin/Referer, 5/min rate limit, 32 KB text-only limit,
 * _gotcha honeypot, same-origin _redirect validation, and SQLite persistence via FormStore.
 */
public final class FormHandler {
    public static final int MAX_BODY_BYTES = 32 * 1024;
    public static final int MAX_PER_MINUTE = 5;
    private static final long WINDOW_MS = 60_000L;
    private static final Pattern FORM_NAME_PATTERN = Pattern.compile("^[a-z0-9-]{1,40}$");

    public interface Listener {
        void onSubmission(FormStore.Submission submission, Request request);
    }

    private final FormStore store;
    private final LongSupplier clockMs;
    private final Map<String, Deque<Long>> rateWindows = new ConcurrentHashMap<>();
    private volatile Listener listener;

    public FormHandler(FormStore store) {
        this(store, System::currentTimeMillis);
    }

    public FormHandler(FormStore store, LongSupplier clockMs) {
        this.store = store;
        this.clockMs = clockMs;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public Response handle(String normalizedPath, Request request, ShareDescriptor share, Pages pages) throws IOException {
        if (!share.formsEnabled) {
            return pages.renderStandardError(share, 404);
        }
        if (!"POST".equalsIgnoreCase(request.method)) {
            return pages.renderError(share, 405, "405", "Method not allowed.");
        }
        String formName = normalizedPath.substring("/_ps/forms/".length());
        if (!FORM_NAME_PATTERN.matcher(formName).matches()) {
            return pages.renderError(share, 400, "400", "That form name isn't valid.");
        }

        // Same-origin Origin or Referer required
        if (!isSameOrigin(request)) {
            return pages.renderError(share, 403, "403", "Forms only accept posts from this site.");
        }

        // Rate limit: 5 posts per minute per client
        long now = clockMs.getAsLong();
        if (isRateLimited(request.clientIp, now)) {
            return pages.renderError(share, 429, "429", "Too many messages right now. Try again in a minute.")
                    .header("Retry-After", "60")
                    .header("Cache-Control", "no-store");
        }

        // Read body up to 32 KB
        byte[] body;
        try {
            if (request.contentLength > MAX_BODY_BYTES) {
                return pages.renderError(share, 413, "413", "Form submission is too large.");
            }
            body = request.readBodyBytes(MAX_BODY_BYTES);
        } catch (Request.BodyTooLargeException e) {
            return pages.renderError(share, 413, "413", "Form submission is too large.");
        }

        String ct = request.header("Content-Type");
        Map<String, String> parsed;
        if (ct != null && ct.toLowerCase(Locale.ROOT).startsWith("multipart/form-data")) {
            String boundary = extractBoundary(ct);
            if (boundary == null || boundary.isEmpty()) {
                return pages.renderError(share, 400, "400", "Invalid multipart form.");
            }
            MultipartResult mp = parseMultipartTextOnly(body, boundary);
            if (mp.hasFilePart) {
                return pages.renderError(share, 413, "413", "File uploads aren't accepted in forms.");
            }
            parsed = mp.fields;
        } else {
            parsed = Request.parseFormUrlEncoded(new String(body, StandardCharsets.UTF_8));
        }

        // Optional _redirect validation (same-origin path only)
        String redirectTarget = parsed.get("_redirect");
        if (redirectTarget != null && !redirectTarget.isEmpty()) {
            if (!isSafeSameOriginRedirect(redirectTarget)) {
                return pages.renderError(share, 400, "400", "Redirect must stay on this site.");
            }
        } else {
            redirectTarget = null;
        }

        // Honeypot _gotcha: if filled in, reply 200 and store nothing
        String gotcha = parsed.get("_gotcha");
        if (gotcha != null && !gotcha.isEmpty()) {
            return thankYouResponse(share, redirectTarget, true);
        }

        // Clean internal fields and persist
        Map<String, String> storedFields = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : parsed.entrySet()) {
            String k = e.getKey();
            if ("_gotcha".equals(k) || "_redirect".equals(k)) continue;
            storedFields.put(k, e.getValue());
        }

        String maskedIp = Request.maskIp(request.clientIp);
        String ua = request.header("User-Agent");
        long id = store.insert(share.id, formName, now, storedFields, maskedIp, ua == null ? "" : ua);
        FormStore.Submission submission = new FormStore.Submission(
                id, share.id, formName, now, storedFields, maskedIp, ua == null ? "" : ua, false);

        Listener l = listener;
        if (l != null) {
            l.onSubmission(submission, request);
        }

        return thankYouResponse(share, redirectTarget, false);
    }

    private boolean isRateLimited(String clientIp, long now) {
        String key = clientIp == null ? "unknown" : clientIp;
        Deque<Long> q = rateWindows.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() >= WINDOW_MS) {
                q.removeFirst();
            }
            if (q.size() >= MAX_PER_MINUTE) {
                return true;
            }
            q.addLast(now);
            return false;
        }
    }

    static boolean isSameOrigin(Request request) {
        String host = request.hostWithoutPort();
        if (host.isEmpty()) return false;
        String origin = request.header("Origin");
        if (origin != null && !origin.isBlank()) {
            return matchesHost(origin, host);
        }
        String referer = request.header("Referer");
        if (referer != null && !referer.isBlank()) {
            return matchesHost(referer, host);
        }
        return false;
    }

    private static boolean matchesHost(String url, String expectedHost) {
        try {
            URI uri = URI.create(url.trim());
            String h = uri.getHost();
            return h != null && h.toLowerCase(Locale.ROOT).equals(expectedHost.toLowerCase(Locale.ROOT));
        } catch (Exception e) {
            return false;
        }
    }

    static boolean isSafeSameOriginRedirect(String target) {
        if (target == null || target.isEmpty()) return false;
        if (!target.startsWith("/")) return false;
        if (target.startsWith("//") || target.startsWith("/\\")) return false;
        if (target.contains("\r") || target.contains("\n") || target.contains("\\")) return false;
        return true;
    }

    private static Response thankYouResponse(ShareDescriptor share, String redirectTarget, boolean honeypot) {
        if (!honeypot && redirectTarget != null) {
            return Response.redirect(303, redirectTarget)
                    .header("Cache-Control", "no-store");
        }
        String safeName = escapeHtml(share.name == null || share.name.isBlank() ? "this site" : share.name);
        String html = "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>Message sent</title>"
                + "<style>"
                + "body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;"
                + "background:#141312;color:#EDEAE4;font-family:system-ui,-apple-system,sans-serif;padding:24px;}"
                + ".card{max-width:420px;width:100%;background:#1C1B19;border:1px solid #2C2A27;border-radius:14px;padding:28px;}"
                + "h1{margin:0 0 10px;font-size:20px;font-weight:500;}"
                + "p{margin:0 0 20px;color:#A6A19A;font-size:15px;line-height:1.5;}"
                + "a{color:#2E7D64;text-decoration:none;font-weight:500;}"
                + "</style></head><body><main class=\"card\">"
                + "<h1>Message sent</h1>"
                + "<p>Thanks. Your message reached " + safeName + ".</p>"
                + "<a href=\"/\">Back to site</a>"
                + "</main></body></html>";
        return Response.ownHtml(200, html)
                .header("Cache-Control", "no-store");
    }

    private static String extractBoundary(String contentType) {
        for (String part : contentType.split(";")) {
            String trimmed = part.trim();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("boundary=")) {
                String b = trimmed.substring(9).trim();
                if (b.startsWith("\"") && b.endsWith("\"") && b.length() >= 2) {
                    b = b.substring(1, b.length() - 1);
                }
                return b;
            }
        }
        return null;
    }

    private record MultipartResult(Map<String, String> fields, boolean hasFilePart) {}

    private static MultipartResult parseMultipartTextOnly(byte[] body, String boundary) {
        Map<String, String> fields = new LinkedHashMap<>();
        String raw = new String(body, StandardCharsets.ISO_8859_1);
        String delim = "--" + boundary;
        String[] parts = raw.split(Pattern.quote(delim));
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i];
            if (part.startsWith("--")) break;
            if (part.startsWith("\r\n")) part = part.substring(2);
            else if (part.startsWith("\n")) part = part.substring(1);
            int sep = part.indexOf("\r\n\r\n");
            int sepLen = 4;
            if (sep < 0) {
                sep = part.indexOf("\n\n");
                sepLen = 2;
            }
            if (sep < 0) continue;
            String headerBlock = part.substring(0, sep);
            String val = part.substring(sep + sepLen);
            if (val.endsWith("\r\n")) val = val.substring(0, val.length() - 2);
            else if (val.endsWith("\n")) val = val.substring(0, val.length() - 1);

            String fieldName = null;
            for (String line : headerBlock.split("\r?\n")) {
                if (line.toLowerCase(Locale.ROOT).startsWith("content-disposition:")) {
                    if (line.toLowerCase(Locale.ROOT).contains("filename=")) {
                        return new MultipartResult(fields, true);
                    }
                    int ni = line.indexOf("name=\"");
                    if (ni >= 0) {
                        int end = line.indexOf('"', ni + 6);
                        if (end > ni + 6) {
                            fieldName = line.substring(ni + 6, end);
                        }
                    }
                }
            }
            if (fieldName != null) {
                String utf8Val = new String(val.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
                fields.put(fieldName, utf8Val);
            }
        }
        return new MultipartResult(fields, false);
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
