package dev.tanzir.pocketserver;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

final class ServerRuntime {
    final boolean serviceRunning;
    final String globalError;
    final String lanAddress;
    final String tailscaleAddress;
    final String cloudflareStatus;
    final Map<String, SiteState> sites;

    ServerRuntime(boolean serviceRunning, String globalError, String lanAddress,
                  String tailscaleAddress, String cloudflareStatus,
                  Map<String, SiteState> sites) {
        this.serviceRunning = serviceRunning;
        this.globalError = value(globalError);
        this.lanAddress = value(lanAddress);
        this.tailscaleAddress = value(tailscaleAddress);
        this.cloudflareStatus = value(cloudflareStatus);
        this.sites = Collections.unmodifiableMap(new LinkedHashMap<>(sites));
    }

    static ServerRuntime empty() {
        return new ServerRuntime(false, "", "", "", "", Collections.emptyMap());
    }

    static ServerRuntime load(Context context) {
        String encoded = ServerPreferences.get(context)
                .getString(ServerPreferences.KEY_RUNTIME, "");
        if (encoded == null || encoded.isBlank()) return empty();
        try {
            JSONObject json = new JSONObject(encoded);
            Map<String, SiteState> states = new LinkedHashMap<>();
            JSONArray sites = json.optJSONArray("sites");
            if (sites != null) {
                for (int index = 0; index < sites.length(); index++) {
                    SiteState state = SiteState.fromJson(sites.getJSONObject(index));
                    states.put(state.id, state);
                }
            }
            return new ServerRuntime(
                    json.optBoolean("serviceRunning", false),
                    json.optString("globalError", ""),
                    json.optString("lanAddress", ""),
                    json.optString("tailscaleAddress", ""),
                    json.optString("cloudflareStatus", ""),
                    states);
        } catch (JSONException exception) {
            return empty();
        }
    }

    void save(Context context) {
        JSONObject json = new JSONObject();
        JSONArray siteArray = new JSONArray();
        try {
            json.put("serviceRunning", serviceRunning)
                    .put("globalError", globalError)
                    .put("lanAddress", lanAddress)
                    .put("tailscaleAddress", tailscaleAddress)
                    .put("cloudflareStatus", cloudflareStatus);
            for (SiteState state : sites.values()) siteArray.put(state.toJson());
            json.put("sites", siteArray);
        } catch (JSONException exception) {
            throw new IllegalStateException(exception);
        }
        ServerPreferences.get(context).edit()
                .putString(ServerPreferences.KEY_RUNTIME, json.toString())
                .apply();
    }

    static final class SiteState {
        final String id;
        final boolean running;
        final String error;
        final String localUrl;
        final String tailscaleUrl;
        final String cloudflareUrl;

        SiteState(String id, boolean running, String error, String localUrl,
                  String tailscaleUrl, String cloudflareUrl) {
            this.id = id;
            this.running = running;
            this.error = value(error);
            this.localUrl = value(localUrl);
            this.tailscaleUrl = value(tailscaleUrl);
            this.cloudflareUrl = value(cloudflareUrl);
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject()
                    .put("id", id)
                    .put("running", running)
                    .put("error", error)
                    .put("localUrl", localUrl)
                    .put("tailscaleUrl", tailscaleUrl)
                    .put("cloudflareUrl", cloudflareUrl);
        }

        static SiteState fromJson(JSONObject json) throws JSONException {
            return new SiteState(
                    json.getString("id"),
                    json.optBoolean("running", false),
                    json.optString("error", ""),
                    json.optString("localUrl", ""),
                    json.optString("tailscaleUrl", ""),
                    json.optString("cloudflareUrl", ""));
        }
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }
}
