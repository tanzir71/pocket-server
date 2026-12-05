package dev.tanzir.pocketserver.data;

import android.content.Context;
import android.content.SharedPreferences;

import dev.tanzir.pocketserver.http.MiniJson;
import dev.tanzir.pocketserver.http.ShareKind;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One-time atomic migration from Pocket Server v1.1 SharedPreferences ("sites" JSON + Cloudflare prefs)
 * into v2 filesDir/shares.json, filesDir/cloudflare.json, and Keystore-encrypted share passwords.
 */
public final class Migration {
    public static final String PREF_FILE = "pocket_server";
    public static final String KEY_SITES = "sites";
    public static final String KEY_TREE_URI = "tree_uri";
    public static final String KEY_FOLDER_NAME = "folder_name";
    public static final String KEY_PORT = "port";
    public static final String KEY_PASSWORD = "password";
    public static final String KEY_UPLOADS = "uploads_allowed";
    public static final String KEY_CF_ENABLED = "cloudflare_enabled";
    public static final String KEY_CF_ACCOUNT_ID = "cloudflare_account_id";
    public static final String KEY_CF_ZONE_ID = "cloudflare_zone_id";
    public static final String KEY_CF_ZONE_NAME = "cloudflare_zone_name";
    public static final String KEY_CF_TUNNEL_NAME = "cloudflare_tunnel_name";
    public static final String KEY_CF_TUNNEL_ID = "cloudflare_tunnel_id";
    public static final String KEY_CF_MANAGED_HOSTNAMES = "cloudflare_managed_hostnames";

    public interface PrefsBackend {
        boolean contains(String key);
        String getString(String key, String def);
        int getInt(String key, int def);
        boolean getBoolean(String key, boolean def);
        void remove(String key);
    }

    private Migration() {}

    public static void runIfNeeded(Context context) {
        Context app = context.getApplicationContext();
        SharedPreferences sp = app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
        PrefsBackend prefs = new PrefsBackend() {
            @Override public boolean contains(String key) { return sp.contains(key); }
            @Override public String getString(String key, String def) { return sp.getString(key, def); }
            @Override public int getInt(String key, int def) { return sp.getInt(key, def); }
            @Override public boolean getBoolean(String key, boolean def) { return sp.getBoolean(key, def); }
            @Override public void remove(String key) { sp.edit().remove(key).apply(); }
        };
        runIfNeeded(prefs, SecretStore.android(app), new ShareRepository(app),
                new File(app.getFilesDir(), "cloudflare.json"), PasswordHasher.DEFAULT_ITERATIONS);
    }

    @SuppressWarnings("unchecked")
    public static boolean runIfNeeded(
            PrefsBackend prefs,
            SecretStore.Backend secrets,
            ShareRepository repo,
            File cloudflareFile,
            int pbkdf2Iterations
    ) {
        if (repo.exists()) {
            // Ensure stale plain-text legacy keys are always scrubbed
            if (prefs.contains(KEY_SITES)) prefs.remove(KEY_SITES);
            if (prefs.contains(KEY_PASSWORD)) prefs.remove(KEY_PASSWORD);
            return false;
        }

        boolean hasLegacySites = prefs.contains(KEY_SITES);
        boolean hasLegacyV10 = !hasLegacySites && prefs.contains(KEY_TREE_URI)
                && !prefs.getString(KEY_TREE_URI, "").isBlank();

        if (!hasLegacySites && !hasLegacyV10) {
            return false;
        }

        List<ShareConfig> migrated = new ArrayList<>();
        long now = System.currentTimeMillis();

        if (hasLegacySites) {
            String raw = prefs.getString(KEY_SITES, "[]");
            try {
                List<Object> arr = MiniJson.parseArray(raw);
                for (Object item : arr) {
                    if (!(item instanceof Map<?, ?> mRaw)) continue;
                    Map<String, Object> m = (Map<String, Object>) mRaw;
                    String id = MiniJson.optString(m, "id", ShareRepository.newShareId());
                    String name = MiniJson.optString(m, "name", "Share");
                    String treeUri = MiniJson.optString(m, "treeUri", "");
                    String folderName = MiniJson.optString(m, "folderName", "");
                    int port = MiniJson.optInt(m, "port", 8080);
                    String plainPw = MiniJson.optString(m, "password", "");
                    boolean uploadsAllowed = MiniJson.optBoolean(m, "uploadsAllowed", false);
                    boolean enabled = MiniJson.optBoolean(m, "enabled", true);
                    String cfHost = ShareConfig.normalizeHostname(MiniJson.optString(m, "cloudflareHostname", ""));

                    migrated.add(buildMigratedShare(
                            id, name, treeUri, folderName, port, plainPw,
                            uploadsAllowed, enabled, cfHost, now, secrets, pbkdf2Iterations
                    ));
                }
            } catch (Exception ignored) {
            }
        } else {
            String id = ShareRepository.newShareId();
            String plainPw = prefs.getString(KEY_PASSWORD, "");
            if (plainPw == null || plainPw.isBlank()) plainPw = PasswordHasher.generatePassword();
            migrated.add(buildMigratedShare(
                    id, "My files",
                    prefs.getString(KEY_TREE_URI, ""),
                    prefs.getString(KEY_FOLDER_NAME, "Selected folder"),
                    prefs.getInt(KEY_PORT, 8080),
                    plainPw,
                    prefs.getBoolean(KEY_UPLOADS, false),
                    true, "", now, secrets, pbkdf2Iterations
            ));
        }

        // Write shares.json atomically BEFORE clearing legacy SharedPreferences
        repo.writeAll(new ShareRepository.StoreData(ShareRepository.SCHEMA_VERSION, "", migrated));

        // Migrate Cloudflare config into cloudflare.json
        migrateCloudflare(prefs, secrets, cloudflareFile);

        // Clear plain-text legacy keys
        prefs.remove(KEY_SITES);
        prefs.remove(KEY_PASSWORD);
        prefs.remove(KEY_TREE_URI);
        return true;
    }

    private static ShareConfig buildMigratedShare(
            String id, String name, String treeUri, String folderName, int port,
            String plainPw, boolean uploadsAllowed, boolean enabled, String cfHost,
            long now, SecretStore.Backend secrets, int pbkdf2Iterations
    ) {
        String secretRef = SecretStore.sharePasswordKey(id);
        boolean pwOn = plainPw != null && !plainPw.isBlank();
        String salt = "";
        String hash = "";
        if (pwOn) {
            secrets.put(secretRef, plainPw);
            PasswordHasher.HashResult hashed = PasswordHasher.hash(plainPw, pbkdf2Iterations);
            salt = hashed.saltBase64();
            hash = hashed.hashBase64();
        }
        boolean isPublic = !cfHost.isEmpty();
        ShareConfig.Builder b = new ShareConfig.Builder(id);
        b.kind = ShareKind.FOLDER;
        b.name = name;
        b.treeUri = treeUri;
        b.folderLabel = folderName;
        b.port = port;
        b.reach = isPublic ? Reach.PUBLIC : Reach.TAILNET;
        b.publicMode = isPublic ? PublicMode.DOMAIN : PublicMode.QUICK;
        b.hostname = cfHost;
        b.passwordOn = pwOn;
        b.passwordSecretRef = secretRef;
        b.pwSalt = salt;
        b.pwHash = hash;
        b.allowUploads = uploadsAllowed;
        b.allowModify = false;
        b.paused = !enabled;
        b.createdAt = now;
        b.passwordChangedAt = now;
        b.contentMode = ShareConfig.CONTENT_MODE_LIVE;
        return b.build();
    }

    private static void migrateCloudflare(PrefsBackend prefs, SecretStore.Backend secrets, File cfFile) {
        if (cfFile == null || cfFile.exists()) return;
        String tunnelId = prefs.getString(KEY_CF_TUNNEL_ID, "");
        String accountId = prefs.getString(KEY_CF_ACCOUNT_ID, "");
        String zoneId = prefs.getString(KEY_CF_ZONE_ID, "");
        String zoneName = prefs.getString(KEY_CF_ZONE_NAME, "");
        String tunnelName = prefs.getString(KEY_CF_TUNNEL_NAME, "");
        boolean connected = secrets != null && secrets.contains(SecretStore.CF_TUNNEL_TOKEN)
                && !secrets.get(SecretStore.CF_TUNNEL_TOKEN).isBlank();
        if (!connected && tunnelId.isBlank() && zoneId.isBlank()) return;

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("connected", connected);
        m.put("accountId", accountId);
        m.put("zoneId", zoneId);
        m.put("zoneName", ShareConfig.normalizeHostname(zoneName));
        m.put("tunnelName", tunnelName);
        m.put("tunnelId", tunnelId);
        try {
            File parent = cfFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(cfFile)) {
                fos.write(MiniJson.stringify(m).getBytes(StandardCharsets.UTF_8));
                fos.getFD().sync();
            }
        } catch (IOException ignored) {
        }
    }
}
