package dev.tanzir.pocketserver;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

final class SiteRepository {
    private static final Object LOCK = new Object();
    private static final String PASSWORD_ALPHABET =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%";

    private SiteRepository() {}

    static List<SiteConfig> load(Context context) {
        synchronized (LOCK) {
            SharedPreferences preferences = ServerPreferences.get(context);
            if (!preferences.contains(ServerPreferences.KEY_SITES)) migrateLegacy(preferences);
            return decode(preferences.getString(ServerPreferences.KEY_SITES, "[]"));
        }
    }

    static SiteConfig find(Context context, String id) {
        for (SiteConfig site : load(context)) if (site.id.equals(id)) return site;
        return null;
    }

    static void save(Context context, SiteConfig site) {
        synchronized (LOCK) {
            List<SiteConfig> sites = load(context);
            boolean replaced = false;
            for (int index = 0; index < sites.size(); index++) {
                if (sites.get(index).id.equals(site.id)) {
                    sites.set(index, site);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) sites.add(site);
            validate(sites);
            persist(context, sites);
        }
    }

    static void delete(Context context, String id) {
        synchronized (LOCK) {
            List<SiteConfig> sites = load(context);
            sites.removeIf(site -> site.id.equals(id));
            persist(context, sites);
        }
    }

    static int nextAvailablePort(Context context) {
        Set<Integer> used = new HashSet<>();
        for (SiteConfig site : load(context)) used.add(site.port);
        for (int port = 8080; port <= 65535; port++) if (!used.contains(port)) return port;
        return 8080;
    }

    static String newId() {
        return UUID.randomUUID().toString();
    }

    static String generatePassword() {
        SecureRandom random = new SecureRandom();
        StringBuilder password = new StringBuilder(20);
        for (int index = 0; index < 20; index++) {
            password.append(PASSWORD_ALPHABET.charAt(random.nextInt(PASSWORD_ALPHABET.length())));
        }
        return password.toString();
    }

    static void validate(List<SiteConfig> sites) {
        Set<Integer> ports = new HashSet<>();
        Set<String> hostnames = new HashSet<>();
        for (SiteConfig site : sites) {
            if (site.name.isBlank()) throw new IllegalArgumentException("Every site needs a name.");
            if (site.treeUri.isBlank()) throw new IllegalArgumentException("Choose a folder for " + site.name + ".");
            if (site.port < 1024 || site.port > 65535) {
                throw new IllegalArgumentException("Ports must be from 1024 to 65535.");
            }
            if (!ports.add(site.port)) {
                throw new IllegalArgumentException("Each site needs a different port.");
            }
            int minimumPasswordLength = site.cloudflareHostname.isBlank() ? 6 : 12;
            if (site.password.length() < minimumPasswordLength) {
                throw new IllegalArgumentException(site.cloudflareHostname.isBlank()
                        ? "Passwords must have at least 6 characters."
                        : "Internet-facing sites need a password of at least 12 characters.");
            }
            if (!site.cloudflareHostname.isBlank()) {
                if (!SiteConfig.validHostname(site.cloudflareHostname)) {
                    throw new IllegalArgumentException("Enter a complete Cloudflare hostname, such as files.example.com.");
                }
                if (!hostnames.add(site.cloudflareHostname.toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("Each Cloudflare hostname can route to only one site.");
                }
            }
        }
    }

    private static void persist(Context context, List<SiteConfig> sites) {
        JSONArray json = new JSONArray();
        try {
            for (SiteConfig site : sites) json.put(site.toJson());
        } catch (JSONException exception) {
            throw new IllegalStateException("Could not save site settings.", exception);
        }
        SharedPreferences preferences = ServerPreferences.get(context);
        int revision = preferences.getInt(ServerPreferences.KEY_CONFIG_REVISION, 0) + 1;
        preferences.edit()
                .putString(ServerPreferences.KEY_SITES, json.toString())
                .putInt(ServerPreferences.KEY_CONFIG_REVISION, revision)
                .apply();
    }

    private static List<SiteConfig> decode(String value) {
        List<SiteConfig> sites = new ArrayList<>();
        if (value == null || value.isBlank()) return sites;
        try {
            JSONArray json = new JSONArray(value);
            for (int index = 0; index < json.length(); index++) {
                sites.add(SiteConfig.fromJson(json.getJSONObject(index)));
            }
        } catch (JSONException exception) {
            throw new IllegalStateException("Saved site settings are damaged.", exception);
        }
        return sites;
    }

    private static void migrateLegacy(SharedPreferences preferences) {
        JSONArray sites = new JSONArray();
        String treeUri = preferences.getString(ServerPreferences.KEY_TREE_URI, "");
        if (treeUri != null && !treeUri.isBlank()) {
            String password = preferences.getString(ServerPreferences.KEY_PASSWORD, "");
            if (password == null || password.length() < 6) password = generatePassword();
            SiteConfig legacy = new SiteConfig(
                    newId(),
                    "My files",
                    treeUri,
                    preferences.getString(ServerPreferences.KEY_FOLDER_NAME, "Selected folder"),
                    preferences.getInt(ServerPreferences.KEY_PORT, 8080),
                    password,
                    preferences.getBoolean(ServerPreferences.KEY_UPLOADS, false),
                    true,
                    "");
            try {
                sites.put(legacy.toJson());
            } catch (JSONException exception) {
                throw new IllegalStateException(exception);
            }
        }
        preferences.edit().putString(ServerPreferences.KEY_SITES, sites.toString()).apply();
    }
}
