package dev.tanzir.pocketserver.data;

import dev.tanzir.pocketserver.http.MiniJson;
import dev.tanzir.pocketserver.http.ShareDescriptor;

import java.util.LinkedHashMap;
import java.util.Map;

public final class GuestLink {
    public final String id;
    public final String tokenHash;
    public final String label;
    public final Long expiresAt;
    public final Integer maxDownloads;
    public final int downloads;
    public final boolean uploadOnly;
    public final boolean revoked;
    public final long createdAt;

    public GuestLink(String id, String tokenHash, String label, Long expiresAt,
                     Integer maxDownloads, int downloads, boolean uploadOnly,
                     boolean revoked, long createdAt) {
        this.id = id;
        this.tokenHash = tokenHash == null ? "" : tokenHash;
        this.label = label == null ? "" : label.trim();
        this.expiresAt = expiresAt;
        this.maxDownloads = maxDownloads;
        this.downloads = Math.max(0, downloads);
        this.uploadOnly = uploadOnly;
        this.revoked = revoked;
        this.createdAt = createdAt;
    }

    public boolean isActive(long nowMs) {
        if (revoked) return false;
        if (expiresAt != null && expiresAt > 0 && nowMs >= expiresAt) return false;
        if (maxDownloads != null && maxDownloads > 0 && downloads >= maxDownloads) return false;
        return true;
    }

    public GuestLink withRevoked(boolean newRevoked) {
        return new GuestLink(id, tokenHash, label, expiresAt, maxDownloads, downloads, uploadOnly, newRevoked, createdAt);
    }

    public GuestLink withIncrementedDownloads() {
        return new GuestLink(id, tokenHash, label, expiresAt, maxDownloads, downloads + 1, uploadOnly, revoked, createdAt);
    }

    public ShareDescriptor.GuestLinkRecord toRecord() {
        return new ShareDescriptor.GuestLinkRecord(id, tokenHash, label, expiresAt, maxDownloads, downloads, uploadOnly, revoked);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("tokenHash", tokenHash);
        m.put("label", label);
        m.put("expiresAt", expiresAt);
        m.put("maxDownloads", maxDownloads);
        m.put("downloads", downloads);
        m.put("uploadOnly", uploadOnly);
        m.put("revoked", revoked);
        m.put("createdAt", createdAt);
        return m;
    }

    public static GuestLink fromMap(Map<String, Object> m) {
        Object expObj = m.get("expiresAt");
        Long exp = expObj instanceof Number n ? n.longValue() : null;
        Object maxObj = m.get("maxDownloads");
        Integer maxDl = maxObj instanceof Number n ? n.intValue() : null;
        return new GuestLink(
                MiniJson.optString(m, "id", ""),
                MiniJson.optString(m, "tokenHash", ""),
                MiniJson.optString(m, "label", ""),
                exp,
                maxDl,
                MiniJson.optInt(m, "downloads", 0),
                MiniJson.optBoolean(m, "uploadOnly", false),
                MiniJson.optBoolean(m, "revoked", false),
                MiniJson.optLong(m, "createdAt", System.currentTimeMillis())
        );
    }
}
