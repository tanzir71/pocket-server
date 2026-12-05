package dev.tanzir.pocketserver.service;

import dev.tanzir.pocketserver.app.ServerState;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class RouteMonitorTest {
    @Test
    public void stateMachineTransitionsLiveToWarnAfterTwoFailuresAndBackToLive() {
        RouteMonitor.RouteStateMachine sm = new RouteMonitor.RouteStateMachine();
        assertEquals(ServerState.RouteStatus.IDLE, sm.status());

        // First success -> LIVE
        sm.recordSuccess();
        assertEquals(ServerState.RouteStatus.LIVE, sm.status());

        // Single failure does not flap out of LIVE
        sm.recordFailure("Cloudflare can't reach the phone. Retrying.", 1_000L);
        assertEquals(ServerState.RouteStatus.LIVE, sm.status());

        // Second consecutive failure -> WARN with reason
        sm.recordFailure("Cloudflare can't reach the phone. Retrying.", 5_000L);
        assertEquals(ServerState.RouteStatus.WARN, sm.status());
        assertEquals("Cloudflare can't reach the phone. Retrying.", sm.reason());
        assertFalse(sm.failingLongerThan(600_000L, 5_000L));
        assertTrue(sm.failingLongerThan(600_000L, 601_001L));

        // Recovery -> LIVE and clears reason
        sm.recordSuccess();
        assertEquals(ServerState.RouteStatus.LIVE, sm.status());
        assertEquals("", sm.reason());

        // Permission error overrides state
        sm.setError("Android is blocking visitors on this Wi-Fi. Allow Nearby devices for Pocket Server.");
        assertEquals(ServerState.RouteStatus.ERROR, sm.status());
    }
}
