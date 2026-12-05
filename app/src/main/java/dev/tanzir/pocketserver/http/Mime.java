package dev.tanzir.pocketserver.http;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class Mime {
    private static final Map<String, String> TABLE = new HashMap<>();
    private static final Set<String> ACTIVE_WEB_EXTS = Set.of("html", "htm", "svg", "xhtml", "xml");

    static {
        // Images
        TABLE.put("jpg", "image/jpeg");
        TABLE.put("jpeg", "image/jpeg");
        TABLE.put("png", "image/png");
        TABLE.put("webp", "image/webp");
        TABLE.put("gif", "image/gif");
        TABLE.put("heic", "image/heic");
        TABLE.put("heif", "image/heif");
        TABLE.put("avif", "image/avif");

        // Video
        TABLE.put("mp4", "video/mp4");
        TABLE.put("m4v", "video/mp4");
        TABLE.put("webm", "video/webm");
        TABLE.put("mkv", "video/x-matroska");
        TABLE.put("mov", "video/quicktime");

        // Audio
        TABLE.put("mp3", "audio/mpeg");
        TABLE.put("m4a", "audio/mp4");
        TABLE.put("aac", "audio/aac");
        TABLE.put("flac", "audio/flac");
        TABLE.put("ogg", "audio/ogg");
        TABLE.put("opus", "audio/opus");
        TABLE.put("wav", "audio/wav");

        // Documents
        TABLE.put("pdf", "application/pdf");
        TABLE.put("txt", "text/plain; charset=utf-8");
        TABLE.put("md", "text/plain; charset=utf-8");
        TABLE.put("json", "application/json; charset=utf-8");
        TABLE.put("csv", "text/csv; charset=utf-8");

        // Archives
        TABLE.put("zip", "application/zip");
        TABLE.put("apk", "application/vnd.android.package-archive");

        // Web (Website kind)
        TABLE.put("html", "text/html; charset=utf-8");
        TABLE.put("htm", "text/html; charset=utf-8");
        TABLE.put("xhtml", "application/xhtml+xml; charset=utf-8");
        TABLE.put("xml", "application/xml; charset=utf-8");
        TABLE.put("css", "text/css; charset=utf-8");
        TABLE.put("js", "text/javascript; charset=utf-8");
        TABLE.put("mjs", "text/javascript; charset=utf-8");
        TABLE.put("woff2", "font/woff2");
        TABLE.put("woff", "font/woff");
        TABLE.put("ttf", "font/ttf");
        TABLE.put("svg", "image/svg+xml");
        TABLE.put("ico", "image/x-icon");
        TABLE.put("webmanifest", "application/manifest+json; charset=utf-8");
    }

    private Mime() {}

    public static String extensionOf(String filename) {
        if (filename == null) return "";
        int slash = Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\'));
        int dot = filename.lastIndexOf('.');
        if (dot <= slash + 0 || dot == filename.length() - 1) return "";
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static String forFilename(String filename) {
        return forFilename(filename, null);
    }

    public static String forFilename(String filename, String providedMime) {
        String ext = extensionOf(filename);
        if (!ext.isEmpty()) {
            String known = TABLE.get(ext);
            if (known != null) return known;
            String androidMime = lookupAndroidMime(ext);
            if (androidMime != null && !androidMime.isEmpty()) return androidMime;
        }
        if (providedMime != null && !providedMime.isEmpty()
                && !"application/octet-stream".equals(providedMime)) {
            return providedMime;
        }
        return "application/octet-stream";
    }

    public static boolean isActiveWebContent(String filename) {
        return ACTIVE_WEB_EXTS.contains(extensionOf(filename));
    }

    public static boolean isImage(String mime) {
        return mime != null && mime.startsWith("image/") && !mime.contains("svg");
    }

    public static boolean isVideo(String mime) {
        return mime != null && mime.startsWith("video/");
    }

    public static boolean isAudio(String mime) {
        return mime != null && mime.startsWith("audio/");
    }

    public static boolean isMedia(String mime) {
        return isImage(mime) || isVideo(mime);
    }

    public static String friendlyKind(String filename, String mime, boolean isDir) {
        if (isDir) return "Folder";
        if (isImage(mime)) return "Photo";
        if (isVideo(mime)) return "Video";
        if (isAudio(mime)) return "Audio";
        String ext = extensionOf(filename);
        return switch (ext) {
            case "pdf" -> "PDF";
            case "zip" -> "Archive";
            case "apk" -> "Android app";
            case "txt", "md" -> "Text";
            case "csv" -> "Spreadsheet";
            case "json" -> "JSON";
            case "html", "htm" -> "Web page";
            default -> "File";
        };
    }

    private static String lookupAndroidMime(String ext) {
        try {
            return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
