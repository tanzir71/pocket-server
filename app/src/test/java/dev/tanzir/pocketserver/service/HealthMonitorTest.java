package dev.tanzir.pocketserver.service;

import android.os.BatteryManager;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class HealthMonitorTest {

    @Test
    public void chargeLimitInferredFromNotChargingAndFromThirtyMinutePlateau() {
        HealthMonitor.Evaluator eval = new HealthMonitor.Evaluator();
        long t0 = 1_700_000_000_000L;

        // Plugged in at 80% and NOT_CHARGING -> true
        HealthMonitor.HealthSnapshot s1 = eval.update(
                80, true, BatteryManager.BATTERY_STATUS_NOT_CHARGING,
                BatteryManager.BATTERY_HEALTH_GOOD, 31f, -1, 0, t0);
        assertTrue(s1.chargeLimitActive());
        assertEquals("Charging paused", s1.chargeSubLabel());

        // Unplugged at 80% -> false
        HealthMonitor.HealthSnapshot s2 = eval.update(
                80, false, BatteryManager.BATTERY_STATUS_DISCHARGING,
                BatteryManager.BATTERY_HEALTH_GOOD, 31f, -1, 0, t0 + 1000);
        assertFalse(s2.chargeLimitActive());
        assertEquals("On battery", s2.chargeSubLabel());

        // Plugged in at 80% while still reporting CHARGING: false at t+0, true after 30 min plateau
        HealthMonitor.HealthSnapshot s3 = eval.update(
                80, true, BatteryManager.BATTERY_STATUS_CHARGING,
                BatteryManager.BATTERY_HEALTH_GOOD, 32f, -1, 0, t0 + 2000);
        assertFalse(s3.chargeLimitActive());
        assertEquals("Charging", s3.chargeSubLabel());

        HealthMonitor.HealthSnapshot s4 = eval.update(
                80, true, BatteryManager.BATTERY_STATUS_CHARGING,
                BatteryManager.BATTERY_HEALTH_GOOD, 32f, -1, 0,
                t0 + 2000 + HealthMonitor.PLATEAU_DURATION_MS);
        assertTrue(s4.chargeLimitActive());

        // Plugged in at 100% (outside 75..95) -> false
        HealthMonitor.HealthSnapshot s5 = eval.update(
                100, true, BatteryManager.BATTERY_STATUS_FULL,
                BatteryManager.BATTERY_HEALTH_GOOD, 31f, -1, 0, t0 + 4_000_000L);
        assertFalse(s5.chargeLimitActive());
    }

    @Test
    public void isHotUsesHysteresisAndHeatLabelsMatchSpec() {
        HealthMonitor.Evaluator eval = new HealthMonitor.Evaluator();
        long t = 1_700_000_000_000L;

        // Cool below 38
        HealthMonitor.HealthSnapshot cool = eval.update(80, true, 0, 2, 35.0f, -1, 0, t);
        assertFalse(cool.isHot());
        assertEquals("Cool", cool.heatLabel());

        // Warm 38..42 (not yet hot at 41.5)
        HealthMonitor.HealthSnapshot warm = eval.update(80, true, 0, 2, 41.5f, -1, 0, t + 1000);
        assertFalse(warm.isHot());
        assertEquals("Warm", warm.heatLabel());

        // Hot at >= 42.0
        HealthMonitor.HealthSnapshot hot = eval.update(80, true, 0, 2, 42.5f, -1, 0, t + 2000);
        assertTrue(hot.isHot());
        assertEquals("Hot", hot.heatLabel());

        // Stays hot at 40.5 due to hysteresis (<40 needed to turn off)
        HealthMonitor.HealthSnapshot stillHot = eval.update(80, true, 0, 2, 40.5f, -1, 0, t + 3000);
        assertTrue(stillHot.isHot());

        // Turns off below 40.0 when thermalStatus <= MODERATE
        HealthMonitor.HealthSnapshot cooled = eval.update(80, true, 0, 2, 39.5f, -1, HealthMonitor.THERMAL_MODERATE, t + 4000);
        assertFalse(cooled.isHot());

        // Severe thermal status turns hot on even at 37°C
        HealthMonitor.HealthSnapshot severe = eval.update(80, true, 0, 2, 37.0f, -1, HealthMonitor.THERMAL_SEVERE, t + 5000);
        assertTrue(severe.isHot());
    }
}
