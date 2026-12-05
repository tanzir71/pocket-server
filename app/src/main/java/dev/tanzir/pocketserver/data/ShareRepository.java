package dev.tanzir.pocketserver.data;

import android.content.Context;
import androidx.core.util.AtomicFile;

import dev.tanzir.pocketserver.http.MiniJson;
import dev.tanzir.pocketserver.http.ShareKind;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Stores v2 shares in filesDir/shares.json using AtomicFile writes.
 * Works identically on Android and JVM tests.
 */
public final class ShareRepository {
    public static final int SCHEMA_VERSION = 2;

    public record StoreData(int version, String ownerName, List<ShareConfig> shares) {}

    private static final Object LOCK = new Object();
    private final File file;

    public ShareRepository(Context context) {
        this(new File(context.getApplicationContext().getFilesDir(), "shares.json"));
    }

    public ShareRepository(File file) {
        this.file = file;
    }

    public File getFile() {
        return file;
    }

    public boolean exists() {
        return file.exists() && file.length() > 0;
    }

    @SuppressWarnings("unchecked")
    public StoreData load() {
        synchronized (LOCK) {
            if (!file.exists()) {
                return new StoreData(SCHEMA_VERSION, "", Collections.emptyList());
            }
            try {
                String text = readUtf8(file);
                if (text.isBlank()) return new StoreData(SCHEMA_VERSION, "", Collections.emptyList());
                Map<String, Object> root = MiniJson.parseObject(text);
                int version = MiniJson.optInt(root, "version", SCHEMA_VERSION);
                String ownerName = MiniJson.optString(root, "ownerName", "");
                List<ShareConfig> shares = new ArrayList<>();
                Object rawShares = root.get("shares");
                if (rawShares instanceof List<?> list) {
                    for (Object o : list) {
                        if (o instanceof Map<?, ?> sm) {
                            shares.add(ShareConfig.fromMap((Map<String, Object>) sm));
                        }
                    }
                }
                return new StoreData(version, ownerName, shares);
            } catch (Exception e) {
                return new StoreData(SCHEMA_VERSION, "", Collections.emptyList());
            }
        }
    }

    public List<ShareConfig> listShares() {
        return load().shares();
    }

    public ShareConfig find(String id) {
        if (id == null) return null;
        for (ShareConfig s : listShares()) {
            if (id.equals(s.id)) return s;
        }
        return null;
    }

    public String getOwnerName() {
        return load().ownerName();
    }

    public void setOwnerName(String ownerName) {
        synchronized (LOCK) {
            StoreData data = load();
            writeAll(new StoreData(SCHEMA_VERSION, ownerName == null ? "" : ownerName.trim(), data.shares()));
        }
    }

    public void saveShare(ShareConfig share) {
        synchronized (LOCK) {
            StoreData data = load();
            List<ShareConfig> updated = new ArrayList<>(data.shares());
            boolean replaced = false;
            for (int i = 0; i < updated.size(); i++) {
                if (updated.get(i).id.equals(share.id)) {
                    updated.set(i, share);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) updated.add(share);
            validate(updated);
            writeAll(new StoreData(SCHEMA_VERSION, data.ownerName(), updated));
        }
    }

    public void deleteShare(String id, SecretStore.Backend secrets) {
        synchronized (LOCK) {
            StoreData data = load();
            List<ShareConfig> updated = new ArrayList<>(data.shares());
            ShareConfig removed = null;
            for (ShareConfig s : updated) {
                if (s.id.equals(id)) {
                    removed = s;
                    break;
                }
            }
            updated.removeIf(s -> s.id.equals(id));
            writeAll(new StoreData(SCHEMA_VERSION, data.ownerName(), updated));
            if (removed != null && secrets != null) {
                secrets.remove(removed.passwordSecretRef);
                secrets.remove(SecretStore.githubTokenKey(removed.id));
            }
        }
    }

    public void pauseAll() {
        synchronized (LOCK) {
            StoreData data = load();
            List<ShareConfig> updated = new ArrayList<>(data.shares().size());
            for (ShareConfig s : data.shares()) {
                ShareConfig.Builder b = s.toBuilder();
                b.paused = true;
                updated.add(b.build());
            }
            writeAll(new StoreData(SCHEMA_VERSION, data.ownerName(), updated));
        }
    }

    public void recordGuestLinkDownload(String shareId, String guestLinkId) {
        synchronized (LOCK) {
            StoreData data = load();
            List<ShareConfig> updated = new ArrayList<>(data.shares().size());
            boolean changed = false;
            for (ShareConfig s : data.shares()) {
                if (!s.id.equals(shareId)) {
                    updated.add(s);
                    continue;
                }
                List<GuestLink> links = new ArrayList<>(s.guestLinks.size());
                for (GuestLink g : s.guestLinks) {
                    if (g.id.equals(guestLinkId)) {
                        links.add(g.withIncrementedDownloads());
                        changed = true;
                    } else {
                        links.add(g);
                    }
                }
                ShareConfig.Builder b = s.toBuilder();
                b.guestLinks = links;
                updated.add(b.build());
            }
            if (changed) {
                writeAll(new StoreData(SCHEMA_VERSION, data.ownerName(), updated));
            }
        }
    }

    public boolean hasActiveShares() {
        for (ShareConfig s : listShares()) {
            if (!s.paused) return true;
        }
        return false;
    }

    public int nextAvailablePort() {
        Set<Integer> used = new HashSet<>();
        for (ShareConfig s : listShares()) used.add(s.port);
        for (int port = 8080; port <= 65535; port++) {
            if (port == 8090) continue; // Reserved for host-routed public website listener
            if (!used.contains(port)) return port;
        }
        return 8080;
    }

    public ShareConfig findQuickTunnelUser(String excludeShareId) {
        for (ShareConfig s : listShares()) {
            if (s.id.equals(excludeShareId)) continue;
            if (!s.paused && s.isQuickTunnel()) return s;
        }
        return null;
    }

    public static String newShareId() {
        return "s_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    public static String newGuestLinkId() {
        return "g_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    public static void validate(List<ShareConfig> shares) {
        Set<Integer> ports = new HashSet<>();
        Set<String> hostnames = new HashSet<>();
        for (ShareConfig s : shares) {
            if (s.name.isBlank()) throw new IllegalArgumentException("Every share needs a name.");
            if (s.name.length() > 60) throw new IllegalArgumentException("Share names can be up to 60 characters.");
            if (s.treeUri.isBlank() && s.kind != ShareKind.WEBSITE) {
                throw new IllegalArgumentException("Pick a folder for " + s.name + ".");
            }
            if (s.port < 1024 || s.port > 65535) {
                throw new IllegalArgumentException("Ports must be from 1024 to 65535.");
            }
            if (!ports.add(s.port)) {
                throw new IllegalArgumentException("Each share needs a different internal port.");
            }
            if (s.isPublicDomain()) {
                if (!ShareConfig.validHostname(s.hostname)) {
                    throw new IllegalArgumentException("Enter a valid domain address, such as photos.example.com.");
                }
                if (!hostnames.add(s.hostname.toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("Two shares cannot use the same domain address.");
                }
            }
            if (s.reach == Reach.PUBLIC && s.kind != ShareKind.WEBSITE && !s.passwordOn
                    && s.activeGuestLinkCount(System.currentTimeMillis()) == 0) {
                throw new IllegalArgumentException("Public folders and drop boxes need a password or a guest link.");
            }
        }
    }

    public String exportWithoutSecrets() {
        StoreData data = load();
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", SCHEMA_VERSION);
        root.put("ownerName", data.ownerName());
        List<Map<String, Object>> arr = new ArrayList<>();
        for (ShareConfig s : data.shares()) {
            arr.add(s.toMap(false));
        }
        root.put("shares", arr);
        return MiniJson.stringify(root);
    }

    public void writeAll(StoreData data) {
        synchronized (LOCK) {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("version", SCHEMA_VERSION);
            root.put("ownerName", data.ownerName() == null ? "" : data.ownerName());
            List<Map<String, Object>> arr = new ArrayList<>(data.shares().size());
            for (ShareConfig s : data.shares()) {
                arr.add(s.toMap(true));
            }
            root.put("shares", arr);
            byte[] payload = MiniJson.stringify(root).getBytes(StandardCharsets.UTF_8);
            writeAtomic(file, payload);
        }
    }

    private static void writeAtomic(File target, byte[] bytes) {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try {
            AtomicFile atomic = new AtomicFile(target);
            FileOutputStream fos = atomic.startWrite();
            try {
                fos.write(bytes);
                atomic.finishWrite(fos);
                return;
            } catch (IOException e) {
                atomic.failWrite(fos);
                throw e;
            }
        } catch (Throwable ignored) {
            // Fallback for pure JVM tests if Android Log inside AtomicFile is stubbed
        }
        try {
            File tmp = new File(parent, target.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
                fos.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    fos.write(bytes);
                    fos.getFD().sync();
                }
                tmp.delete();
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not save shares.json", e);
        }
    }

    private static String readUtf8(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) >= 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
