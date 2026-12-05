package dev.tanzir.pocketserver;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.Objects;

final class SiteConfig {
    final String id;
    final String name;
    final String treeUri;
    final String folderName;
    final int port;
    final String password;
    final boolean uploadsAllowed;
    final boolean enabled;
    final String cloudflareHostname;

    SiteConfig(String id, String name, String treeUri, String folderName, int port,
               String password, boolean uploadsAllowed, boolean enabled,
               String cloudflareHostname) {
        this.id = id;
        this.name = name == null ? "" : name.trim();
        this.treeUri = treeUri == null ? "" : treeUri;
        this.folderName = folderName == null ? "" : folderName;
        this.port = port;
        this.password = password == null ? "" : password;
        this.uploadsAllowed = uploadsAllowed;
        this.enabled = enabled;
        this.cloudflareHostname = normalizeHostname(cloudflareHostname);
    }

    JSONObject toJson() throws JSONException {
        return new JSONObject()
                .put("id", id)
                .put("name", name)
                .put("treeUri", treeUri)
                .put("folderName", folderName)
                .put("port", port)
                .put("password", password)
                .put("uploadsAllowed", uploadsAllowed)
                .put("enabled", enabled)
                .put("cloudflareHostname", cloudflareHostname);
    }

    static SiteConfig fromJson(JSONObject json) throws JSONException {
        return new SiteConfig(
                json.getString("id"),
                json.optString("name", "Site"),
                json.optString("treeUri", ""),
                json.optString("folderName", ""),
                json.optInt("port", 8080),
                json.optString("password", ""),
                json.optBoolean("uploadsAllowed", false),
                json.optBoolean("enabled", true),
                json.optString("cloudflareHostname", ""));
    }

    boolean serverEquivalent(SiteConfig other) {
        return other != null
                && name.equals(other.name)
                && treeUri.equals(other.treeUri)
                && port == other.port
                && password.equals(other.password)
                && uploadsAllowed == other.uploadsAllowed
                && enabled == other.enabled;
    }

    static String normalizeHostname(String value) {
        if (value == null) return "";
        String hostname = value.trim().toLowerCase(Locale.ROOT);
        if (hostname.startsWith("https://")) hostname = hostname.substring(8);
        if (hostname.startsWith("http://")) hostname = hostname.substring(7);
        int slash = hostname.indexOf('/');
        if (slash >= 0) hostname = hostname.substring(0, slash);
        while (hostname.endsWith(".")) hostname = hostname.substring(0, hostname.length() - 1);
        return hostname;
    }

    static boolean validHostname(String hostname) {
        if (hostname == null || hostname.isBlank() || hostname.length() > 253) return false;
        if (!hostname.contains(".")) return false;
        for (String label : hostname.split("\\.")) {
            if (label.isEmpty() || label.length() > 63
                    || label.startsWith("-") || label.endsWith("-")) return false;
            if (!label.matches("[a-z0-9-]+")) return false;
        }
        return true;
    }

    @Override
    public boolean equals(Object value) {
        if (this == value) return true;
        if (!(value instanceof SiteConfig other)) return false;
        return port == other.port && uploadsAllowed == other.uploadsAllowed
                && enabled == other.enabled && id.equals(other.id) && name.equals(other.name)
                && treeUri.equals(other.treeUri) && folderName.equals(other.folderName)
                && password.equals(other.password)
                && cloudflareHostname.equals(other.cloudflareHostname);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, name, treeUri, folderName, port, password,
                uploadsAllowed, enabled, cloudflareHostname);
    }
}
