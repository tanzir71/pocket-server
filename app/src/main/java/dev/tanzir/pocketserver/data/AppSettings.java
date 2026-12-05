package dev.tanzir.pocketserver.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class AppSettings {
    public static final String THEME_SYSTEM = "system";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";

    private static final String FILE = "pocket_server_settings";
    private static final String KEY_START_AFTER_RESTART = "startAfterRestart";
    private static final String KEY_SLOW_WHEN_HOT = "slowWhenHot";
    private static final String KEY_KEEP_WIFI_AWAKE = "keepWifiAwake";
    private static final String KEY_THEME = "theme";
    private static final String KEY_WELCOME_DISMISSED = "welcomeDismissed";
    private static final String KEY_OEM_CHECKS = "oemChecks";
    private static final String KEY_INSTALL_ID = "installId";
    private static final String KEY_LAST_CHARGE_LIMIT_MS = "lastChargeLimitMs";

    private final SharedPreferences prefs;

    public AppSettings(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public boolean isStartAfterRestart() {
        return prefs.getBoolean(KEY_START_AFTER_RESTART, true);
    }

    public void setStartAfterRestart(boolean value) {
        prefs.edit().putBoolean(KEY_START_AFTER_RESTART, value).apply();
    }

    public boolean isSlowWhenHot() {
        return prefs.getBoolean(KEY_SLOW_WHEN_HOT, true);
    }

    public void setSlowWhenHot(boolean value) {
        prefs.edit().putBoolean(KEY_SLOW_WHEN_HOT, value).apply();
    }

    public boolean isKeepWifiAwake() {
        return prefs.getBoolean(KEY_KEEP_WIFI_AWAKE, true);
    }

    public void setKeepWifiAwake(boolean value) {
        prefs.edit().putBoolean(KEY_KEEP_WIFI_AWAKE, value).apply();
    }

    public String getTheme() {
        return prefs.getString(KEY_THEME, THEME_SYSTEM);
    }

    public void setTheme(String theme) {
        prefs.edit().putString(KEY_THEME, theme).apply();
        applyTheme(theme);
    }

    public static void applyTheme(String theme) {
        int mode = switch (theme == null ? THEME_SYSTEM : theme) {
            case THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO;
            case THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES;
            default -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        };
        AppCompatDelegate.setDefaultNightMode(mode);
    }

    public boolean isWelcomeDismissed() {
        return prefs.getBoolean(KEY_WELCOME_DISMISSED, false);
    }

    public void setWelcomeDismissed(boolean dismissed) {
        prefs.edit().putBoolean(KEY_WELCOME_DISMISSED, dismissed).apply();
    }

    public Set<String> getOemChecks() {
        return new HashSet<>(prefs.getStringSet(KEY_OEM_CHECKS, Set.of()));
    }

    public void markOemCheckDone(String key) {
        Set<String> set = getOemChecks();
        set.add(key);
        prefs.edit().putStringSet(KEY_OEM_CHECKS, set).apply();
    }

    public String getInstallShortId() {
        String id = prefs.getString(KEY_INSTALL_ID, "");
        if (id == null || id.isEmpty()) {
            id = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
            prefs.edit().putString(KEY_INSTALL_ID, id).apply();
        }
        return id;
    }

    public long getLastChargeLimitObservedMs() {
        return prefs.getLong(KEY_LAST_CHARGE_LIMIT_MS, 0L);
    }

    public void recordChargeLimitObserved(long nowMs) {
        prefs.edit().putLong(KEY_LAST_CHARGE_LIMIT_MS, nowMs).apply();
    }
}
