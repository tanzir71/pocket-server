package dev.tanzir.pocketserver.http;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Handles HTML folder listings (W1 list + W1b gallery toggle + W1c viewer),
 * JSON listing API, in-memory search index, mkdir, rename, delete, and W3 drop box rendering.
 */
public final class ListingHandler {
    public static final int PAGE_SIZE = 100;
    public static final int SEARCH_MAX_RESULTS = 200;
    public static final int SEARCH_MAX_DEPTH = 8;
    public static final int SEARCH_MAX_ENTRIES = 20_000;
    public static final long SEARCH_BUDGET_MS = 5_000L;
    public static final long SEARCH_CACHE_TTL_MS = 10L * 60L * 1000L;

    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US).withZone(ZoneId.systemDefault());

    private final ShareDescriptor share;
    private final ShareStorage storage;
    private List<ShareStorage.Entry> cachedIndex;
    private long cachedIndexAt;

    public ListingHandler(ShareDescriptor share, ShareStorage storage) {
        this.share = share;
        this.storage = storage;
    }

    public synchronized void invalidateSearchIndex() {
        cachedIndex = null;
        cachedIndexAt = 0;
    }

    public Response renderFolder(
            String normalizedDirPath,
            Request request,
            AuthGate.Session session,
            Pages pages
    ) throws IOException {
        Map<String, String> query = request.queryParams();
        String sort = query.getOrDefault("sort", "new");
        String viewParam = query.getOrDefault("view", "");
        int page = parsePage(query.get("page"));

        List<ShareStorage.Entry> entries = loadVisibleSorted(normalizedDirPath, sort);
        long totalBytes = 0;
        int mediaCount = 0;
        int fileCount = 0;
        for (ShareStorage.Entry e : entries) {
            if (!e.isDir()) {
                fileCount++;
                totalBytes += Math.max(0, e.size());
                if (Mime.isMedia(e.mime())) mediaCount++;
            }
        }
        boolean autoGallery = fileCount > 0 && (mediaCount * 100 / fileCount) >= 80;
        String defaultView = "list".equals(viewParam) ? "list"
                : ("grid".equals(viewParam) ? "grid" : (autoGallery ? "grid" : "list"));

        int from = Math.min(page * PAGE_SIZE, entries.size());
        int to = Math.min(from + PAGE_SIZE, entries.size());
        List<ShareStorage.Entry> slice = entries.subList(from, to);

        String staticBase = "/_ps/static/v" + share.versionName;
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < slice.size(); i++) {
            ShareStorage.Entry e = slice.get(i);
            String href = ShareStorage.percentEncodePath(e.path()) + (e.isDir() ? "/" : "");
            String kind = Mime.friendlyKind(e.name(), e.mime(), e.isDir());
            String sizeText = e.isDir()
                    ? (e.childCount() >= 0 ? e.childCount() + " items" : "")
                    : Pages.humanSize(e.size());
            String modText = e.lastModified() > 0
                    ? DATE_FMT.format(Instant.ofEpochMilli(e.lastModified())) : "";
            String thumbHtml = buildRowThumb(staticBase, e);
            rows.append("<tr data-path=\"").append(Pages.htmlEscape(e.path()))
                    .append("\" data-name=\"").append(Pages.htmlEscape(e.name()))
                    .append("\" data-type=\"").append(e.isDir() ? "dir" : "file")
                    .append("\" data-size=\"").append(e.size())
                    .append("\" data-mime=\"").append(Pages.htmlEscape(e.mime()))
                    .append("\" data-mtime=\"").append(e.lastModified())
                    .append("\" data-href=\"").append(Pages.htmlEscape(href)).append("\">")
                    .append("<td class=\"ps-check\"><input type=\"checkbox\" class=\"ps-cb\" aria-label=\"Select ")
                    .append(Pages.htmlEscape(e.name())).append("\"></td>")
                    .append("<td class=\"ps-name\"><a class=\"ps-row-link\" href=\"").append(Pages.htmlEscape(href)).append("\">")
                    .append(thumbHtml)
                    .append("<span class=\"ps-name-text\"><span class=\"ps-name-main\">")
                    .append(Pages.htmlEscape(e.name())).append("</span><span class=\"ps-name-sub\">")
                    .append(Pages.htmlEscape(sizeText)).append("</span></span></a></td>")
                    .append("<td class=\"ps-kind\">").append(Pages.htmlEscape(kind)).append("</td>")
                    .append("<td class=\"ps-size\">").append(Pages.htmlEscape(sizeText)).append("</td>")
                    .append("<td class=\"ps-mod\">").append(Pages.htmlEscape(modText)).append("</td>")
                    .append("</tr>\n");
        }
        if (entries.isEmpty()) {
            rows.append("<tr><td colspan=\"5\" class=\"ps-empty\">This folder is empty.</td></tr>\n");
        }

        StringBuilder pager = new StringBuilder();
        if (to < entries.size()) {
            String nextHref = ShareStorage.percentEncodePath(normalizedDirPath)
                    + ("/".equals(normalizedDirPath) ? "" : "/")
                    + "?sort=" + ShareStorage.percentEncodeSegment(sort)
                    + "&page=" + (page + 1);
            pager.append("<a class=\"ps-btn ps-btn-quiet\" href=\"").append(Pages.htmlEscape(nextHref))
                    .append("\">Next ").append(Math.min(PAGE_SIZE, entries.size() - to)).append("</a>");
        }

        String breadcrumb = buildBreadcrumb(share.name, normalizedDirPath);
        String summary = entries.size() + (entries.size() == 1 ? " item, " : " items, ") + Pages.humanSize(totalBytes);
        String showing = "Showing " + to + " of " + entries.size() + " items, " + Pages.humanSize(totalBytes);
        String csrf = session != null ? session.csrf : "";
        boolean canUpload = share.allowUploads || (session != null && session.uploadOnly);
        boolean canModify = share.allowModify && (session == null || !session.uploadOnly);

        String zipHref = "/_ps/zip?path=" + ShareStorage.percentEncodeSegment(normalizedDirPath);
        String headerActions;
        if (canUpload) {
            headerActions = "<button type=\"button\" class=\"ps-btn ps-btn-primary\" id=\"ps-upload-btn\">"
                    + "<svg class=\"ps-ico\" width=\"16\" height=\"16\" aria-hidden=\"true\"><use href=\"" + staticBase + "/icons.svg#upload\"></use></svg>"
                    + "<span>Upload</span></button>"
                    + "<a class=\"ps-btn ps-btn-secondary\" href=\"" + Pages.htmlEscape(zipHref) + "\">"
                    + "<svg class=\"ps-ico\" width=\"16\" height=\"16\" aria-hidden=\"true\"><use href=\"" + staticBase + "/icons.svg#archive\"></use></svg>"
                    + "<span>Download all</span></a>";
        } else {
            headerActions = "<a class=\"ps-btn ps-btn-secondary\" href=\"" + Pages.htmlEscape(zipHref) + "\">"
                    + "<svg class=\"ps-ico\" width=\"16\" height=\"16\" aria-hidden=\"true\"><use href=\"" + staticBase + "/icons.svg#archive\"></use></svg>"
                    + "<span>Download all</span></a>";
        }

        String html = pages.render("folder.html", Map.ofEntries(
                Map.entry("staticBase", staticBase),
                Map.entry("shareId", share.id),
                Map.entry("shareName", share.name),
                Map.entry("ownerLabel", share.ownerLabel()),
                Map.entry("ownerShort", share.ownerShort()),
                Map.entry("summary", summary),
                Map.entry("showing", showing),
                Map.entry("csrf", csrf),
                Map.entry("currentPath", normalizedDirPath),
                Map.entry("folderTitle", "/".equals(normalizedDirPath) ? share.name
                        : normalizedDirPath.substring(normalizedDirPath.lastIndexOf('/') + 1)),
                Map.entry("defaultView", defaultView),
                Map.entry("sort", sort),
                Map.entry("sortLabel", sortLabel(sort)),
                Map.entry("canUpload", String.valueOf(canUpload)),
                Map.entry("canModify", String.valueOf(canModify)),
                Map.entry("totalCount", String.valueOf(entries.size()))
        ), Map.of(
                "breadcrumb", breadcrumb,
                "headerActions", headerActions,
                "rows", rows.toString(),
                "pager", pager.toString()
        ));

        return Response.ownHtml(200, html).header("Cache-Control", "no-store");
    }

    public Response handleJsonList(Request request, AuthGate.Session session, Pages pages) throws IOException {
        if (share.kind != ShareKind.FOLDER || (session != null && session.uploadOnly)) {
            return pages.renderStandardError(share, 404);
        }
        Map<String, String> q = request.queryParams();
        String rawPath = q.getOrDefault("path", "/");
        String sort = q.getOrDefault("sort", "new");
        int offset = parseNonNegInt(q.get("offset"), 0);
        int limit = parseNonNegInt(q.get("limit"), PAGE_SIZE);
        if (limit <= 0 || limit > 500) limit = PAGE_SIZE;

        List<String> segs = ShareStorage.parseAndValidatePath(rawPath.startsWith("/") ? rawPath : "/" + rawPath);
        String normPath = ShareStorage.joinPath(segs);
        ShareStorage.Entry dir = storage.stat(normPath);
        if (dir == null || !dir.isDir()) {
            return pages.renderStandardError(share, 404);
        }

        List<ShareStorage.Entry> all = loadVisibleSorted(normPath, sort);
        int from = Math.min(offset, all.size());
        int to = Math.min(from + limit, all.size());
        List<Map<String, Object>> items = new ArrayList<>(to - from);
        for (int i = from; i < to; i++) {
            items.add(entryToJson(all.get(i)));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("share", share.name);
        out.put("path", "/".equals(normPath) ? "/" : normPath + "/");
        out.put("canUpload", share.allowUploads);
        out.put("canModify", share.allowModify);
        out.put("total", all.size());
        out.put("items", items);
        return Response.json(200, MiniJson.stringify(out)).header("Cache-Control", "no-store");
    }

    public Response handleSearch(Request request, AuthGate.Session session, Pages pages) throws IOException {
        if (share.kind != ShareKind.FOLDER || (session != null && session.uploadOnly)) {
            return pages.renderStandardError(share, 404);
        }
        Map<String, String> q = request.queryParams();
        String query = q.getOrDefault("q", "").trim();
        String rawBase = q.getOrDefault("path", "/");
        List<String> baseSegs = ShareStorage.parseAndValidatePath(rawBase.startsWith("/") ? rawBase : "/" + rawBase);
        String basePath = ShareStorage.joinPath(baseSegs);

        List<ShareStorage.Entry> index = getOrBuildIndex();
        String needle = query.toLowerCase(Locale.ROOT);
        List<ShareStorage.Entry> prefixMatches = new ArrayList<>();
        List<ShareStorage.Entry> substrMatches = new ArrayList<>();

        if (!needle.isEmpty()) {
            for (ShareStorage.Entry e : index) {
                if (!"/".equals(basePath) && !e.path().startsWith(basePath + "/")) continue;
                String lower = e.name().toLowerCase(Locale.ROOT);
                int idx = lower.indexOf(needle);
                if (idx < 0) continue;
                boolean wordStart = idx == 0 || !Character.isLetterOrDigit(lower.charAt(idx - 1));
                if (wordStart) prefixMatches.add(e);
                else substrMatches.add(e);
            }
        }

        List<Map<String, Object>> items = new ArrayList<>();
        for (ShareStorage.Entry e : prefixMatches) {
            if (items.size() >= SEARCH_MAX_RESULTS) break;
            items.add(entryToJson(e));
        }
        for (ShareStorage.Entry e : substrMatches) {
            if (items.size() >= SEARCH_MAX_RESULTS) break;
            items.add(entryToJson(e));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("share", share.name);
        out.put("query", query);
        out.put("items", items);
        return Response.json(200, MiniJson.stringify(out)).header("Cache-Control", "no-store");
    }

    public Response handleMkdir(Request request, AuthGate.Session session, Pages pages) throws IOException {
        if (share.kind != ShareKind.FOLDER || !share.allowUploads || (session != null && session.uploadOnly)) {
            return pages.renderStandardError(share, 403);
        }
        Map<String, Object> obj = parseJsonBody(request);
        if (obj == null) return pages.renderError(share, 400, "400", "Invalid request.");
        String rawPath = MiniJson.optString(obj, "path", "/");
        String name = MiniJson.optString(obj, "name", "").trim();
        if (!ShareStorage.validName(name) || isPartFile(name)) {
            return pages.renderError(share, 400, "400", "Invalid folder name.");
        }
        List<String> segs = ShareStorage.parseAndValidatePath(rawPath.startsWith("/") ? rawPath : "/" + rawPath);
        String parent = ShareStorage.joinPath(segs);
        ShareStorage.Entry created = storage.mkdir(parent, name);
        invalidateSearchIndex();
        return Response.json(200, MiniJson.stringify(entryToJson(created))).header("Cache-Control", "no-store");
    }

    public Response handleRename(Request request, AuthGate.Session session, Pages pages) throws IOException {
        if (share.kind != ShareKind.FOLDER || !share.allowModify || (session != null && session.uploadOnly)) {
            return pages.renderStandardError(share, 403);
        }
        Map<String, Object> obj = parseJsonBody(request);
        if (obj == null) return pages.renderError(share, 400, "400", "Invalid request.");
        String rawPath = MiniJson.optString(obj, "path", "");
        String newName = MiniJson.optString(obj, "name", "").trim();
        if (rawPath.isEmpty() || !ShareStorage.validName(newName) || isPartFile(newName)) {
            return pages.renderError(share, 400, "400", "Invalid name.");
        }
        List<String> segs = ShareStorage.parseAndValidatePath(rawPath.startsWith("/") ? rawPath : "/" + rawPath);
        if (segs.isEmpty()) return pages.renderError(share, 400, "400", "Cannot rename root.");
        ShareStorage.Entry renamed = storage.rename(ShareStorage.joinPath(segs), newName);
        invalidateSearchIndex();
        return Response.json(200, MiniJson.stringify(entryToJson(renamed))).header("Cache-Control", "no-store");
    }

    public Response handleDelete(Request request, AuthGate.Session session, Pages pages) throws IOException {
        if (share.kind != ShareKind.FOLDER || !share.allowModify || (session != null && session.uploadOnly)) {
            return pages.renderStandardError(share, 403);
        }
        Map<String, Object> obj = parseJsonBody(request);
        if (obj == null) return pages.renderError(share, 400, "400", "Invalid request.");
        Object rawPaths = obj.get("paths");
        if (!(rawPaths instanceof List<?> list) || list.isEmpty()) {
            return pages.renderError(share, 400, "400", "No paths provided.");
        }
        int deleted = 0;
        for (Object item : list) {
            if (!(item instanceof String s) || s.isEmpty()) continue;
            List<String> segs = ShareStorage.parseAndValidatePath(s.startsWith("/") ? s : "/" + s);
            if (segs.isEmpty()) continue;
            if (storage.delete(ShareStorage.joinPath(segs))) deleted++;
        }
        invalidateSearchIndex();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", deleted);
        return Response.json(200, MiniJson.stringify(out)).header("Cache-Control", "no-store");
    }

    private synchronized List<ShareStorage.Entry> getOrBuildIndex() throws IOException {
        long now = System.currentTimeMillis();
        if (cachedIndex != null && (now - cachedIndexAt) < SEARCH_CACHE_TTL_MS) {
            return cachedIndex;
        }
        List<ShareStorage.Entry> built = new ArrayList<>();
        long deadline = now + SEARCH_BUDGET_MS;
        walkIndex("/", 0, built, deadline);
        cachedIndex = built;
        cachedIndexAt = now;
        return built;
    }

    private void walkIndex(String dirPath, int depth, List<ShareStorage.Entry> acc, long deadline) throws IOException {
        if (depth >= SEARCH_MAX_DEPTH || acc.size() >= SEARCH_MAX_ENTRIES || System.currentTimeMillis() > deadline) {
            return;
        }
        List<ShareStorage.Entry> children = storage.list(dirPath);
        for (ShareStorage.Entry child : children) {
            if (isPartFile(child.name())) continue;
            if (acc.size() >= SEARCH_MAX_ENTRIES || System.currentTimeMillis() > deadline) return;
            acc.add(child);
            if (child.isDir()) {
                walkIndex(child.path(), depth + 1, acc, deadline);
            }
        }
    }

    private List<ShareStorage.Entry> loadVisibleSorted(String normalizedDirPath, String sort) throws IOException {
        List<ShareStorage.Entry> raw = storage.list(normalizedDirPath);
        List<ShareStorage.Entry> entries = new ArrayList<>(raw.size());
        for (ShareStorage.Entry e : raw) {
            if (!isPartFile(e.name())) entries.add(e);
        }
        sortEntries(entries, sort);
        return entries;
    }

    private static Map<String, Object> entryToJson(ShareStorage.Entry e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", e.name());
        m.put("path", e.path());
        m.put("type", e.isDir() ? "dir" : "file");
        if (e.isDir()) {
            if (e.childCount() >= 0) m.put("items", e.childCount());
        } else {
            m.put("size", e.size());
            m.put("mime", e.mime());
            if (e.durationMs() >= 0) m.put("durationMs", e.durationMs());
            if (Mime.isMedia(e.mime())) {
                m.put("thumb", "/_ps/thumb?path=" + ShareStorage.percentEncodeSegment(e.path()) + "&s=256");
            }
        }
        m.put("mtime", e.lastModified());
        return m;
    }

    private static String buildRowThumb(String staticBase, ShareStorage.Entry e) {
        if (!e.isDir() && Mime.isMedia(e.mime())) {
            String thumbUrl = "/_ps/thumb?path=" + ShareStorage.percentEncodeSegment(e.path()) + "&s=128";
            return "<span class=\"ps-thumb\"><img src=\"" + Pages.htmlEscape(thumbUrl)
                    + "\" alt=\"\" loading=\"lazy\" width=\"32\" height=\"32\"></span>";
        }
        String iconId = e.isDir() ? "folder"
                : (Mime.isImage(e.mime()) ? "image"
                : (Mime.isVideo(e.mime()) ? "video" : "file"));
        return "<span class=\"ps-thumb ps-thumb-icon\" aria-hidden=\"true\">"
                + "<svg width=\"16\" height=\"16\"><use href=\"" + staticBase + "/icons.svg#" + iconId + "\"></use></svg>"
                + "</span>";
    }

    private static Map<String, Object> parseJsonBody(Request request) throws IOException {
        try {
            byte[] bytes = request.readBodyBytes(256 * 1024);
            return MiniJson.parseObject(new String(bytes, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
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

    private static String sortLabel(String sort) {
        return switch (sort == null ? "new" : sort) {
            case "old" -> "Oldest first";
            case "name" -> "Name";
            case "size" -> "Size";
            default -> "Newest first";
        };
    }

    private static int parsePage(String s) {
        int p = parseNonNegInt(s, 0);
        return Math.min(p, 10000);
    }

    private static int parseNonNegInt(String s, int fallback) {
        if (s == null || s.isEmpty()) return fallback;
        try {
            int v = Integer.parseInt(s.trim());
            return Math.max(0, v);
        } catch (NumberFormatException e) {
            return fallback;
        }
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
