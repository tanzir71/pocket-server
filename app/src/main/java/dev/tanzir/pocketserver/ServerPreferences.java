package dev.tanzir.pocketserver;

import android.content.Context;
import android.content.SharedPreferences;

final class ServerPreferences {
    static final String FILE = "server_preferences";

    // Current multi-site state.
    static final String KEY_SITES = "sites_v2";
    static final String KEY_CONFIG_REVISION = "config_revision";
    static final String KEY_SHOULD_RUN = "should_run";
    static final String KEY_RUNTIME = "runtime_v2";

    // Cloudflare account and tunnel metadata. Secrets are stored through SecretStore.
    static final String KEY_CF_ENABLED = "cloudflare_enabled";
    static final String KEY_CF_ACCOUNT_ID = "cloudflare_account_id";
    static final String KEY_CF_ZONE_ID = "cloudflare_zone_id";
    static final String KEY_CF_ZONE_NAME = "cloudflare_zone_name";
    static final String KEY_CF_TUNNEL_NAME = "cloudflare_tunnel_name";
    static final String KEY_CF_TUNNEL_ID = "cloudflare_tunnel_id";
    static final String KEY_CF_MANAGED_HOSTNAMES = "cloudflare_managed_hostnames";

    // Legacy single-site keys, retained only for one-time migration from v1.0.
    static final String KEY_TREE_URI = "tree_uri";
    static final String KEY_FOLDER_NAME = "folder_name";
    static final String KEY_PORT = "port";
    static final String KEY_PASSWORD = "password";
    static final String KEY_UPLOADS = "uploads";
    static final String KEY_RUNNING = "running";
    static final String KEY_ADDRESS = "address";
    static final String KEY_ERROR = "error";

    private ServerPreferences() {}

    static SharedPreferences get(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }
}
