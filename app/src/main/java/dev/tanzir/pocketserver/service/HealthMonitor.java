package dev.tanzir.pocketserver.service;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;

import dev.tanzir.pocketserver.data.AppSettings;

/**
 * Monitors battery charge limit inference, battery health/cycles, and thermal status with hysteresis.
 */
public final class HealthMonitor {
    public static final int THERMAL_NONE = 0;
    public static final int THERMAL_MODERATE = 2;
    public static final int THERMAL_SEVERE = 3;
    public static final long PLATEAU_DURATION_MS = 30L * 60L * 1000L;

    public record HealthSnapshot(
            int levelPct,
            boolean plugged,
            int batteryStatus,
            int batteryHealth,
            float tempC,
            int cycleCount,
            int thermalStatus,
            boolean chargeLimitActive,
            boolean isHot
    ) {
        public String chargeSubLabel() {
            if (chargeLimitActive) return "Charging paused";
            return plugged ? "Charging" : "On battery";
        }

        public String heatLabel() {
            if (tempC > 42.0f) return "Hot";
            if (tempC >= 38.0f) return "Warm";
            return "Cool";
        }

        public String batteryHealthLabel() {
            return switch (batteryHealth) {
                case BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheating";
                case BatteryManager.BATTERY_HEALTH_COLD -> "Cold";
                case BatteryManager.BATTERY_HEALTH_DEAD -> "Dead";
                case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE,
                     BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "Failing";
                default -> "Good";
            };
        }
    }

    /**
     * Pure JVM-testable evaluator for charge-limit inference and thermal hysteresis.
     */
    public static final class Evaluator {
        private int lastPluggedLevel = -1;
        private long levelStableSinceMs = 0L;
        private boolean hot = false;
        private HealthSnapshot latest = new HealthSnapshot(-1, false, 0,
                BatteryManager.BATTERY_HEALTH_GOOD, 0f, -1, 0, false, false);

        public synchronized HealthSnapshot update(
                int levelPct,
                boolean plugged,
                int batteryStatus,
                int batteryHealth,
                float tempC,
                int cycleCount,
                int thermalStatus,
                long nowMs
        ) {
            boolean chargeLimit = false;
            if (plugged && levelPct >= 75 && levelPct <= 95) {
                if (levelPct != lastPluggedLevel) {
                    lastPluggedLevel = levelPct;
                    levelStableSinceMs = nowMs;
                }
                boolean statusPaused = (batteryStatus == BatteryManager.BATTERY_STATUS_NOT_CHARGING
                        || batteryStatus == BatteryManager.BATTERY_STATUS_FULL);
                boolean plateau = levelStableSinceMs > 0 && (nowMs - levelStableSinceMs) >= PLATEAU_DURATION_MS;
                chargeLimit = statusPaused || plateau;
            } else {
                lastPluggedLevel = -1;
                levelStableSinceMs = 0L;
            }

            if (!hot) {
                if (thermalStatus >= THERMAL_SEVERE || tempC >= 42.0f) {
                    hot = true;
                }
            } else {
                if (tempC < 40.0f && thermalStatus <= THERMAL_MODERATE) {
                    hot = false;
                }
            }

            latest = new HealthSnapshot(levelPct, plugged, batteryStatus, batteryHealth,
                    tempC, cycleCount, thermalStatus, chargeLimit, hot);
            return latest;
        }

        public synchronized HealthSnapshot latest() {
            return latest;
        }
    }

    public interface Listener {
        void onHealthChanged(HealthSnapshot snapshot, boolean newlyHot);
    }

    private final Context context;
    private final AppSettings settings;
    private final Evaluator evaluator = new Evaluator();
    private final Listener listener;
    private int currentThermalStatus = THERMAL_NONE;
    private boolean registered = false;
    private BroadcastReceiver batteryReceiver;
    private Object thermalListenerObj;

    public HealthMonitor(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.settings = new AppSettings(this.context);
        this.listener = listener;
    }

    public void start() {
        if (registered) return;
        registered = true;

        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (pm != null && Build.VERSION.SDK_INT >= 29) {
            currentThermalStatus = pm.getCurrentThermalStatus();
            PowerManager.OnThermalStatusChangedListener tl = status -> {
                currentThermalStatus = status;
                pollNow();
            };
            thermalListenerObj = tl;
            try {
                pm.addThermalStatusListener(tl);
            } catch (Exception ignored) {
            }
        }

        batteryReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (intent != null) handleBatteryIntent(intent);
            }
        };
        Intent sticky = context.registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky != null) handleBatteryIntent(sticky);
    }

    public void stop() {
        if (!registered) return;
        registered = false;
        if (batteryReceiver != null) {
            try {
                context.unregisterReceiver(batteryReceiver);
            } catch (Exception ignored) {
            }
            batteryReceiver = null;
        }
        if (thermalListenerObj != null && Build.VERSION.SDK_INT >= 29) {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                try {
                    pm.removeThermalStatusListener((PowerManager.OnThermalStatusChangedListener) thermalListenerObj);
                } catch (Exception ignored) {
                }
            }
            thermalListenerObj = null;
        }
    }

    public void pollNow() {
        Intent sticky = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky != null) handleBatteryIntent(sticky);
    }

    public HealthSnapshot snapshot() {
        return evaluator.latest();
    }

    public boolean isHot() {
        return evaluator.latest().isHot();
    }

    public boolean isPluggedIn() {
        return evaluator.latest().plugged();
    }

    private void handleBatteryIntent(Intent intent) {
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int pct = (level >= 0 && scale > 0) ? Math.round(level * 100f / scale) : -1;
        boolean plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        int health = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_GOOD);
        float tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f;
        int cycles = Build.VERSION.SDK_INT >= 34
                ? intent.getIntExtra("android.os.extra.CYCLE_COUNT", -1) : -1;

        boolean wasHot = evaluator.latest().isHot();
        long now = System.currentTimeMillis();
        HealthSnapshot snap = evaluator.update(pct, plugged, status, health, tempC, cycles, currentThermalStatus, now);
        if (snap.chargeLimitActive()) {
            settings.recordChargeLimitObserved(now);
        }
        if (listener != null) {
            listener.onHealthChanged(snap, !wasHot && snap.isHot());
        }
    }
}
