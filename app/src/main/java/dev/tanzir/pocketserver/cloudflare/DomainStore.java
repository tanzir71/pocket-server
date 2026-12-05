package dev.tanzir.pocketserver.cloudflare;

import android.content.Context;

import dev.tanzir.pocketserver.CloudflareConfig;
import dev.tanzir.pocketserver.data.SecretStore;
import dev.tanzir.pocketserver.data.ShareConfig;
import dev.tanzir.pocketserver.http.MiniJson;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stores connected Cloudflare domain & tunnel metadata in filesDir/cloudflare.json.
 */
public final class DomainStore {
    public record DomainState(
            boolean connected,
            String accountId,
            String zoneId,
            String zoneName,
            String tunnelName,
            String tunnelId,
            List<String> managedHostnames
    ) {
        public static DomainState disconnected() {
            return new DomainState(false, "", "", "", "", "", Collections.emptyList());
        }
    }

    private final File file;

    public DomainStore(Context context) {
        this(new File(context.getApplicationContext().getFilesDir(), "cloudflare.json"));
    }

    public DomainStore(File file) {
        this.file = file;
    }

    @SuppressWarnings("unchecked")
    public DomainState load(Context fallbackLegacyContext) {
        if (file.exists()) {
            try {
                String raw = readUtf8(file);
                Map<String, Object> m = MiniJson.parseObject(raw);
                List<String> hosts = new ArrayList<>();
                if (m.get("managedHostnames") instanceof List<?> list) {
                    for (Object o : list) {
                        if (o instanceof String s && !s.isBlank()) hosts.add(ShareConfig.normalizeHostname(s));
                    }
                }
                return new DomainState(
                        MiniJson.optBoolean(m, "connected", false),
                        MiniJson.optString(m, "accountId", ""),
                        MiniJson.optString(m, "zoneId", ""),
                        ShareConfig.normalizeHostname(MiniJson.optString(m, "zoneName", "")),
                        MiniJson.optString(m, "tunnelName", ""),
                        MiniJson.optString(m, "tunnelId", ""),
                        hosts
                );
            } catch (Exception ignored) {
            }
        }
        if (fallbackLegacyContext != null) {
            CloudflareConfig legacy = CloudflareConfig.load(fallbackLegacyContext);
            boolean hasToken = SecretStore.contains(fallbackLegacyContext, SecretStore.CF_TUNNEL_TOKEN);
            if ((legacy.enabled || hasToken) && !legacy.zoneId.isEmpty()) {
                return new DomainState(hasToken || legacy.enabled, legacy.accountId, legacy.zoneId,
                        legacy.zoneName, legacy.tunnelName, legacy.tunnelId, legacy.managedHostnames);
            }
        }
        return DomainState.disconnected();
    }

    public void save(DomainState state) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("connected", state.connected());
        m.put("accountId", state.accountId());
        m.put("zoneId", state.zoneId());
        m.put("zoneName", state.zoneName());
        m.put("tunnelName", state.tunnelName());
        m.put("tunnelId", state.tunnelId());
        m.put("managedHostnames", state.managedHostnames());
        byte[] bytes = MiniJson.stringify(m).getBytes(StandardCharsets.UTF_8);
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(parent, file.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
                fos.getFD().sync();
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream fos = new FileOutputStream(file)) {
                    fos.write(bytes);
                    fos.getFD().sync();
                }
                tmp.delete();
            }
        } catch (IOException ignored) {
        }
    }

    public void clear() {
        if (file.exists()) file.delete();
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
