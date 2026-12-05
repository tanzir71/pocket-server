package dev.tanzir.pocketserver.http;

import java.util.Collections;
import java.util.List;

/**
 * Immutable runtime configuration passed to HttpServer / Router for a single share.
 */
public final class ShareDescriptor {
    public final String id;
    public final ShareKind kind;
    public final String name;
    public final String ownerName;
    public final boolean passwordEnabled;
    public final String passwordSalt;
    public final String passwordHash;
    public final boolean allowUploads;
    public final boolean allowModify;
    public final Long expiresAt;
    public final String versionName;
    public final String hostname;
    public final boolean formsEnabled;
    public final boolean cleanUrls;
    public final boolean spaMode;
    public final List<GuestLinkRecord> guestLinks;
    public final boolean agentAccess;
    public final int forwardLocalPort;

    public record GuestLinkRecord(
            String id,
            String tokenHash,
            String label,
            Long expiresAt,
            Integer maxDownloads,
            int downloads,
            boolean uploadOnly,
            boolean revoked
    ) {}

    public ShareDescriptor(
            String id,
            ShareKind kind,
            String name,
            String ownerName,
            boolean passwordEnabled,
            String passwordSalt,
            String passwordHash,
            boolean allowUploads,
            boolean allowModify,
            Long expiresAt,
            String versionName,
            String hostname,
            boolean formsEnabled,
            boolean cleanUrls,
            boolean spaMode,
            List<GuestLinkRecord> guestLinks
    ) {
        this(id, kind, name, ownerName, passwordEnabled, passwordSalt, passwordHash,
                allowUploads, allowModify, expiresAt, versionName, hostname,
                formsEnabled, cleanUrls, spaMode, guestLinks, false, 0);
    }

    public ShareDescriptor(
            String id,
            ShareKind kind,
            String name,
            String ownerName,
            boolean passwordEnabled,
            String passwordSalt,
            String passwordHash,
            boolean allowUploads,
            boolean allowModify,
            Long expiresAt,
            String versionName,
            String hostname,
            boolean formsEnabled,
            boolean cleanUrls,
            boolean spaMode,
            List<GuestLinkRecord> guestLinks,
            boolean agentAccess,
            int forwardLocalPort
    ) {
        this.id = id;
        this.kind = kind == null ? ShareKind.FOLDER : kind;
        this.name = name == null || name.isBlank() ? "Share" : name.trim();
        this.ownerName = ownerName == null ? "" : ownerName.trim();
        this.passwordEnabled = passwordEnabled;
        this.passwordSalt = passwordSalt == null ? "" : passwordSalt;
        this.passwordHash = passwordHash == null ? "" : passwordHash;
        this.allowUploads = allowUploads;
        this.allowModify = allowModify;
        this.expiresAt = expiresAt;
        this.versionName = versionName == null || versionName.isBlank() ? "2.0.0" : versionName;
        this.hostname = hostname == null ? "" : hostname;
        this.formsEnabled = formsEnabled;
        this.cleanUrls = cleanUrls;
        this.spaMode = spaMode;
        this.guestLinks = guestLinks == null ? Collections.emptyList() : List.copyOf(guestLinks);
        this.agentAccess = agentAccess;
        this.forwardLocalPort = forwardLocalPort;
    }

    public String shareId8() {
        String clean = id == null ? "default" : id.replaceAll("[^A-Za-z0-9]", "");
        return clean.length() <= 8 ? clean : clean.substring(0, 8);
    }

    public String ownerLabel() {
        return ownerName.isEmpty() ? "a phone" : ownerName + "'s phone";
    }

    public String ownerShort() {
        return ownerName.isEmpty() ? "the owner" : ownerName;
    }

    public boolean isExpired(long nowMillis) {
        return expiresAt != null && expiresAt > 0 && nowMillis >= expiresAt;
    }

    public static ShareDescriptor folder(String id, String name, String ownerName,
                                         String passwordSalt, String passwordHash,
                                         boolean allowUploads, boolean allowModify) {
        boolean pwOn = passwordHash != null && !passwordHash.isEmpty();
        return new ShareDescriptor(id, ShareKind.FOLDER, name, ownerName, pwOn, passwordSalt, passwordHash,
                allowUploads, allowModify, null, "2.0.0", "", false, false, false, Collections.emptyList());
    }
}
