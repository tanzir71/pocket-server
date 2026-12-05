package dev.tanzir.pocketserver.cloudflare;

import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.http.MiniJson;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Cloudflare REST API v4 client (pure MiniJson + pluggable HttpTransport for JVM fixture tests).
 */
public final class CloudflareApi {
    public static final String BASE_URL = "https://api.cloudflare.com/client/v4";
    public static final String DNS_COMMENT_TAG = "pocket-server";
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;

    public static final String TOKEN_TEMPLATE_URL =
            "https://dash.cloudflare.com/profile/api-tokens?permissionGroupKeys="
                    + "%5B%7B%22key%22%3A%22argotunnel%22%2C%22type%22%3A%22edit%22%7D"
                    + "%2C%7B%22key%22%3A%22dns%22%2C%22type%22%3A%22edit%22%7D"
                    + "%2C%7B%22key%22%3A%22zone%22%2C%22type%22%3A%22read%22%7D"
                    + "%2C%7B%22key%22%3A%22cache_rules%22%2C%22type%22%3A%22edit%22%7D"
                    + "%2C%7B%22key%22%3A%22cache_purge%22%2C%22type%22%3A%22edit%22%7D"
                    + "%2C%7B%22key%22%3A%22analytics%22%2C%22type%22%3A%22read%22%7D%5D"
                    + "&accountId=*&zoneId=all&name=Pocket%20Server";

    public record HttpResult(int statusCode, String body) {}

    public interface HttpTransport {
        HttpResult send(String method, String url, String bearerToken, String jsonBody) throws IOException;
    }

    public record ZoneInfo(String id, String name, String accountId, String accountName) {}

    public record DnsRecord(String id, String type, String name, String content, boolean proxied, String comment) {
        public boolean isManagedByPocketServer() {
            if (comment == null) return false;
            String lower = comment.toLowerCase(Locale.ROOT);
            return lower.contains(DNS_COMMENT_TAG) || lower.contains("pocket server");
        }
    }

    public record IngressRule(String hostname, String service, String originHostHeader) {}

    public record AnalyticsSummary(long totalRequests, long cachedRequests) {
        public int cachedPercent() {
            if (totalRequests <= 0) return 0;
            return (int) Math.min(100, Math.round((cachedRequests * 100.0) / totalRequests));
        }
    }

    public static final class ApiException extends IOException {
        public final int httpCode;

        public ApiException(int httpCode, String message) {
            super(message);
            this.httpCode = httpCode;
        }
    }

    private final String apiToken;
    private final HttpTransport transport;

    public CloudflareApi(String apiToken) {
        this(apiToken, CloudflareApi::defaultSend);
    }

    public CloudflareApi(String apiToken, HttpTransport transport) {
        this.apiToken = apiToken == null ? "" : apiToken.trim();
        this.transport = transport;
    }

    @SuppressWarnings("unchecked")
    public boolean verifyToken() throws IOException {
        Map<String, Object> env = request("GET", "/user/tokens/verify", null);
        Object res = env.get("result");
        if (res instanceof Map<?, ?> m) {
            String status = MiniJson.optString((Map<String, Object>) m, "status", "");
            return "active".equalsIgnoreCase(status);
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    public List<ZoneInfo> listActiveZones() throws IOException {
        Map<String, Object> env = request("GET", "/zones?per_page=50&status=active", null);
        Object res = env.get("result");
        List<ZoneInfo> out = new ArrayList<>();
        if (res instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> raw)) continue;
                Map<String, Object> z = (Map<String, Object>) raw;
                String id = MiniJson.optString(z, "id", "");
                String name = ShareConfig.normalizeHostname(MiniJson.optString(z, "name", ""));
                String accId = "";
                String accName = "";
                Object accObj = z.get("account");
                if (accObj instanceof Map<?, ?> accRaw) {
                    Map<String, Object> acc = (Map<String, Object>) accRaw;
                    accId = MiniJson.optString(acc, "id", "");
                    accName = MiniJson.optString(acc, "name", "");
                }
                if (!id.isEmpty() && !name.isEmpty()) {
                    out.add(new ZoneInfo(id, name, accId, accName));
                }
            }
        }
        return out;
    }

    public boolean canEditDns(String zoneId) {
        try {
            request("GET", "/zones/" + seg(zoneId) + "/dns_records?per_page=1", null);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    public int countDnsRecords(String zoneId) throws IOException {
        Map<String, Object> env = request("GET", "/zones/" + seg(zoneId) + "/dns_records?per_page=1", null);
        Object info = env.get("result_info");
        if (info instanceof Map<?, ?> m) {
            return MiniJson.optInt((Map<String, Object>) m, "total_count", 0);
        }
        return 0;
    }

    @SuppressWarnings("unchecked")
    public String createTunnel(String accountId, String tunnelName) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", tunnelName);
        body.put("config_src", "cloudflare");
        Map<String, Object> env = request("POST", "/accounts/" + seg(accountId) + "/cfd_tunnel", body);
        Object res = env.get("result");
        if (res instanceof Map<?, ?> m) {
            String id = MiniJson.optString((Map<String, Object>) m, "id", "");
            if (!id.isEmpty()) return id;
        }
        throw new ApiException(500, "Cloudflare did not return a tunnel ID.");
    }

    @SuppressWarnings("unchecked")
    public String findExistingTunnelId(String accountId, String tunnelName) throws IOException {
        Map<String, Object> env = request("GET",
                "/accounts/" + seg(accountId) + "/cfd_tunnel?name=" + seg(tunnelName) + "&is_deleted=false", null);
        Object res = env.get("result");
        if (res instanceof List<?> list && !list.isEmpty()) {
            Object first = list.get(0);
            if (first instanceof Map<?, ?> m) {
                return MiniJson.optString((Map<String, Object>) m, "id", "");
            }
        }
        return "";
    }

    public void deleteTunnel(String accountId, String tunnelId) throws IOException {
        request("DELETE", "/accounts/" + seg(accountId) + "/cfd_tunnel/" + seg(tunnelId), null);
    }

    public String getTunnelToken(String accountId, String tunnelId) throws IOException {
        Map<String, Object> env = request("GET",
                "/accounts/" + seg(accountId) + "/cfd_tunnel/" + seg(tunnelId) + "/token", null);
        Object res = env.get("result");
        if (res instanceof String s && !s.isBlank()) return s;
        throw new ApiException(500, "Cloudflare returned an empty tunnel token.");
    }

    public void updateIngress(String accountId, String tunnelId, List<IngressRule> rules) throws IOException {
        List<Map<String, Object>> ingress = new ArrayList<>();
        for (IngressRule r : rules) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("hostname", r.hostname());
            entry.put("service", r.service());
            if (r.originHostHeader() != null && !r.originHostHeader().isEmpty()) {
                Map<String, Object> originReq = new LinkedHashMap<>();
                originReq.put("httpHostHeader", r.originHostHeader());
                entry.put("originRequest", originReq);
            }
            ingress.add(entry);
        }
        Map<String, Object> catchAll = new LinkedHashMap<>();
        catchAll.put("service", "http_status:404");
        ingress.add(catchAll);

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("ingress", ingress);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("config", config);

        request("PUT", "/accounts/" + seg(accountId) + "/cfd_tunnel/" + seg(tunnelId) + "/configurations", body);
    }

    @SuppressWarnings("unchecked")
    public List<DnsRecord> listDnsRecords(String zoneId, String hostnameFilter) throws IOException {
        String path = "/zones/" + seg(zoneId) + "/dns_records?per_page=100"
                + (hostnameFilter != null && !hostnameFilter.isBlank() ? "&name=" + seg(hostnameFilter) : "");
        Map<String, Object> env = request("GET", path, null);
        Object res = env.get("result");
        List<DnsRecord> out = new ArrayList<>();
        if (res instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> raw)) continue;
                Map<String, Object> m = (Map<String, Object>) raw;
                out.add(new DnsRecord(
                        MiniJson.optString(m, "id", ""),
                        MiniJson.optString(m, "type", ""),
                        ShareConfig.normalizeHostname(MiniJson.optString(m, "name", "")),
                        MiniJson.optString(m, "content", ""),
                        MiniJson.optBoolean(m, "proxied", false),
                        MiniJson.optString(m, "comment", "")
                ));
            }
        }
        return out;
    }

    public void ensureProxiedCname(String zoneId, String hostname, String tunnelId) throws IOException {
        String target = tunnelId + ".cfargotunnel.com";
        List<DnsRecord> existing = listDnsRecords(zoneId, hostname);
        if (existing.isEmpty()) {
            request("POST", "/zones/" + seg(zoneId) + "/dns_records", dnsPayload(hostname, target));
            return;
        }
        DnsRecord managed = null;
        for (DnsRecord r : existing) {
            if ("CNAME".equalsIgnoreCase(r.type())
                    && (target.equalsIgnoreCase(r.content()) || r.isManagedByPocketServer())) {
                managed = r;
                break;
            }
        }
        if (managed == null) {
            throw new ApiException(409, hostname + " already has a different DNS record. Remove it in Cloudflare or choose another address.");
        }
        request("PUT", "/zones/" + seg(zoneId) + "/dns_records/" + seg(managed.id()), dnsPayload(hostname, target));
    }

    public int deleteManagedDnsRecords(String zoneId, String hostnameFilter) throws IOException {
        List<DnsRecord> records = listDnsRecords(zoneId, hostnameFilter);
        int deleted = 0;
        for (DnsRecord r : records) {
            if (r.isManagedByPocketServer() && !r.id().isEmpty()) {
                request("DELETE", "/zones/" + seg(zoneId) + "/dns_records/" + seg(r.id()), null);
                deleted++;
            }
        }
        return deleted;
    }

    // ---- Website cache rule, purge & analytics (used in M5b, tested cleanly with fixtures) ----

    public static Map<String, Object> buildWebsiteCacheRulePayload(List<String> websiteHostnames) {
        StringBuilder expr = new StringBuilder("(http.host in {");
        for (int i = 0; i < websiteHostnames.size(); i++) {
            if (i > 0) expr.append(' ');
            expr.append('"').append(websiteHostnames.get(i)).append('"');
        }
        expr.append("})");

        Map<String, Object> edgeTtl = new LinkedHashMap<>();
        edgeTtl.put("mode", "respect_origin");
        Map<String, Object> browserTtl = new LinkedHashMap<>();
        browserTtl.put("mode", "respect_origin");
        Map<String, Object> actionParams = new LinkedHashMap<>();
        actionParams.put("cache", true);
        actionParams.put("edge_ttl", edgeTtl);
        actionParams.put("browser_ttl", browserTtl);

        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("action", "set_cache_settings");
        rule.put("expression", expr.toString());
        rule.put("description", "pocket-server-sites");
        rule.put("enabled", true);
        rule.put("action_parameters", actionParams);
        return rule;
    }

    @SuppressWarnings("unchecked")
    public void upsertWebsiteCacheRule(String zoneId, List<String> websiteHostnames) throws IOException {
        if (websiteHostnames == null || websiteHostnames.isEmpty()) return;
        Map<String, Object> existingRuleset = null;
        try {
            Map<String, Object> env = request("GET",
                    "/zones/" + seg(zoneId) + "/rulesets/phases/http_request_cache_settings/entrypoint", null);
            if (env.get("result") instanceof Map<?, ?> m) {
                existingRuleset = (Map<String, Object>) m;
            }
        } catch (ApiException e) {
            if (e.httpCode != 404) throw e;
        }

        List<Object> rules = new ArrayList<>();
        if (existingRuleset != null && existingRuleset.get("rules") instanceof List<?> oldRules) {
            for (Object r : oldRules) {
                if (r instanceof Map<?, ?> rm
                        && "pocket-server-sites".equals(MiniJson.optString((Map<String, Object>) rm, "description", ""))) {
                    continue;
                }
                rules.add(r);
            }
        }
        rules.add(buildWebsiteCacheRulePayload(websiteHostnames));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "Pocket Server cache rules");
        body.put("kind", "zone");
        body.put("phase", "http_request_cache_settings");
        body.put("rules", rules);

        request("PUT", "/zones/" + seg(zoneId) + "/rulesets/phases/http_request_cache_settings/entrypoint", body);
    }

    public void enableSmartTieredCacheBestEffort(String zoneId) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("value", "on");
            request("PATCH", "/zones/" + seg(zoneId) + "/argo/tiered_caching", body);
        } catch (IOException ignored) {
        }
    }

    public boolean createCacheEverythingPageRuleBestEffort(String zoneId, String hostname) {
        try {
            Map<String, Object> constraint = new LinkedHashMap<>();
            constraint.put("operator", "matches");
            constraint.put("value", hostname + "/*");
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("target", "url");
            target.put("constraint", constraint);

            Map<String, Object> cacheLevel = new LinkedHashMap<>();
            cacheLevel.put("id", "cache_level");
            cacheLevel.put("value", "cache_everything");
            Map<String, Object> originCache = new LinkedHashMap<>();
            originCache.put("id", "origin_cache_control");
            originCache.put("value", "on");

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("targets", List.of(target));
            body.put("actions", List.of(cacheLevel, originCache));
            body.put("priority", 1);
            body.put("status", "active");
            request("POST", "/zones/" + seg(zoneId) + "/pagerules", body);
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    public static boolean checkEdgeCacheHit(String hostname) {
        for (int i = 0; i < 2; i++) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) URI.create("https://" + hostname + "/").toURL().openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(8_000);
                conn.setReadTimeout(8_000);
                conn.setInstanceFollowRedirects(true);
                conn.getResponseCode();
                String cfStatus = conn.getHeaderField("CF-Cache-Status");
                if (i == 1 && cfStatus != null && "HIT".equalsIgnoreCase(cfStatus.trim())) {
                    return true;
                }
            } catch (Exception ignored) {
                return false;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return false;
    }

    public static Map<String, Object> buildPurgePayload(String hostname, List<String> changedPaths) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (changedPaths == null || changedPaths.isEmpty() || changedPaths.size() > 30) {
            body.put("hosts", List.of(hostname));
            return body;
        }
        List<String> files = new ArrayList<>();
        for (String p : changedPaths) {
            String clean = p.startsWith("/") ? p : "/" + p;
            String base = "https://" + hostname;
            addUnique(files, base + clean);
            if (clean.endsWith(".html")) {
                String noExt = clean.substring(0, clean.length() - 5);
                if (noExt.endsWith("/index")) {
                    String dir = noExt.substring(0, noExt.length() - 5);
                    addUnique(files, base + (dir.isEmpty() ? "/" : dir));
                    if (dir.length() > 1 && dir.endsWith("/")) {
                        addUnique(files, base + dir.substring(0, dir.length() - 1));
                    }
                } else {
                    addUnique(files, base + noExt);
                    addUnique(files, base + noExt + "/");
                }
            }
            if (files.size() > 30) {
                body.put("hosts", List.of(hostname));
                return body;
            }
        }
        body.put("files", files);
        return body;
    }

    public void purgeCache(String zoneId, String hostname, List<String> changedPaths) throws IOException {
        Map<String, Object> payload = buildPurgePayload(hostname, changedPaths);
        request("POST", "/zones/" + seg(zoneId) + "/purge_cache", payload);
    }

    @SuppressWarnings("unchecked")
    public AnalyticsSummary fetchWeeklyAnalytics(String zoneId, String hostname, String sinceIso, String untilIso) throws IOException {
        String gql = "query($zone:String!,$host:String!,$since:Time!,$until:Time!){"
                + "viewer{zones(filter:{zoneTag:$zone}){"
                + "httpRequestsAdaptiveGroups(limit:1,filter:{clientRequestHTTPHost:$host,datetime_geq:$since,datetime_leq:$until}){count}"
                + "cached:httpRequestsAdaptiveGroups(limit:1,filter:{clientRequestHTTPHost:$host,cacheStatus:\"hit\",datetime_geq:$since,datetime_leq:$until}){count}"
                + "}}}";
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("zone", zoneId);
        vars.put("host", hostname);
        vars.put("since", sinceIso);
        vars.put("until", untilIso);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", gql);
        body.put("variables", vars);

        HttpResult res = transport.send("POST", BASE_URL + "/graphql", apiToken, MiniJson.stringify(body));
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            throw new ApiException(res.statusCode(), "Cloudflare Analytics unavailable");
        }
        return parseAnalyticsResponse(res.body());
    }

    @SuppressWarnings("unchecked")
    public static AnalyticsSummary parseAnalyticsResponse(String json) {
        Map<String, Object> root = MiniJson.parseObject(json);
        Map<String, Object> data = (Map<String, Object>) root.get("data");
        if (data == null) return new AnalyticsSummary(0, 0);
        Map<String, Object> viewer = (Map<String, Object>) data.get("viewer");
        if (viewer == null) return new AnalyticsSummary(0, 0);
        List<Object> zones = (List<Object>) viewer.get("zones");
        if (zones == null || zones.isEmpty()) return new AnalyticsSummary(0, 0);
        Map<String, Object> z = (Map<String, Object>) zones.get(0);
        long total = extractGroupCount(z.get("httpRequestsAdaptiveGroups"));
        long cached = extractGroupCount(z.get("cached"));
        return new AnalyticsSummary(total, Math.min(total, cached));
    }

    @SuppressWarnings("unchecked")
    private static long extractGroupCount(Object obj) {
        if (!(obj instanceof List<?> list)) return 0;
        long sum = 0;
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                sum += MiniJson.optLong((Map<String, Object>) m, "count", 0);
            }
        }
        return sum;
    }

    private static void addUnique(List<String> list, String val) {
        if (!list.contains(val)) list.add(val);
    }

    private static Map<String, Object> dnsPayload(String hostname, String target) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "CNAME");
        body.put("name", hostname);
        body.put("content", target);
        body.put("proxied", true);
        body.put("ttl", 1);
        body.put("comment", DNS_COMMENT_TAG);
        return body;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> request(String method, String path, Map<String, Object> body) throws IOException {
        String payload = body == null ? null : MiniJson.stringify(body);
        HttpResult result = transport.send(method, BASE_URL + path, apiToken, payload);
        Map<String, Object> json;
        try {
            json = MiniJson.parseObject(result.body());
        } catch (Exception e) {
            throw new ApiException(result.statusCode(),
                    "Cloudflare returned HTTP " + result.statusCode() + " with an unreadable response.");
        }
        boolean success = MiniJson.optBoolean(json, "success", false);
        if (result.statusCode() < 200 || result.statusCode() >= 300 || !success) {
            throw new ApiException(result.statusCode(), extractErrorMessage(result.statusCode(), json));
        }
        return json;
    }

    @SuppressWarnings("unchecked")
    public static String extractErrorMessage(int code, Map<String, Object> json) {
        Object rawErrors = json.get("errors");
        List<String> messages = new ArrayList<>();
        if (rawErrors instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    String msg = MiniJson.optString((Map<String, Object>) m, "message", "");
                    if (!msg.isBlank()) messages.add(msg);
                }
            }
        }
        return messages.isEmpty()
                ? "Cloudflare request failed (HTTP " + code + ")."
                : String.join(" ", messages);
    }

    private static HttpResult defaultSend(String method, String url, String bearer, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(30_000);
        conn.setRequestMethod(method);
        conn.setRequestProperty("Authorization", "Bearer " + bearer);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "PocketServer/2 Android");
        if (jsonBody != null) {
            byte[] encoded = jsonBody.getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(encoded.length);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(encoded);
            }
        }
        int code = conn.getResponseCode();
        InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String response = readAll(stream);
        conn.disconnect();
        return new HttpResult(code, response);
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        try (BufferedInputStream bis = new BufferedInputStream(in);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = bis.read(buf)) >= 0) {
                if (out.size() + n > MAX_RESPONSE_BYTES) throw new IOException("Cloudflare response too large");
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String seg(String v) {
        try {
            return URLEncoder.encode(v, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }
}
