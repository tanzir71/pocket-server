package dev.tanzir.pocketserver.service;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.content.ContextCompat;

import dev.tanzir.pocketserver.app.ServerState;

import java.net.HttpURLConnection;
import java.net.URI;

/**
 * Monitors reachability of Wi-Fi, Tailscale, and Public routes via /_ps/health
 * and maintains per-route LED state with 2-failure hysteresis.
 */
public final class RouteMonitor {
    public static final String PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK";

    /**
     * Pure JVM-testable state machine for a single route's LED status.
     * Turns LIVE on any success; turns WARN after 2 consecutive failures; ERROR overrides for permissions.
     */
    public static final class RouteStateMachine {
        private ServerState.RouteStatus status = ServerState.RouteStatus.IDLE;
        private int consecutiveFailures = 0;
        private String reason = "";
        private long failingSinceMs = 0L;

        public synchronized void resetIdle() {
            status = ServerState.RouteStatus.IDLE;
            consecutiveFailures = 0;
            reason = "";
            failingSinceMs = 0L;
        }

        public synchronized void setError(String errorReason) {
            status = ServerState.RouteStatus.ERROR;
            reason = errorReason == null ? "" : errorReason;
        }

        public synchronized void recordSuccess() {
            status = ServerState.RouteStatus.LIVE;
            consecutiveFailures = 0;
            reason = "";
            failingSinceMs = 0L;
        }

        public synchronized void recordFailure(String failureReason, long nowMs) {
            if (status == ServerState.RouteStatus.ERROR) return;
            if (consecutiveFailures == 0) failingSinceMs = nowMs;
            consecutiveFailures++;
            if (consecutiveFailures >= 2) {
                status = ServerState.RouteStatus.WARN;
                reason = failureReason == null ? "" : failureReason;
            }
        }

        public synchronized ServerState.RouteStatus status() {
            return status;
        }

        public synchronized String reason() {
            return reason;
        }

        public synchronized boolean failingLongerThan(long thresholdMs, long nowMs) {
            return consecutiveFailures >= 2 && failingSinceMs > 0 && (nowMs - failingSinceMs) >= thresholdMs;
        }
    }

    private final RouteStateMachine wifiMachine = new RouteStateMachine();
    private final RouteStateMachine tailscaleMachine = new RouteStateMachine();
    private final RouteStateMachine internetMachine = new RouteStateMachine();

    public RouteStateMachine wifi() { return wifiMachine; }
    public RouteStateMachine tailscale() { return tailscaleMachine; }
    public RouteStateMachine internet() { return internetMachine; }

    public static boolean isLocalNetworkPermissionDenied(Context context) {
        if (Build.VERSION.SDK_INT < 37) return false;
        try {
            return ContextCompat.checkSelfPermission(context, PERMISSION_LOCAL_NETWORK)
                    != PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean probeHealth(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) return false;
        String url = (baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl) + "/_ps/health";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
            conn.setConnectTimeout(4_000);
            conn.setReadTimeout(4_000);
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(false);
            int code = conn.getResponseCode();
            return code == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public void checkAll(Context context, String lanHealthBase, String tailscaleHealthBase,
                         String publicHealthBase, boolean domainConnected) {
        long now = System.currentTimeMillis();
        if (isLocalNetworkPermissionDenied(context)) {
            wifiMachine.setError("Android is blocking visitors on this Wi-Fi. Allow Nearby devices for Pocket Server.");
        } else if (lanHealthBase == null || lanHealthBase.isBlank()) {
            wifiMachine.resetIdle();
        } else if (probeHealth(lanHealthBase)) {
            wifiMachine.recordSuccess();
        } else {
            wifiMachine.recordFailure("This Wi-Fi couldn't reach the phone.", now);
        }

        if (tailscaleHealthBase == null || tailscaleHealthBase.isBlank()) {
            tailscaleMachine.resetIdle();
        } else if (probeHealth(tailscaleHealthBase)) {
            tailscaleMachine.recordSuccess();
        } else {
            tailscaleMachine.recordFailure("Tailscale route didn't answer.", now);
        }

        if (publicHealthBase == null || publicHealthBase.isBlank()) {
            if (domainConnected) {
                internetMachine.recordSuccess();
            } else {
                internetMachine.resetIdle();
            }
        } else if (probeHealth(publicHealthBase)) {
            internetMachine.recordSuccess();
        } else {
            String msg = domainConnected
                    ? "Cloudflare can't reach the phone. Retrying."
                    : "Quick address is still starting.";
            internetMachine.recordFailure(msg, now);
        }
    }
}
