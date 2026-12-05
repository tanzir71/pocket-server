package dev.tanzir.pocketserver;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class CloudflareApi {
    private static final String BASE_URL = "https://api.cloudflare.com/client/v4";
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final String DNS_COMMENT = "Managed by Pocket Server";

    private final String apiToken;

    CloudflareApi(String apiToken) {
        this.apiToken = apiToken;
    }

    Zone validateZone(String accountId, String zoneId) throws IOException, JSONException {
        JSONObject zone = resultObject(request("GET", "/zones/" + segment(zoneId), null));
        String name = SiteConfig.normalizeHostname(zone.getString("name"));
        JSONObject account = zone.optJSONObject("account");
        if (account != null && !accountId.equals(account.optString("id"))) {
            throw new IOException("The Zone ID does not belong to the supplied Cloudflare account.");
        }
        return new Zone(name);
    }

    String createTunnel(String accountId, String name) throws IOException, JSONException {
        JSONObject body = new JSONObject()
                .put("name", name)
                .put("config_src", "cloudflare");
        JSONObject tunnel = resultObject(request(
                "POST", "/accounts/" + segment(accountId) + "/cfd_tunnel", body));
        return tunnel.getString("id");
    }

    String getTunnelToken(String accountId, String tunnelId) throws IOException, JSONException {
        Object result = request("GET", "/accounts/" + segment(accountId)
                + "/cfd_tunnel/" + segment(tunnelId) + "/token", null).get("result");
        if (!(result instanceof String token) || token.isBlank()) {
            throw new IOException("Cloudflare returned an empty tunnel token.");
        }
        return token;
    }

    void updateIngress(String accountId, String tunnelId, List<SiteConfig> sites)
            throws IOException, JSONException {
        JSONArray ingress = new JSONArray();
        for (SiteConfig site : sites) {
            if (!site.enabled || site.cloudflareHostname.isBlank()) continue;
            ingress.put(new JSONObject()
                    .put("hostname", site.cloudflareHostname)
                    .put("service", "http://127.0.0.1:" + site.port));
        }
        ingress.put(new JSONObject().put("service", "http_status:404"));
        JSONObject body = new JSONObject().put("config", new JSONObject().put("ingress", ingress));
        request("PUT", "/accounts/" + segment(accountId)
                + "/cfd_tunnel/" + segment(tunnelId) + "/configurations", body);
    }

    void syncDns(String zoneId, String tunnelId, List<String> previous, List<String> desired)
            throws IOException, JSONException {
        String target = tunnelId + ".cfargotunnel.com";
        Set<String> desiredSet = new HashSet<>(desired);
        for (String hostname : desired) ensureDnsRecord(zoneId, hostname, target);
        for (String hostname : previous) {
            if (!desiredSet.contains(hostname)) deleteManagedDnsRecord(zoneId, hostname, target);
        }
    }

    private void ensureDnsRecord(String zoneId, String hostname, String target)
            throws IOException, JSONException {
        JSONArray records = findDnsRecords(zoneId, hostname);
        if (records.length() == 0) {
            JSONObject body = dnsBody(hostname, target);
            request("POST", "/zones/" + segment(zoneId) + "/dns_records", body);
            return;
        }

        JSONObject managed = null;
        for (int index = 0; index < records.length(); index++) {
            JSONObject record = records.getJSONObject(index);
            if ("CNAME".equals(record.optString("type"))
                    && target.equalsIgnoreCase(record.optString("content"))) {
                managed = record;
                break;
            }
        }
        if (managed == null) {
            throw new IOException(hostname + " already has a different DNS record. "
                    + "Remove it in Cloudflare or choose another hostname.");
        }
        request("PUT", "/zones/" + segment(zoneId) + "/dns_records/"
                + segment(managed.getString("id")), dnsBody(hostname, target));
    }

    private void deleteManagedDnsRecord(String zoneId, String hostname, String target)
            throws IOException, JSONException {
        JSONArray records = findDnsRecords(zoneId, hostname);
        for (int index = 0; index < records.length(); index++) {
            JSONObject record = records.getJSONObject(index);
            if ("CNAME".equals(record.optString("type"))
                    && target.equalsIgnoreCase(record.optString("content"))
                    && record.optString("comment", "").contains("Pocket Server")) {
                request("DELETE", "/zones/" + segment(zoneId) + "/dns_records/"
                        + segment(record.getString("id")), null);
            }
        }
    }

    private JSONArray findDnsRecords(String zoneId, String hostname) throws IOException, JSONException {
        String path = "/zones/" + segment(zoneId) + "/dns_records?name="
                + segment(hostname);
        Object result = request("GET", path, null).get("result");
        if (!(result instanceof JSONArray records)) throw new IOException("Cloudflare returned invalid DNS data.");
        return records;
    }

    private static JSONObject dnsBody(String hostname, String target) throws JSONException {
        return new JSONObject()
                .put("type", "CNAME")
                .put("name", hostname)
                .put("content", target)
                .put("proxied", true)
                .put("ttl", 1)
                .put("comment", DNS_COMMENT);
    }

    private JSONObject request(String method, String path, JSONObject body)
            throws IOException, JSONException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(BASE_URL + path).toURL().openConnection();
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(30_000);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Authorization", "Bearer " + apiToken);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", "PocketServer/1.1 Android");
        if (body != null) {
            byte[] encoded = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(encoded.length);
            connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream output = connection.getOutputStream()) {
                output.write(encoded);
            }
        }

        int code = connection.getResponseCode();
        InputStream stream = code >= 200 && code < 300
                ? connection.getInputStream() : connection.getErrorStream();
        String response = readResponse(stream);
        connection.disconnect();
        JSONObject json;
        try {
            json = new JSONObject(response);
        } catch (JSONException exception) {
            throw new IOException("Cloudflare returned HTTP " + code + " with an unreadable response.");
        }
        if (code < 200 || code >= 300 || !json.optBoolean("success", false)) {
            throw new IOException(errorMessage(code, json));
        }
        return json;
    }

    private static JSONObject resultObject(JSONObject response) throws IOException, JSONException {
        Object result = response.get("result");
        if (!(result instanceof JSONObject object)) throw new IOException("Cloudflare returned invalid data.");
        return object;
    }

    private static String readResponse(InputStream input) throws IOException {
        if (input == null) return "";
        try (BufferedInputStream stream = new BufferedInputStream(input);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) != -1) {
                if (output.size() + read > MAX_RESPONSE_BYTES) throw new IOException("Cloudflare response was too large.");
                output.write(buffer, 0, read);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String errorMessage(int code, JSONObject json) {
        JSONArray errors = json.optJSONArray("errors");
        List<String> messages = new ArrayList<>();
        if (errors != null) {
            for (int index = 0; index < errors.length(); index++) {
                String message = errors.optJSONObject(index) == null ? ""
                        : errors.optJSONObject(index).optString("message", "");
                if (!message.isBlank()) messages.add(message);
            }
        }
        return messages.isEmpty() ? "Cloudflare request failed (HTTP " + code + ")."
                : String.join(" ", messages);
    }

    private static String segment(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (UnsupportedEncodingException exception) {
            throw new AssertionError(exception);
        }
    }

    record Zone(String name) {}
}
