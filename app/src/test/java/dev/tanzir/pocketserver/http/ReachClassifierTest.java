package dev.tanzir.pocketserver.http;

import dev.tanzir.pocketserver.data.Reach;

import org.junit.Test;

import java.net.InetAddress;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ReachClassifierTest {
    @Test
    public void classifiesLoopbackTailscaleLanAndPublicPeers() throws Exception {
        assertEquals(ReachClassifier.PeerClass.LOOPBACK_TUNNEL,
                ReachClassifier.classify(InetAddress.getByName("127.0.0.1"), true));
        assertEquals(ReachClassifier.PeerClass.LOOPBACK_LOCAL,
                ReachClassifier.classify(InetAddress.getByName("127.0.0.1"), false));
        assertEquals(ReachClassifier.PeerClass.TAILNET,
                ReachClassifier.classify(InetAddress.getByName("100.84.12.7"), false));
        assertEquals(ReachClassifier.PeerClass.TAILNET,
                ReachClassifier.classify(InetAddress.getByName("fd7a:115c:a1e0::42"), false));
        assertEquals(ReachClassifier.PeerClass.LAN,
                ReachClassifier.classify(InetAddress.getByName("192.168.0.24"), false));
        assertEquals(ReachClassifier.PeerClass.LAN,
                ReachClassifier.classify(InetAddress.getByName("10.0.0.5"), false));
        assertEquals(ReachClassifier.PeerClass.LAN,
                ReachClassifier.classify(InetAddress.getByName("172.16.4.1"), false));
        assertEquals(ReachClassifier.PeerClass.LAN,
                ReachClassifier.classify(InetAddress.getByName("169.254.1.2"), false));
        assertEquals(ReachClassifier.PeerClass.LAN,
                ReachClassifier.classify(InetAddress.getByName("fe80::1"), false));
        assertEquals(ReachClassifier.PeerClass.LAN,
                ReachClassifier.classify(InetAddress.getByName("fd12:3456::1"), false));
        assertEquals(ReachClassifier.PeerClass.OTHER,
                ReachClassifier.classify(InetAddress.getByName("8.8.8.8"), false));
    }

    @Test
    public void enforcesReachMatrix() {
        // LAN allows LAN + LOOPBACK_LOCAL only
        assertTrue(ReachClassifier.isAllowed(Reach.LAN, ReachClassifier.PeerClass.LAN));
        assertTrue(ReachClassifier.isAllowed(Reach.LAN, ReachClassifier.PeerClass.LOOPBACK_LOCAL));
        assertFalse(ReachClassifier.isAllowed(Reach.LAN, ReachClassifier.PeerClass.TAILNET));
        assertFalse(ReachClassifier.isAllowed(Reach.LAN, ReachClassifier.PeerClass.LOOPBACK_TUNNEL));
        assertFalse(ReachClassifier.isAllowed(Reach.LAN, ReachClassifier.PeerClass.OTHER));

        // TAILNET adds TAILNET
        assertTrue(ReachClassifier.isAllowed(Reach.TAILNET, ReachClassifier.PeerClass.LAN));
        assertTrue(ReachClassifier.isAllowed(Reach.TAILNET, ReachClassifier.PeerClass.TAILNET));
        assertFalse(ReachClassifier.isAllowed(Reach.TAILNET, ReachClassifier.PeerClass.LOOPBACK_TUNNEL));

        // PUBLIC adds LOOPBACK_TUNNEL, still denies direct public OTHER sockets
        assertTrue(ReachClassifier.isAllowed(Reach.PUBLIC, ReachClassifier.PeerClass.LOOPBACK_TUNNEL));
        assertTrue(ReachClassifier.isAllowed(Reach.PUBLIC, ReachClassifier.PeerClass.TAILNET));
        assertFalse(ReachClassifier.isAllowed(Reach.PUBLIC, ReachClassifier.PeerClass.OTHER));
    }
}
