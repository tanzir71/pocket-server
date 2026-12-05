package dev.tanzir.pocketserver;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class CloudflareConfig {
    public final boolean enabled;
    public final String accountId;
    public final String zoneId;
    public final String zoneName;
    public final String tunnelName;
    public final String tunnelId;
    public final List<String> managedHostnames;

    CloudflareConfig(boolean enabled, String accountId, String zoneId, String zoneName,
                     String tunnelName, String tunnelId, List<String> managedHostnames) {
        this.enabled = enabled;
        this.accountId = clean(accountId);
        this.zoneId = clean(zoneId);
        this.zoneName = SiteConfig.normalizeHostname(zoneName);
        this.tunnelName = clean(tunnelName);
        this.tunnelId = clean(tunnelId);
        this.managedHostnames = List.copyOf(managedHostnames);
    }

    public static CloudflareConfig load(Context context) {
        SharedPreferences preferences = ServerPreferences.get(context);
        String name = preferences.getString(ServerPreferences.KEY_CF_TUNNEL_NAME, "");
        if (name == null || name.isBlank()) name = "pocket-server-" + UUID.randomUUID().toString().substring(0, 8);
        return new CloudflareConfig(
                preferences.getBoolean(ServerPreferences.KEY_CF_ENABLED, false),
                preferences.getString(ServerPreferences.KEY_CF_ACCOUNT_ID, ""),
                preferences.getString(ServerPreferences.KEY_CF_ZONE_ID, ""),
                preferences.getString(ServerPreferences.KEY_CF_ZONE_NAME, ""),
                name,
                preferences.getString(ServerPreferences.KEY_CF_TUNNEL_ID, ""),
                decodeHostnames(preferences.getString(ServerPreferences.KEY_CF_MANAGED_HOSTNAMES, "[]")));
    }

    void save(Context context) {
        JSONArray hostnames = new JSONArray();
        for (String hostname : managedHostnames) hostnames.put(hostname);
        ServerPreferences.get(context).edit()
                .putBoolean(ServerPreferences.KEY_CF_ENABLED, enabled)
                .putString(ServerPreferences.KEY_CF_ACCOUNT_ID, accountId)
                .putString(ServerPreferences.KEY_CF_ZONE_ID, zoneId)
                .putString(ServerPreferences.KEY_CF_ZONE_NAME, zoneName)
                .putString(ServerPreferences.KEY_CF_TUNNEL_NAME, tunnelName)
                .putString(ServerPreferences.KEY_CF_TUNNEL_ID, tunnelId)
                .putString(ServerPreferences.KEY_CF_MANAGED_HOSTNAMES, hostnames.toString())
                .apply();
    }

    CloudflareConfig withTunnel(String id) {
        return new CloudflareConfig(enabled, accountId, zoneId, zoneName,
                tunnelName, id, managedHostnames);
    }

    CloudflareConfig afterSync(String resolvedZoneName, List<String> hostnames) {
        return new CloudflareConfig(enabled, accountId, zoneId, resolvedZoneName,
                tunnelName, tunnelId, hostnames);
    }

    boolean hasAccountDetails() {
        return !accountId.isBlank() && !zoneId.isBlank() && !tunnelName.isBlank();
    }

    private static List<String> decodeHostnames(String encoded) {
        List<String> values = new ArrayList<>();
        if (encoded == null || encoded.isBlank()) return values;
        try {
            JSONArray json = new JSONArray(encoded);
            for (int index = 0; index < json.length(); index++) {
                String hostname = SiteConfig.normalizeHostname(json.optString(index));
                if (!hostname.isBlank()) values.add(hostname);
            }
        } catch (JSONException ignored) {
        }
        return values;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
