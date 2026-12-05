package dev.tanzir.pocketserver.service;

import dev.tanzir.pocketserver.http.MiniJson;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tracks server uptime, unclean restarts/power cuts, heartbeats, and 30-day uptime bars.
 * Uses only API 24-safe java.io APIs and works identically on Android and JVM tests.
 */
public final class UptimeLog {
    public static final String EV_START = "start";
    public static final String EV_STOP = "stop";
    public static final String EV_WIFI_DOWN = "wifi_down";
    public static final String EV_WIFI_UP = "wifi_up";
    public static final String EV_POWER_OFF = "power_off";
    public static final String EV_POWER_ON = "power_on";
    public static final String EV_GAP = "gap";

    public static final long DAY_MS = 24L * 60L * 60L * 1000L;
    private static final long POWER_CUT_WINDOW_MS = 30_000L;

    public record Event(long ts, String type, long durationMs, String cause) {}

    public record RecoveryInfo(String cause, long gapDurationMs, long recoveredAtMs) {}

    public record DayBar(long dayStartMs, double uptimePercent, boolean hasData) {}

    public record Summary(
            double overallPercent,
            List<DayBar> bars,
            Event largestGap,
            Event latestRecovery
    ) {}

    private final File logFile;
    private final File heartbeatFile;

    public UptimeLog(File filesDir) {
        this.logFile = new File(filesDir, "uptime.jsonl");
        this.heartbeatFile = new File(filesDir, "heartbeat");
    }

    public synchronized RecoveryInfo recordStart(long nowMs, long bootTimeMs) {
        List<Event> events = readAll();
        long lastBeat = readHeartbeat();
        Event lastLifecycle = findLastLifecycle(events);
        RecoveryInfo recovery = null;

        if (lastLifecycle != null && !EV_STOP.equals(lastLifecycle.type()) && lastBeat > 0 && nowMs > lastBeat) {
            long gapMs = nowMs - lastBeat;
            String cause = classifyGapCause(events, lastBeat, nowMs, bootTimeMs);
            append(new Event(nowMs, EV_GAP, gapMs, cause));
            recovery = new RecoveryInfo(cause, gapMs, nowMs);
        }

        append(new Event(nowMs, EV_START, 0, ""));
        writeHeartbeat(nowMs);
        return recovery;
    }

    public synchronized void recordCleanStop(long nowMs) {
        append(new Event(nowMs, EV_STOP, 0, ""));
        writeHeartbeat(nowMs);
    }

    public synchronized void recordBeat(long nowMs) {
        writeHeartbeat(nowMs);
    }

    public synchronized void recordEvent(String type, long nowMs) {
        append(new Event(nowMs, type, 0, ""));
    }

    /**
     * Classifies why an unclean gap happened:
     * - "a power cut" if power_off and wifi_down occurred within 30s of each other near/in the gap
     * - "a restart" if device boot time is later than the last heartbeat
     * - "Android stopping the app" otherwise
     */
    public static String classifyGapCause(List<Event> events, long lastHeartbeatMs, long nowMs, long bootTimeMs) {
        long searchStart = Math.max(0L, lastHeartbeatMs - 60_000L);
        List<Long> powerOffs = new ArrayList<>();
        List<Long> wifiDowns = new ArrayList<>();
        for (Event e : events) {
            if (e.ts() < searchStart || e.ts() > nowMs) continue;
            if (EV_POWER_OFF.equals(e.type())) powerOffs.add(e.ts());
            else if (EV_WIFI_DOWN.equals(e.type())) wifiDowns.add(e.ts());
        }
        for (long po : powerOffs) {
            for (long wd : wifiDowns) {
                if (Math.abs(po - wd) <= POWER_CUT_WINDOW_MS) {
                    return "a power cut";
                }
            }
        }
        if (bootTimeMs > lastHeartbeatMs) {
            return "a restart";
        }
        return "Android stopping the app";
    }

    public synchronized Summary computeLast30Days(long nowMs) {
        List<Event> events = readAll();
        return computeLast30Days(events, nowMs, readHeartbeat());
    }

    public static Summary computeLast30Days(List<Event> events, long nowMs, long lastHeartbeatMs) {
        long todayStart = (nowMs / DAY_MS) * DAY_MS;
        long windowStart = todayStart - 29L * DAY_MS;

        // Find first start timestamp overall
        long firstStart = Long.MAX_VALUE;
        Event largestGap = null;
        Event latestRecovery = null;
        for (Event e : events) {
            if (EV_START.equals(e.type()) && e.ts() < firstStart) firstStart = e.ts();
            if (EV_GAP.equals(e.type()) && e.ts() >= windowStart) {
                if (largestGap == null || e.durationMs() > largestGap.durationMs()) largestGap = e;
                if (latestRecovery == null || e.ts() > latestRecovery.ts()) latestRecovery = e;
            }
        }

        // Build running intervals [start, end]
        List<long[]> upIntervals = new ArrayList<>();
        long curStart = -1;
        boolean wifiUp = true;
        for (Event e : events) {
            switch (e.type()) {
                case EV_START -> {
                    if (curStart < 0 && wifiUp) curStart = e.ts();
                }
                case EV_STOP -> {
                    if (curStart >= 0) {
                        upIntervals.add(new long[]{curStart, e.ts()});
                        curStart = -1;
                    }
                }
                case EV_GAP -> {
                    long gapStart = Math.max(0, e.ts() - e.durationMs());
                    if (curStart >= 0) {
                        upIntervals.add(new long[]{curStart, Math.max(curStart, gapStart)});
                        curStart = -1;
                    }
                }
                case EV_WIFI_DOWN -> {
                    wifiUp = false;
                    if (curStart >= 0) {
                        upIntervals.add(new long[]{curStart, e.ts()});
                        curStart = -1;
                    }
                }
                case EV_WIFI_UP -> {
                    wifiUp = true;
                    if (curStart < 0) curStart = e.ts();
                }
            }
        }
        if (curStart >= 0) {
            long end = Math.max(curStart, Math.max(nowMs, lastHeartbeatMs));
            upIntervals.add(new long[]{curStart, Math.min(end, nowMs)});
        }

        List<DayBar> bars = new ArrayList<>(30);
        long totalUp = 0;
        long totalPossible = 0;
        for (int i = 0; i < 30; i++) {
            long dStart = windowStart + i * DAY_MS;
            long dEnd = Math.min(dStart + DAY_MS, nowMs);
            if (firstStart == Long.MAX_VALUE || dEnd <= firstStart) {
                bars.add(new DayBar(dStart, 100.0, false));
                continue;
            }
            long effStart = Math.max(dStart, firstStart);
            long denom = Math.max(1L, dEnd - effStart);
            long upMs = overlapMs(upIntervals, effStart, dEnd);
            double pct = Math.min(100.0, (upMs * 100.0) / denom);
            bars.add(new DayBar(dStart, pct, true));
            totalUp += upMs;
            totalPossible += denom;
        }

        double overall = totalPossible > 0 ? Math.min(100.0, (totalUp * 100.0) / totalPossible) : 100.0;
        return new Summary(overall, bars, largestGap, latestRecovery);
    }

    private static long overlapMs(List<long[]> intervals, long start, long end) {
        long sum = 0;
        for (long[] iv : intervals) {
            long s = Math.max(start, iv[0]);
            long e = Math.min(end, iv[1]);
            if (e > s) sum += (e - s);
        }
        return sum;
    }

    private static Event findLastLifecycle(List<Event> events) {
        for (int i = events.size() - 1; i >= 0; i--) {
            String t = events.get(i).type();
            if (EV_START.equals(t) || EV_STOP.equals(t)) return events.get(i);
        }
        return null;
    }

    public synchronized List<Event> readAll() {
        List<Event> out = new ArrayList<>();
        if (!logFile.exists()) return out;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(logFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                try {
                    Map<String, Object> m = MiniJson.parseObject(line);
                    out.add(new Event(
                            MiniJson.optLong(m, "ts", 0),
                            MiniJson.optString(m, "type", ""),
                            MiniJson.optLong(m, "dur", 0),
                            MiniJson.optString(m, "cause", "")
                    ));
                } catch (Exception ignored) {
                }
            }
        } catch (IOException ignored) {
        }
        return out;
    }

    private void append(Event e) {
        try {
            File parent = logFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ts", e.ts());
            m.put("type", e.type());
            if (e.durationMs() > 0) m.put("dur", e.durationMs());
            if (e.cause() != null && !e.cause().isEmpty()) m.put("cause", e.cause());
            try (FileOutputStream fos = new FileOutputStream(logFile, true)) {
                fos.write((MiniJson.stringify(m) + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
        }
    }

    private long readHeartbeat() {
        if (!heartbeatFile.exists()) return 0L;
        try (FileInputStream fis = new FileInputStream(heartbeatFile)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64];
            int n;
            while ((n = fis.read(buf)) >= 0) out.write(buf, 0, n);
            return Long.parseLong(new String(out.toByteArray(), StandardCharsets.UTF_8).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    private void writeHeartbeat(long ts) {
        try {
            File parent = heartbeatFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(heartbeatFile)) {
                fos.write(String.valueOf(ts).getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
        }
    }
}
