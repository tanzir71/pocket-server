package dev.tanzir.pocketserver.app;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Process-wide observable runtime state shared between ServerService and UI fragments/activities.
 */
public final class ServerState {
    public enum RouteStatus {
        LIVE,
        IDLE,
        WARN,
        ERROR
    }

    public record ShareRuntime(
            String id,
            boolean running,
            String error,
            String lanUrl,
            String tailscaleUrl,
            String publicUrl
    ) {
        public String bestUrl() {
            if (publicUrl != null && !publicUrl.isBlank()) return publicUrl;
            if (tailscaleUrl != null && !tailscaleUrl.isBlank()) return tailscaleUrl;
            return lanUrl == null ? "" : lanUrl;
        }
    }

    public record Snapshot(
            boolean running,
            boolean starting,
            String globalError,
            String lanIp,
            String wifiSsid,
            String tailscaleIp,
            boolean cloudflareConnected,
            String cloudflareZone,
            String cloudflareStatus,
            String quickTunnelUrl,
            String quickTunnelShareId,
            RouteStatus wifiRouteStatus,
            String wifiRouteNote,
            RouteStatus tailscaleRouteStatus,
            String tailscaleRouteNote,
            RouteStatus internetRouteStatus,
            String internetRouteNote,
            long startedAtMs,
            int batteryLevel,
            float batteryTempC,
            boolean chargeLimitActive,
            boolean isHot,
            String recoveryLine,
            Map<String, ShareRuntime> shares
    ) {
        public static Snapshot empty() {
            return new Snapshot(
                    false, false, "", "", "", "",
                    false, "", "", "", "",
                    RouteStatus.IDLE, "",
                    RouteStatus.IDLE, "",
                    RouteStatus.IDLE, "",
                    0L, -1, 0f, false, false, "",
                    Collections.emptyMap()
            );
        }

        public int liveCount() {
            int n = 0;
            for (ShareRuntime s : shares.values()) if (s.running()) n++;
            return n;
        }

        public int errorCount() {
            int n = 0;
            for (ShareRuntime s : shares.values()) if (s.error() != null && !s.error().isBlank()) n++;
            return n;
        }
    }

    public interface Listener {
        void onStateChanged(Snapshot snapshot);
    }

    private static final ServerState INSTANCE = new ServerState();
    private volatile Snapshot current = Snapshot.empty();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private ServerState() {}

    public static ServerState get() {
        return INSTANCE;
    }

    public Snapshot snapshot() {
        return current;
    }

    public void update(Snapshot snapshot) {
        this.current = snapshot == null ? Snapshot.empty() : snapshot;
        for (Listener l : listeners) {
            l.onStateChanged(this.current);
        }
    }

    public void addListener(Listener listener) {
        if (listener == null) return;
        listeners.addIfAbsent(listener);
        listener.onStateChanged(current);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public static Snapshot withMap(
            boolean running, boolean starting, String globalError,
            String lanIp, String wifiSsid, String tailscaleIp,
            boolean cfConnected, String cfZone, String cfStatus,
            String quickUrl, String quickShareId,
            RouteStatus wifiSt, String wifiNote,
            RouteStatus tsSt, String tsNote,
            RouteStatus netSt, String netNote,
            long startedAtMs, int batteryLevel, float batteryTempC,
            boolean chargeLimitActive, boolean isHot, String recoveryLine,
            Map<String, ShareRuntime> shares
    ) {
        return new Snapshot(
                running, starting, safe(globalError),
                safe(lanIp), safe(wifiSsid), safe(tailscaleIp),
                cfConnected, safe(cfZone), safe(cfStatus),
                safe(quickUrl), safe(quickShareId),
                wifiSt, safe(wifiNote),
                tsSt, safe(tsNote),
                netSt, safe(netNote),
                startedAtMs, batteryLevel, batteryTempC,
                chargeLimitActive, isHot, safe(recoveryLine),
                Collections.unmodifiableMap(new LinkedHashMap<>(shares))
        );
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
