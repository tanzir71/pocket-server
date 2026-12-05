package dev.tanzir.pocketserver.http;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ring buffer of 500 activity events per share, persisted as JSON lines in
 * filesDir/activity/<shareId>.jsonl and rotated at 1 MB.
 */
public final class ActivityLog {
    public static final int MAX_EVENTS = 500;
    public static final long MAX_FILE_BYTES = 1024L * 1024L;
    private static final long OPEN_THROTTLE_MS = 60L * 60L * 1000L;

    public enum EventType {
        OPEN,
        DOWNLOAD,
        ZIP,
        UPLOAD,
        BLOCKED,
        GUEST_LINK_USED,
        RECOVERED,
        PUBLISHED,
        ROLLED_BACK,
        FORM,
        GITHUB_PULL
    }

    public record Event(
            long timestamp,
            EventType type,
            String sentence,
            String device,
            String route,
            String detail
    ) {}

    private final File logFile;
    private final Deque<Event> events = new ArrayDeque<>(MAX_EVENTS);
    private final Map<String, Long> lastOpenBySession = new ConcurrentHashMap<>();

    public ActivityLog(File activityDir, String shareId) {
        this.logFile = activityDir == null ? null : new File(activityDir, shareId + ".jsonl");
        load();
    }

    public void recordOpen(Request request, AuthGate.Session session) {
        String key = (session != null && session.tokenHash != null && !session.tokenHash.isEmpty())
                ? session.tokenHash : request.clientIp;
        long now = System.currentTimeMillis();
        Long prev = lastOpenBySession.get(key);
        if (prev != null && (now - prev) < OPEN_THROTTLE_MS) {
            return;
        }
        lastOpenBySession.put(key, now);
        record(EventType.OPEN, "Opened the share", request, "");
    }

    public void recordDownload(String filename, Request request) {
        record(EventType.DOWNLOAD, filename + " downloaded", request, filename);
    }

    public void recordZip(int fileCount, Request request) {
        String sentence = fileCount + (fileCount == 1 ? " file" : " files") + " downloaded as one zip";
        record(EventType.ZIP, sentence, request, String.valueOf(fileCount));
    }

    public void recordUpload(String filename, Request request) {
        record(EventType.UPLOAD, filename + " uploaded", request, filename);
    }

    public void recordBlocked(String maskedIp, Request request) {
        record(EventType.BLOCKED, "Wrong password 10 times. Blocked for 15 min",
                Request.deviceFromUserAgent(request == null ? null : request.header("User-Agent")),
                routeLabel(request) + " (" + maskedIp + ")", maskedIp);
    }

    public void recordGuestLinkUsed(String label, Request request) {
        String sentence = (label == null || label.isBlank())
                ? "Guest link opened"
                : "Guest link '" + label + "' opened";
        record(EventType.GUEST_LINK_USED, sentence, request, label == null ? "" : label);
    }

    public void recordRecovered(String cause) {
        String sentence = "Server back after " + (cause == null || cause.isBlank() ? "a restart" : cause);
        record(EventType.RECOVERED, sentence, "Phone", "local", cause == null ? "" : cause);
    }

    public void record(EventType type, String sentence, Request request, String detail) {
        String ua = request == null ? null : request.header("User-Agent");
        record(type, sentence, Request.deviceFromUserAgent(ua), routeLabel(request), detail);
    }

    public synchronized void record(EventType type, String sentence, String device, String route, String detail) {
        Event ev = new Event(
                System.currentTimeMillis(),
                type,
                sentence == null ? "" : sentence,
                device == null ? "Computer" : device,
                route == null ? "this Wi-Fi" : route,
                detail == null ? "" : detail
        );
        if (events.size() >= MAX_EVENTS) {
            events.removeFirst();
        }
        events.addLast(ev);
        appendToDisk(ev);
    }

    public synchronized List<Event> recent(int limit) {
        List<Event> out = new ArrayList<>();
        int count = 0;
        var it = events.descendingIterator();
        while (it.hasNext() && count < limit) {
            out.add(it.next());
            count++;
        }
        return out;
    }

    public synchronized int countToday(EventType type) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long startOfDay = cal.getTimeInMillis();
        int count = 0;
        for (Event e : events) {
            if (e.type() == type && e.timestamp() >= startOfDay) {
                count++;
            }
        }
        return count;
    }

    public synchronized void clear() {
        events.clear();
        if (logFile != null && logFile.exists()) {
            logFile.delete();
        }
    }

    public static String routeLabel(Request request) {
        if (request == null) return "this Wi-Fi";
        if (request.fromCloudflare) return "the internet";
        if (isTailscaleIp(request.remoteAddress)) return "Tailscale";
        return "this Wi-Fi";
    }

    public static boolean isTailscaleIp(InetAddress address) {
        if (address == null) return false;
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            return b0 == 100 && b1 >= 64 && b1 <= 127;
        }
        if (bytes.length == 16) {
            return (bytes[0] & 0xFF) == 0xFD
                    && (bytes[1] & 0xFF) == 0x7A
                    && (bytes[2] & 0xFF) == 0x11
                    && (bytes[3] & 0xFF) == 0x5C
                    && (bytes[4] & 0xFF) == 0xA1
                    && (bytes[5] & 0xFF) == 0xE0;
        }
        return false;
    }

    private void load() {
        if (logFile == null || !logFile.exists()) return;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(logFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                try {
                    Map<String, Object> m = MiniJson.parseObject(line);
                    EventType type = EventType.valueOf(MiniJson.optString(m, "type", "OPEN"));
                    Event ev = new Event(
                            MiniJson.optLong(m, "ts", 0),
                            type,
                            MiniJson.optString(m, "sentence", ""),
                            MiniJson.optString(m, "device", "Computer"),
                            MiniJson.optString(m, "route", "this Wi-Fi"),
                            MiniJson.optString(m, "detail", "")
                    );
                    if (events.size() >= MAX_EVENTS) events.removeFirst();
                    events.addLast(ev);
                } catch (Exception ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }

    private void appendToDisk(Event ev) {
        if (logFile == null) return;
        try {
            File parent = logFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (logFile.exists() && logFile.length() >= MAX_FILE_BYTES) {
                rewriteCompactLocked();
                return;
            }
            try (FileOutputStream fos = new FileOutputStream(logFile, true)) {
                fos.write((toJsonLine(ev) + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
        }
    }

    private void rewriteCompactLocked() throws IOException {
        File tmp = new File(logFile.getParentFile(), logFile.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            for (Event e : events) {
                fos.write((toJsonLine(e) + "\n").getBytes(StandardCharsets.UTF_8));
            }
        }
        if (!tmp.renameTo(logFile)) {
            try (FileOutputStream fos = new FileOutputStream(logFile)) {
                for (Event e : events) {
                    fos.write((toJsonLine(e) + "\n").getBytes(StandardCharsets.UTF_8));
                }
            }
            tmp.delete();
        }
    }

    private static String toJsonLine(Event ev) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ts", ev.timestamp());
        m.put("type", ev.type().name());
        m.put("sentence", ev.sentence());
        m.put("device", ev.device());
        m.put("route", ev.route());
        if (!ev.detail().isEmpty()) m.put("detail", ev.detail());
        return MiniJson.stringify(m);
    }
}
