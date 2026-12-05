package dev.tanzir.pocketserver.data;

import dev.tanzir.pocketserver.http.MiniJson;
import dev.tanzir.pocketserver.http.ShareDescriptor;
import dev.tanzir.pocketserver.http.ShareKind;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

public final class ShareConfig {
    public static final String CONTENT_MODE_RELEASES = "RELEASES";
    public static final String CONTENT_MODE_LIVE = "LIVE";

    public final String id;
    public final ShareKind kind;
    public final String name;
    public final String treeUri;
    public final String folderLabel;
    public final int port;
    public final Reach reach;
    public final PublicMode publicMode;
    public final String hostname;
    public final boolean passwordOn;
    public final String passwordSecretRef;
    public final String pwHash;
    public final String pwSalt;
    public final boolean allowUploads;
    public final boolean allowModify;
    public final Long expiresAt;
    public final boolean paused;
    public final long createdAt;
    public final long passwordChangedAt;
    public final List<GuestLink> guestLinks;

    // Website-specific settings (used in M5b, stored cleanly from M3)
    public final String contentMode;
    public final boolean formsEnabled;
    public final boolean cleanUrls;
    public final boolean spaMode;
    public final int releasesToKeep;
    public final boolean internetDeploys;
    public final String deployTokenHash;
    public final String githubRepo;
    public final String githubBranch;
    public final String githubFolder;
    public final boolean githubAutoPublish;
    public final boolean hasVideoWarning;
    public final boolean agentAccess;
    public final int forwardLocalPort;

    public ShareConfig(
            String id,
            ShareKind kind,
            String name,
            String treeUri,
            String folderLabel,
            int port,
            Reach reach,
            PublicMode publicMode,
            String hostname,
            boolean passwordOn,
            String passwordSecretRef,
            String pwHash,
            String pwSalt,
            boolean allowUploads,
            boolean allowModify,
            Long expiresAt,
            boolean paused,
            long createdAt,
            long passwordChangedAt,
            List<GuestLink> guestLinks,
            String contentMode,
            boolean formsEnabled,
            boolean cleanUrls,
            boolean spaMode,
            int releasesToKeep,
            boolean internetDeploys,
            String deployTokenHash,
            String githubRepo,
            String githubBranch,
            String githubFolder,
            boolean githubAutoPublish,
            boolean hasVideoWarning
    ) {
        this(id, kind, name, treeUri, folderLabel, port, reach, publicMode, hostname,
                passwordOn, passwordSecretRef, pwHash, pwSalt, allowUploads, allowModify,
                expiresAt, paused, createdAt, passwordChangedAt, guestLinks, contentMode,
                formsEnabled, cleanUrls, spaMode, releasesToKeep, internetDeploys,
                deployTokenHash, githubRepo, githubBranch, githubFolder, githubAutoPublish,
                hasVideoWarning, false, 0);
    }

    public ShareConfig(
            String id,
            ShareKind kind,
            String name,
            String treeUri,
            String folderLabel,
            int port,
            Reach reach,
            PublicMode publicMode,
            String hostname,
            boolean passwordOn,
            String passwordSecretRef,
            String pwHash,
            String pwSalt,
            boolean allowUploads,
            boolean allowModify,
            Long expiresAt,
            boolean paused,
            long createdAt,
            long passwordChangedAt,
            List<GuestLink> guestLinks,
            String contentMode,
            boolean formsEnabled,
            boolean cleanUrls,
            boolean spaMode,
            int releasesToKeep,
            boolean internetDeploys,
            String deployTokenHash,
            String githubRepo,
            String githubBranch,
            String githubFolder,
            boolean githubAutoPublish,
            boolean hasVideoWarning,
            boolean agentAccess,
            int forwardLocalPort
    ) {
        this.id = id;
        this.kind = kind == null ? ShareKind.FOLDER : kind;
        this.name = name == null ? "" : name.trim();
        this.treeUri = treeUri == null ? "" : treeUri;
        this.folderLabel = folderLabel == null ? "" : folderLabel.trim();
        this.port = port;
        this.reach = reach == null ? Reach.LAN : reach;
        this.publicMode = publicMode == null ? PublicMode.QUICK : publicMode;
        this.hostname = normalizeHostname(hostname);
        this.passwordOn = passwordOn;
        this.passwordSecretRef = passwordSecretRef == null ? ("share_" + id + "_pw") : passwordSecretRef;
        this.pwHash = pwHash == null ? "" : pwHash;
        this.pwSalt = pwSalt == null ? "" : pwSalt;
        this.allowUploads = this.kind == ShareKind.DROPBOX || (this.kind == ShareKind.FOLDER && allowUploads);
        this.allowModify = this.kind == ShareKind.FOLDER && this.allowUploads && allowModify;
        this.expiresAt = expiresAt;
        this.paused = paused;
        this.createdAt = createdAt;
        this.passwordChangedAt = passwordChangedAt;
        this.guestLinks = guestLinks == null ? Collections.emptyList() : List.copyOf(guestLinks);
        this.contentMode = CONTENT_MODE_LIVE.equals(contentMode) ? CONTENT_MODE_LIVE : CONTENT_MODE_RELEASES;
        this.formsEnabled = formsEnabled;
        this.cleanUrls = cleanUrls;
        this.spaMode = spaMode;
        this.releasesToKeep = Math.max(3, Math.min(30, releasesToKeep <= 0 ? 10 : releasesToKeep));
        this.internetDeploys = internetDeploys;
        this.deployTokenHash = deployTokenHash == null ? "" : deployTokenHash;
        this.githubRepo = githubRepo == null ? "" : githubRepo.trim();
        this.githubBranch = githubBranch == null || githubBranch.isBlank() ? "main" : githubBranch.trim();
        this.githubFolder = githubFolder == null || githubFolder.isBlank() ? "/" : githubFolder.trim();
        this.githubAutoPublish = githubAutoPublish;
        this.hasVideoWarning = hasVideoWarning;
        this.agentAccess = agentAccess;
        this.forwardLocalPort = (forwardLocalPort >= 1024 && forwardLocalPort <= 65535) ? forwardLocalPort : 0;
    }

    public boolean isPublicDomain() {
        return reach == Reach.PUBLIC && publicMode == PublicMode.DOMAIN && !hostname.isEmpty();
    }

    public boolean isQuickTunnel() {
        return reach == Reach.PUBLIC && publicMode == PublicMode.QUICK;
    }

    public int activeGuestLinkCount(long nowMs) {
        int c = 0;
        for (GuestLink g : guestLinks) if (g.isActive(nowMs)) c++;
        return c;
    }

    public String passSummary() {
        String jobPart = switch (kind) {
            case WEBSITE -> "Website.";
            case DROPBOX -> "Upload only.";
            case FOLDER -> allowUploads ? "Browse and upload." : "Browse only.";
        };
        String reachPart = switch (reach) {
            case LAN -> "This Wi-Fi only.";
            case TAILNET -> "Your devices on Tailscale.";
            case PUBLIC -> "Open to anyone with the link.";
        };
        return jobPart + " " + reachPart;
    }

    public boolean serverEquivalent(ShareConfig other) {
        if (other == null) return false;
        return Objects.equals(id, other.id)
                && kind == other.kind
                && Objects.equals(name, other.name)
                && Objects.equals(treeUri, other.treeUri)
                && port == other.port
                && reach == other.reach
                && publicMode == other.publicMode
                && Objects.equals(hostname, other.hostname)
                && passwordOn == other.passwordOn
                && Objects.equals(pwHash, other.pwHash)
                && Objects.equals(pwSalt, other.pwSalt)
                && allowUploads == other.allowUploads
                && allowModify == other.allowModify
                && Objects.equals(expiresAt, other.expiresAt)
                && paused == other.paused
                && Objects.equals(contentMode, other.contentMode)
                && formsEnabled == other.formsEnabled
                && cleanUrls == other.cleanUrls
                && spaMode == other.spaMode
                && internetDeploys == other.internetDeploys
                && Objects.equals(deployTokenHash, other.deployTokenHash)
                && agentAccess == other.agentAccess
                && forwardLocalPort == other.forwardLocalPort
                && guestLinks.size() == other.guestLinks.size();
    }

    public ShareDescriptor toDescriptor(String ownerName, String versionName) {
        List<ShareDescriptor.GuestLinkRecord> records = new ArrayList<>(guestLinks.size());
        for (GuestLink g : guestLinks) records.add(g.toRecord());
        return new ShareDescriptor(
                id, kind, name, ownerName,
                passwordOn, pwSalt, pwHash,
                allowUploads, allowModify, expiresAt, versionName,
                hostname, formsEnabled, cleanUrls, spaMode, records,
                agentAccess, forwardLocalPort
        );
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public Map<String, Object> toMap(boolean includeSensitiveHashes) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("kind", kind.name());
        m.put("name", name);
        m.put("treeUri", treeUri);
        m.put("folderLabel", folderLabel);
        m.put("port", port);
        m.put("reach", reach.name());
        m.put("publicMode", publicMode.name());
        m.put("hostname", hostname);
        m.put("passwordOn", passwordOn);
        if (includeSensitiveHashes) {
            m.put("passwordSecretRef", passwordSecretRef);
            m.put("pwHash", pwHash);
            m.put("pwSalt", pwSalt);
        }
        m.put("allowUploads", allowUploads);
        m.put("allowModify", allowModify);
        m.put("expiresAt", expiresAt);
        m.put("paused", paused);
        m.put("createdAt", createdAt);
        m.put("passwordChangedAt", passwordChangedAt);
        List<Map<String, Object>> gList = new ArrayList<>();
        if (includeSensitiveHashes) {
            for (GuestLink g : guestLinks) gList.add(g.toMap());
        }
        m.put("guestLinks", gList);
        m.put("contentMode", contentMode);
        m.put("formsEnabled", formsEnabled);
        m.put("cleanUrls", cleanUrls);
        m.put("spaMode", spaMode);
        m.put("releasesToKeep", releasesToKeep);
        m.put("internetDeploys", internetDeploys);
        if (includeSensitiveHashes && !deployTokenHash.isEmpty()) {
            m.put("deployTokenHash", deployTokenHash);
        }
        m.put("githubRepo", githubRepo);
        m.put("githubBranch", githubBranch);
        m.put("githubFolder", githubFolder);
        m.put("githubAutoPublish", githubAutoPublish);
        m.put("hasVideoWarning", hasVideoWarning);
        m.put("agentAccess", agentAccess);
        m.put("forwardLocalPort", forwardLocalPort);
        return m;
    }

    @SuppressWarnings("unchecked")
    public static ShareConfig fromMap(Map<String, Object> m) {
        String id = MiniJson.optString(m, "id", "");
        ShareKind kind;
        try {
            kind = ShareKind.valueOf(MiniJson.optString(m, "kind", "FOLDER"));
        } catch (IllegalArgumentException e) {
            kind = ShareKind.FOLDER;
        }
        Object expObj = m.get("expiresAt");
        Long exp = expObj instanceof Number n ? n.longValue() : null;
        List<GuestLink> links = new ArrayList<>();
        Object rawLinks = m.get("guestLinks");
        if (rawLinks instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> gm) links.add(GuestLink.fromMap((Map<String, Object>) gm));
            }
        }
        return new ShareConfig(
                id,
                kind,
                MiniJson.optString(m, "name", "Share"),
                MiniJson.optString(m, "treeUri", ""),
                MiniJson.optString(m, "folderLabel", ""),
                MiniJson.optInt(m, "port", 8080),
                Reach.fromString(MiniJson.optString(m, "reach", "LAN")),
                PublicMode.fromString(MiniJson.optString(m, "publicMode", "QUICK")),
                MiniJson.optString(m, "hostname", ""),
                MiniJson.optBoolean(m, "passwordOn", kind != ShareKind.WEBSITE),
                MiniJson.optString(m, "passwordSecretRef", "share_" + id + "_pw"),
                MiniJson.optString(m, "pwHash", ""),
                MiniJson.optString(m, "pwSalt", ""),
                MiniJson.optBoolean(m, "allowUploads", kind == ShareKind.DROPBOX),
                MiniJson.optBoolean(m, "allowModify", false),
                exp,
                MiniJson.optBoolean(m, "paused", false),
                MiniJson.optLong(m, "createdAt", System.currentTimeMillis()),
                MiniJson.optLong(m, "passwordChangedAt", System.currentTimeMillis()),
                links,
                MiniJson.optString(m, "contentMode", CONTENT_MODE_RELEASES),
                MiniJson.optBoolean(m, "formsEnabled", kind == ShareKind.WEBSITE),
                MiniJson.optBoolean(m, "cleanUrls", true),
                MiniJson.optBoolean(m, "spaMode", false),
                MiniJson.optInt(m, "releasesToKeep", 10),
                MiniJson.optBoolean(m, "internetDeploys", false),
                MiniJson.optString(m, "deployTokenHash", ""),
                MiniJson.optString(m, "githubRepo", ""),
                MiniJson.optString(m, "githubBranch", "main"),
                MiniJson.optString(m, "githubFolder", "/"),
                MiniJson.optBoolean(m, "githubAutoPublish", true),
                MiniJson.optBoolean(m, "hasVideoWarning", false),
                MiniJson.optBoolean(m, "agentAccess", false),
                MiniJson.optInt(m, "forwardLocalPort", 0)
        );
    }

    public static String normalizeHostname(String value) {
        if (value == null) return "";
        String hostname = value.trim().toLowerCase(Locale.ROOT);
        if (hostname.startsWith("https://")) hostname = hostname.substring(8);
        if (hostname.startsWith("http://")) hostname = hostname.substring(7);
        int slash = hostname.indexOf('/');
        if (slash >= 0) hostname = hostname.substring(0, slash);
        while (hostname.endsWith(".")) hostname = hostname.substring(0, hostname.length() - 1);
        return hostname;
    }

    public static boolean validHostname(String hostname) {
        if (hostname == null || hostname.isBlank() || hostname.length() > 253) return false;
        if (!hostname.contains(".")) return false;
        for (String label : hostname.split("\\.")) {
            if (label.isEmpty() || label.length() > 63
                    || label.startsWith("-") || label.endsWith("-")) return false;
            if (!label.matches("[a-z0-9-]+")) return false;
        }
        return true;
    }

    public static String slugify(String name) {
        if (name == null) return "share";
        String slug = name.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.isEmpty()) return "share";
        return slug.length() > 32 ? slug.substring(0, 32) : slug;
    }

    public static final class Builder {
        public String id;
        public ShareKind kind = ShareKind.WEBSITE;
        public String name = "";
        public String treeUri = "";
        public String folderLabel = "";
        public int port = 8080;
        public Reach reach = Reach.LAN;
        public PublicMode publicMode = PublicMode.QUICK;
        public String hostname = "";
        public boolean passwordOn = false;
        public String passwordSecretRef;
        public String pwHash = "";
        public String pwSalt = "";
        public boolean allowUploads = false;
        public boolean allowModify = false;
        public Long expiresAt = null;
        public boolean paused = false;
        public long createdAt = System.currentTimeMillis();
        public long passwordChangedAt = System.currentTimeMillis();
        public List<GuestLink> guestLinks = new ArrayList<>();
        public String contentMode = CONTENT_MODE_RELEASES;
        public boolean formsEnabled = true;
        public boolean cleanUrls = true;
        public boolean spaMode = false;
        public int releasesToKeep = 10;
        public boolean internetDeploys = false;
        public String deployTokenHash = "";
        public String githubRepo = "";
        public String githubBranch = "main";
        public String githubFolder = "/";
        public boolean githubAutoPublish = true;
        public boolean hasVideoWarning = false;
        public boolean agentAccess = false;
        public int forwardLocalPort = 0;

        public Builder(String id) {
            this.id = id;
            this.passwordSecretRef = "share_" + id + "_pw";
        }

        public Builder(ShareConfig src) {
            this.id = src.id;
            this.kind = src.kind;
            this.name = src.name;
            this.treeUri = src.treeUri;
            this.folderLabel = src.folderLabel;
            this.port = src.port;
            this.reach = src.reach;
            this.publicMode = src.publicMode;
            this.hostname = src.hostname;
            this.passwordOn = src.passwordOn;
            this.passwordSecretRef = src.passwordSecretRef;
            this.pwHash = src.pwHash;
            this.pwSalt = src.pwSalt;
            this.allowUploads = src.allowUploads;
            this.allowModify = src.allowModify;
            this.expiresAt = src.expiresAt;
            this.paused = src.paused;
            this.createdAt = src.createdAt;
            this.passwordChangedAt = src.passwordChangedAt;
            this.guestLinks = new ArrayList<>(src.guestLinks);
            this.contentMode = src.contentMode;
            this.formsEnabled = src.formsEnabled;
            this.cleanUrls = src.cleanUrls;
            this.spaMode = src.spaMode;
            this.releasesToKeep = src.releasesToKeep;
            this.internetDeploys = src.internetDeploys;
            this.deployTokenHash = src.deployTokenHash;
            this.githubRepo = src.githubRepo;
            this.githubBranch = src.githubBranch;
            this.githubFolder = src.githubFolder;
            this.githubAutoPublish = src.githubAutoPublish;
            this.hasVideoWarning = src.hasVideoWarning;
            this.agentAccess = src.agentAccess;
            this.forwardLocalPort = src.forwardLocalPort;
        }

        public ShareConfig build() {
            return new ShareConfig(
                    id, kind, name, treeUri, folderLabel, port, reach, publicMode, hostname,
                    passwordOn, passwordSecretRef, pwHash, pwSalt, allowUploads, allowModify,
                    expiresAt, paused, createdAt, passwordChangedAt, guestLinks, contentMode,
                    formsEnabled, cleanUrls, spaMode, releasesToKeep, internetDeploys,
                    deployTokenHash, githubRepo, githubBranch, githubFolder, githubAutoPublish,
                    hasVideoWarning, agentAccess, forwardLocalPort
            );
        }
    }
}
