package dev.tanzir.pocketserver.http;

import dev.tanzir.pocketserver.data.Reach;

import java.net.InetAddress;

/**
 * Classifies incoming HTTP requests by peer address + Cloudflare tunnel headers
 * and enforces per-share Reach policies.
 */
public final class ReachClassifier {
    public enum PeerClass {
        LOOPBACK_TUNNEL,
        LOOPBACK_LOCAL,
        TAILNET,
        LAN,
        OTHER
    }

    private ReachClassifier() {}

    public static PeerClass classify(Request request) {
        if (request == null) return PeerClass.OTHER;
        return classify(request.remoteAddress, request.fromCloudflare);
    }

    public static PeerClass classify(InetAddress address, boolean hasCloudflareHeaders) {
        if (address == null) return PeerClass.OTHER;
        if (address.isLoopbackAddress()) {
            return hasCloudflareHeaders ? PeerClass.LOOPBACK_TUNNEL : PeerClass.LOOPBACK_LOCAL;
        }
        if (isTailscale(address)) {
            return PeerClass.TAILNET;
        }
        if (isLan(address)) {
            return PeerClass.LAN;
        }
        return PeerClass.OTHER;
    }

    public static boolean isAllowed(Reach reach, PeerClass peer) {
        if (peer == PeerClass.OTHER) return false;
        return switch (reach == null ? Reach.LAN : reach) {
            case LAN -> peer == PeerClass.LAN || peer == PeerClass.LOOPBACK_LOCAL;
            case TAILNET -> peer == PeerClass.LAN || peer == PeerClass.LOOPBACK_LOCAL || peer == PeerClass.TAILNET;
            case PUBLIC -> peer == PeerClass.LAN || peer == PeerClass.LOOPBACK_LOCAL
                    || peer == PeerClass.TAILNET || peer == PeerClass.LOOPBACK_TUNNEL;
        };
    }

    public static boolean isTailscale(InetAddress address) {
        byte[] b = address.getAddress();
        if (b.length == 4) {
            int b0 = b[0] & 0xFF;
            int b1 = b[1] & 0xFF;
            return b0 == 100 && b1 >= 64 && b1 <= 127; // 100.64.0.0/10
        }
        if (b.length == 16) {
            return (b[0] & 0xFF) == 0xFD
                    && (b[1] & 0xFF) == 0x7A
                    && (b[2] & 0xFF) == 0x11
                    && (b[3] & 0xFF) == 0x5C
                    && (b[4] & 0xFF) == 0xA1
                    && (b[5] & 0xFF) == 0xE0; // fd7a:115c:a1e0::/48
        }
        return false;
    }

    public static boolean isLan(InetAddress address) {
        byte[] b = address.getAddress();
        if (b.length == 4) {
            int b0 = b[0] & 0xFF;
            int b1 = b[1] & 0xFF;
            if (b0 == 10) return true; // 10.0.0.0/8
            if (b0 == 172 && b1 >= 16 && b1 <= 31) return true; // 172.16.0.0/12
            if (b0 == 192 && b1 == 168) return true; // 192.168.0.0/16
            if (b0 == 169 && b1 == 254) return true; // 169.254.0.0/16 link-local
            return false;
        }
        if (b.length == 16) {
            if (isTailscale(address)) return false;
            int b0 = b[0] & 0xFF;
            int b1 = b[1] & 0xFF;
            // fe80::/10 link-local
            if (b0 == 0xFE && (b1 & 0xC0) == 0x80) return true;
            // fc00::/7 ULA outside Tailscale
            return (b0 & 0xFE) == 0xFC;
        }
        return false;
    }
}
