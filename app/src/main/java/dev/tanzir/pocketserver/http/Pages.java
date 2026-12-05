package dev.tanzir.pocketserver.http;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Renders Pocket Server's visitor HTML templates from assets/web/*.html.
 * Every {{placeholder}} value is HTML-escaped automatically; {{{raw}}} is reserved
 * for pre-escaped HTML fragments built by server handlers.
 */
public final class Pages {
    private final AssetProvider assets;
    private final Map<String, String> cache = new ConcurrentHashMap<>();

    public Pages(AssetProvider assets) {
        this.assets = assets;
    }

    public String render(String templateName, Map<String, String> values, Map<String, String> rawHtml) {
        String template = loadTemplate(templateName);
        String out = template;
        if (rawHtml != null) {
            for (Map.Entry<String, String> e : rawHtml.entrySet()) {
                out = out.replace("{{{" + e.getKey() + "}}}", e.getValue() == null ? "" : e.getValue());
            }
        }
        if (values != null) {
            for (Map.Entry<String, String> e : values.entrySet()) {
                out = out.replace("{{" + e.getKey() + "}}", htmlEscape(e.getValue()));
            }
        }
        return out;
    }

    public Response renderError(ShareDescriptor share, int status, String title, String message) {
        String staticBase = "/_ps/static/v" + share.versionName;
        String html = render("error.html", Map.of(
                "staticBase", staticBase,
                "shareName", share.name,
                "status", String.valueOf(status),
                "title", title,
                "message", message
        ), null);
        return Response.ownHtml(status, html).header("Cache-Control", "no-store");
    }

    public Response renderStandardError(ShareDescriptor share, int status) {
        String message = switch (status) {
            case 404 -> "That file or folder isn't here anymore.";
            case 403 -> "This share doesn't allow that.";
            case 429 -> "Too many tries from this network. Try again in 15 minutes.";
            case 503 -> "The phone is cooling down. Try again in a few minutes.";
            case 507 -> "The phone is out of space.";
            default -> "The phone couldn't finish that. Try again in a moment.";
        };
        return renderError(share, status, String.valueOf(status), message);
    }

    public Response renderEnded(ShareDescriptor share) {
        String staticBase = "/_ps/static/v" + share.versionName;
        String html = render("ended.html", Map.of(
                "staticBase", staticBase,
                "shareName", share.name,
                "owner", share.ownerShort()
        ), null);
        return Response.ownHtml(410, html).header("Cache-Control", "no-store");
    }

    public Response renderDropbox(ShareDescriptor share, String csrf, String expiryLine) {
        String staticBase = "/_ps/static/v" + share.versionName;
        String footerHtml = (expiryLine != null && !expiryLine.isEmpty())
                ? "<p class=\"ps-dropbox-expiry\">" + htmlEscape(expiryLine) + "</p>"
                : "";
        String html = render("dropbox.html", Map.of(
                "staticBase", staticBase,
                "shareId", share.id,
                "shareName", share.name,
                "owner", share.ownerShort(),
                "ownerLabel", share.ownerLabel(),
                "csrf", csrf == null ? "" : csrf
        ), Map.of(
                "expiryBlock", footerHtml
        ));
        return Response.ownHtml(200, html).header("Cache-Control", "no-store");
    }

    public Response renderSignIn(ShareDescriptor share, String nextPath, String errorMessage, boolean blocked) {
        String staticBase = "/_ps/static/v" + share.versionName;
        String safeNext = sanitizeNext(nextPath);
        String helperOrError;
        if (errorMessage != null && !errorMessage.isEmpty()) {
            helperOrError = "<p class=\"ps-field-error\" role=\"alert\">" + htmlEscape(errorMessage) + "</p>";
        } else {
            helperOrError = "<p class=\"ps-field-helper\">Spaces and capitals don't matter.</p>";
        }
        String html = render("signin.html", Map.of(
                "staticBase", staticBase,
                "shareName", share.name,
                "ownerLabel", share.ownerLabel(),
                "next", safeNext
        ), Map.of(
                "helperBlock", helperOrError,
                "disabledAttr", blocked ? "disabled" : ""
        ));
        return Response.ownHtml(blocked ? 429 : 200, html).header("Cache-Control", "no-store");
    }

    public byte[] loadStaticAsset(String relativePath) throws IOException {
        if (assets == null) return null;
        if (relativePath.contains("..") || relativePath.startsWith("/") || relativePath.contains("\\")) {
            return null;
        }
        return assets.read("web/" + relativePath);
    }

    private String loadTemplate(String name) {
        return cache.computeIfAbsent(name, key -> {
            if (assets != null) {
                try {
                    String loaded = assets.readString("web/" + key);
                    if (loaded != null) return loaded;
                } catch (IOException ignored) {
                }
            }
            return fallbackTemplate(key);
        });
    }

    private static String fallbackTemplate(String name) {
        return switch (name) {
            case "signin.html" -> "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                    + "<title>{{shareName}}</title></head><body><h1>{{shareName}}</h1>"
                    + "<p>Shared from {{ownerLabel}}. Enter the password from your pass.</p>"
                    + "<form method=\"post\" action=\"/_ps/login\"><input type=\"hidden\" name=\"next\" value=\"{{next}}\">"
                    + "<input type=\"password\" name=\"password\" {{{disabledAttr}}}>"
                    + "{{{helperBlock}}}<button type=\"submit\" {{{disabledAttr}}}>Open</button></form></body></html>";
            case "ended.html" -> "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                    + "<title>This link has ended</title></head><body><h1>This link has ended</h1>"
                    + "<p>Ask {{owner}} for a new pass or link.</p></body></html>";
            case "error.html" -> "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                    + "<title>{{status}}</title></head><body><h1>{{title}}</h1><p>{{message}}</p></body></html>";
            default -> "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                    + "<title>{{shareName}}</title></head><body><h1>{{shareName}}</h1>{{{rows}}}</body></html>";
        };
    }

    public static String sanitizeNext(String next) {
        if (next == null || next.isEmpty() || !next.startsWith("/") || next.startsWith("//")
                || next.contains("\r") || next.contains("\n")) {
            return "/";
        }
        return next;
    }

    public static String htmlEscape(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String humanSize(long bytes) {
        if (bytes < 0) return "";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb);
        double gb = mb / 1024.0;
        return String.format(Locale.US, "%.1f GB", gb);
    }
}
