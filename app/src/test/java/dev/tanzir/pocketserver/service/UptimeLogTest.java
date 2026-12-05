package dev.tanzir.pocketserver.service;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class UptimeLogTest {
    private File tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ps-uptime-test-").toFile();
    }

    @After
    public void tearDown() {
        File[] files = tempDir.listFiles();
        if (files != null) for (File f : files) f.delete();
        tempDir.delete();
    }

    @Test
    public void classifiesRestartPowerCutAndAndroidKillCauses() {
        long lastBeat = 1_700_000_100_000L;
        long now = 1_700_000_200_000L;

        // 1. Restart: bootTimeMs > lastBeat
        String restart = UptimeLog.classifyGapCause(List.of(), lastBeat, now, lastBeat + 20_000L);
        assertEquals("a restart", restart);

        // 2. Power cut: power_off and wifi_down within 30s
        List<UptimeLog.Event> powerCutEvents = List.of(
                new UptimeLog.Event(lastBeat - 5_000L, UptimeLog.EV_POWER_OFF, 0, ""),
                new UptimeLog.Event(lastBeat + 10_000L, UptimeLog.EV_WIFI_DOWN, 0, "")
        );
        String powerCut = UptimeLog.classifyGapCause(powerCutEvents, lastBeat, now, lastBeat - 1_000_000L);
        assertEquals("a power cut", powerCut);

        // 3. Android stopping the app: bootTime <= lastBeat and no power_off+wifi_down pair
        String killed = UptimeLog.classifyGapCause(List.of(), lastBeat, now, lastBeat - 1_000_000L);
        assertEquals("Android stopping the app", killed);
    }

    @Test
    public void cleanStopProducesNoGapAndUncleanStartRecordsRecovery() {
        UptimeLog log = new UptimeLog(tempDir);
        long t0 = 1_700_000_000_000L;
        assertNull(log.recordStart(t0, t0 - 10_000));
        log.recordBeat(t0 + 60_000);
        log.recordCleanStop(t0 + 120_000);

        // Next start after clean stop -> no recovery gap
        assertNull(log.recordStart(t0 + 200_000, t0 - 10_000));
        log.recordBeat(t0 + 260_000);

        // Unclean kill -> next start detects gap and classifies cause
        UptimeLog.RecoveryInfo rec = log.recordStart(t0 + 500_000, t0 + 400_000);
        assertNotNull(rec);
        assertEquals("a restart", rec.cause());
        assertEquals(240_000L, rec.gapDurationMs());
    }

    @Test
    public void computesUptimePercentageAcrossSyntheticEvents() {
        long dayStart = (1_700_000_000_000L / UptimeLog.DAY_MS) * UptimeLog.DAY_MS;
        long tStart = dayStart + 0;
        long tMid = dayStart + 12L * 3600_000L;
        long tEnd = dayStart + 24L * 3600_000L;

        // Running first 12 hours, clean stop, stopped for 6 hours, running last 6 hours -> 75% up
        List<UptimeLog.Event> events = List.of(
                new UptimeLog.Event(tStart, UptimeLog.EV_START, 0, ""),
                new UptimeLog.Event(tMid, UptimeLog.EV_STOP, 0, ""),
                new UptimeLog.Event(tMid + 6L * 3600_000L, UptimeLog.EV_START, 0, "")
        );
        UptimeLog.Summary summary = UptimeLog.computeLast30Days(events, tEnd, tEnd);
        assertEquals(30, summary.bars().size());
        assertTrue("Expected ~75% uptime, got " + summary.overallPercent(),
                Math.abs(summary.overallPercent() - 75.0) < 0.5);
    }
}
