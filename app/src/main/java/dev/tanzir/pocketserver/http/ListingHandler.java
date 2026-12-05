package dev.tanzir.pocketserver.http;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders HTML folder listings (M1 minimal view; expanded to full W1/W1b/W1c in M2).
 */
public final class ListingHandler {
    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US).withZone(ZoneId.systemDefault());

    private ListingHandler() {}

    public static Response renderFolder(
            ShareDescriptor share,
            ShareStorage storage,
            String normalizedDirPath,
            Request request,
            AuthGate.Session session,
            Pages pages
    ) throws IOException {
        Map<String, String> query = request.queryParams();
        String sort = query.getOrDefault("sort", "new");
        List<ShareStorage.Entry> raw = storage.list(normalizedDirPath);
        List<ShareStorage.Entry> entries = new ArrayList<>();
        long totalBytes = 0;
        for (ShareStorage.Entry e : raw) {
            // Hide upload part files (.<name>.pspart)
            if (isPartFile(e.name())) continue;
            entries.add(e);
            if (!e.isDir()) totalBytes += Math.max(0, e.size());
        }
        sortEntries(entries, sort);

        StringBuilder rows = new StringBuilder();
        for (ShareStorage.Entry e : entries) {
            String href = ShareStorage.percentEncodePath(e.path()) + (e.isDir() ? "/" : "");
            String kind = Mime.friendlyKind(e.name(), e.mime(), e.isDir());
            String sizeText = e.isDir()
                    ? (e.childCount() >= 0 ? e.childCount() + " items" : "")
                    : Pages.humanSize(e.size());
            String modText = e.lastModified() > 0
                    ? DATE_FMT.format(Instant.ofEpochMilli(e.lastModified())) : "";
            rows.append("<tr>")
                    .append("<td class=\"ps-name\"><a href=\"").append(Pages.htmlEscape(href)).append("\">")
                    .append(Pages.htmlEscape(e.name())).append("</a></td>")
                    .append("<td class=\"ps-kind\">").append(Pages.htmlEscape(kind)).append("</td>")
                    .append("<td class=\"ps-size\">").append(Pages.htmlEscape(sizeText)).append("</td>")
                    .append("<td class=\"ps-mod\">").append(Pages.htmlEscape(modText)).append("</td>")
                    .append("</tr>\n");
        }

        if (entries.isEmpty()) {
            rows.append("<tr><td colspan=\"4\" class=\"ps-empty\">This folder is empty.</td></tr>\n");
        }

        String breadcrumb = buildBreadcrumb(share.name, normalizedDirPath);
        String summary = entries.size() + (entries.size() == 1 ? " item, " : " items, ")
                + Pages.humanSize(totalBytes);
        String staticBase = "/_ps/static/v" + share.versionName;
        String csrf = session != null ? session.csrf : "";

        String html = pages.render("folder.html", Map.of(
                "staticBase", staticBase,
                "shareName", share.name,
                "ownerLabel", share.ownerLabel(),
                "summary", summary,
                "csrf", csrf,
                "currentPath", normalizedDirPath
        ), Map.of(
                "breadcrumb", breadcrumb,
                "rows", rows.toString()
        ));

        return Response.ownHtml(200, html).header("Cache-Control", "no-store");
    }

    public static boolean isPartFile(String name) {
        return name != null && name.startsWith(".") && name.endsWith(".pspart");
    }

    public static void sortEntries(List<ShareStorage.Entry> entries, String sort) {
        Comparator<ShareStorage.Entry> cmp = switch (sort == null ? "new" : sort) {
            case "old" -> Comparator.comparingLong(ShareStorage.Entry::lastModified);
            case "name" -> Comparator.comparing(e -> e.name().toLowerCase(Locale.ROOT));
            case "size" -> Comparator.comparingLong(ShareStorage.Entry::size).reversed();
            default -> Comparator.comparingLong(ShareStorage.Entry::lastModified).reversed();
        };
        entries.sort(Comparator.comparing((ShareStorage.Entry e) -> !e.isDir()).thenComparing(cmp));
    }

    private static String buildBreadcrumb(String shareName, String normalizedDirPath) {
        StringBuilder sb = new StringBuilder();
        if ("/".equals(normalizedDirPath)) {
            sb.append("<span class=\"ps-crumb-current\">").append(Pages.htmlEscape(shareName)).append("</span>");
            return sb.toString();
        }
        sb.append("<a href=\"/\">").append(Pages.htmlEscape(shareName)).append("</a>");
        String[] parts = normalizedDirPath.split("/");
        StringBuilder accum = new StringBuilder();
        List<String> segs = new ArrayList<>();
        for (String p : parts) {
            if (!p.isEmpty()) segs.add(p);
        }
        for (int i = 0; i < segs.size(); i++) {
            String seg = segs.get(i);
            accum.append('/').append(ShareStorage.percentEncodeSegment(seg));
            sb.append("<span class=\"ps-crumb-sep\">/</span>");
            if (i == segs.size() - 1) {
                sb.append("<span class=\"ps-crumb-current\">").append(Pages.htmlEscape(seg)).append("</span>");
            } else {
                sb.append("<a href=\"").append(accum).append("/\">").append(Pages.htmlEscape(seg)).append("</a>");
            }
        }
        return sb.toString();
    }
}
