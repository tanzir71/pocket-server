package dev.tanzir.pocketserver.data;

public enum PublicMode {
    QUICK,
    DOMAIN;

    public static PublicMode fromString(String value) {
        if (value == null) return QUICK;
        try {
            return PublicMode.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return QUICK;
        }
    }
}
