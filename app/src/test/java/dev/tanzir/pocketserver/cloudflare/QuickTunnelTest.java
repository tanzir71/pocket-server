package dev.tanzir.pocketserver.cloudflare;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public final class QuickTunnelTest {
    @Test
    public void extractsTryCloudflareUrlFromStderrLines() {
        String line1 = "2026-12-05T10:00:00Z INF +--------------------------------------------------------------------------------------------+";
        String line2 = "2026-12-05T10:00:00Z INF |  Your quick Tunnel has been created! Visit it at (it may take some time to be reachable):  |";
        String line3 = "2026-12-05T10:00:00Z INF |  https://quiet-pine-forest-8421.trycloudflare.com                                          |";
        String line4 = "2026-12-05T10:00:01Z INF Registered tunnel connection connIndex=0";

        assertNull(QuickTunnel.extractQuickUrl(line1));
        assertNull(QuickTunnel.extractQuickUrl(line2));
        assertEquals("https://quiet-pine-forest-8421.trycloudflare.com", QuickTunnel.extractQuickUrl(line3));
        assertNull(QuickTunnel.extractQuickUrl(line4));
    }
}
