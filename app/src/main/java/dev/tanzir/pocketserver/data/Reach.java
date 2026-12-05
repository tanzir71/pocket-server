package dev.tanzir.pocketserver.data;

public enum Reach {
    LAN,
    TAILNET,
    PUBLIC;

    public static Reach fromString(String value) {
        if (value == null) return LAN;
        try {
            return Reach.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return LAN;
        }
    }
}
