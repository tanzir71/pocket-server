package dev.tanzir.pocketserver.functions;

import dev.tanzir.pocketserver.http.MiniJson;
import dev.tanzir.pocketserver.website.FormStore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Main-process IPC host bridge for website functions.
 * Scopes every env.DB, env.KV, env.FORMS, and env.notify call strictly to one shareId
 * and enforces per-request call caps and the 10 MB SQLite size cap.
 */
public final class FunctionHostBridge implements FunctionEngine.HostDispatcher {
    public static final int MAX_KV_VALUE_BYTES = 64 * 1024;

    public interface ScopedDb {
        long sizeBytes();
        List<Map<String, Object>> query(String sql, List<Object> bindings) throws IOException;
        int exec(String sql, List<Object> bindings) throws IOException;
        String kvGet(String key) throws IOException;
        void kvPut(String key, String value) throws IOException;
        void kvDelete(String key) throws IOException;
    }

    @FunctionalInterface
    public interface Notifier {
        void notifyOwner(String shareId, String message);
    }

    private final String shareId;
    private final ScopedDb db;
    private final FormStore formStore;
    private final Notifier notifier;
    private final long dbLimitBytes;
    private final AtomicInteger hostCallCount = new AtomicInteger();
    private final AtomicInteger notifyCount = new AtomicInteger();

    public FunctionHostBridge(String shareId, ScopedDb db, FormStore formStore, Notifier notifier) {
        this(shareId, db, formStore, notifier, FunctionIpc.DEFAULT_DB_LIMIT_BYTES);
    }

    public FunctionHostBridge(String shareId, ScopedDb db, FormStore formStore, Notifier notifier, long dbLimitBytes) {
        this.shareId = shareId;
        this.db = db;
        this.formStore = formStore;
        this.notifier = notifier;
        this.dbLimitBytes = dbLimitBytes > 0 ? dbLimitBytes : FunctionIpc.DEFAULT_DB_LIMIT_BYTES;
    }

    @Override
    public String handleCall(String hostCallJson) {
        if (hostCallCount.incrementAndGet() > FunctionIpc.MAX_HOST_CALLS_PER_REQUEST) {
            return err("Host API call limit exceeded for this request");
        }
        try {
            FunctionIpc.HostCall call = FunctionIpc.HostCall.fromJson(hostCallJson);
            return switch (call.op()) {
                case "DB_QUERY" -> handleDbQuery(call.args());
                case "DB_EXEC" -> handleDbExec(call.args());
                case "KV_GET" -> handleKvGet(call.args());
                case "KV_PUT" -> handleKvPut(call.args());
                case "KV_DELETE" -> handleKvDelete(call.args());
                case "FORMS_LIST" -> handleFormsList(call.args());
                case "NOTIFY" -> handleNotify(call.args());
                default -> err("Unknown host operation: " + call.op());
            };
        } catch (Exception e) {
            return err(e.getMessage() == null ? "Host call error" : e.getMessage());
        }
    }

    private String handleDbQuery(Map<String, Object> args) throws IOException {
        if (db == null) return err("env.DB not configured");
        String sql = MiniJson.optString(args, "sql", "").trim();
        if (sql.isEmpty()) return err("SQL statement required");
        List<Object> bindings = FunctionIpc.toList(args.get("bindings"));
        List<Map<String, Object>> rows = db.query(sql, bindings);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("rows", rows);
        return MiniJson.stringify(out);
    }

    private String handleDbExec(Map<String, Object> args) throws IOException {
        if (db == null) return err("env.DB not configured");
        if (db.sizeBytes() >= dbLimitBytes) {
            return err("Database reached its " + (dbLimitBytes / (1024 * 1024)) + " MB limit");
        }
        String sql = MiniJson.optString(args, "sql", "").trim();
        if (sql.isEmpty()) return err("SQL statement required");
        List<Object> bindings = FunctionIpc.toList(args.get("bindings"));
        int changes = db.exec(sql, bindings);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("changes", changes);
        return MiniJson.stringify(out);
    }

    private String handleKvGet(Map<String, Object> args) throws IOException {
        if (db == null) return err("env.KV not configured");
        String key = MiniJson.optString(args, "key", "");
        if (key.isEmpty() || key.length() > 256) return err("Invalid KV key");
        String val = db.kvGet(key);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("value", val);
        return MiniJson.stringify(out);
    }

    private String handleKvPut(Map<String, Object> args) throws IOException {
        if (db == null) return err("env.KV not configured");
        if (db.sizeBytes() >= dbLimitBytes) {
            return err("Storage limit reached");
        }
        String key = MiniJson.optString(args, "key", "");
        String val = MiniJson.optString(args, "value", "");
        if (key.isEmpty() || key.length() > 256) return err("Invalid KV key");
        if (val.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_KV_VALUE_BYTES) {
            return err("KV value exceeds 64 KB limit");
        }
        db.kvPut(key, val);
        return "{\"ok\":true}";
    }

    private String handleKvDelete(Map<String, Object> args) throws IOException {
        if (db == null) return err("env.KV not configured");
        String key = MiniJson.optString(args, "key", "");
        if (key.isEmpty() || key.length() > 256) return err("Invalid KV key");
        db.kvDelete(key);
        return "{\"ok\":true}";
    }

    private String handleFormsList(Map<String, Object> args) {
        if (formStore == null) return err("env.FORMS not configured");
        int limit = Math.max(1, Math.min(100, MiniJson.optInt(args, "limit", 20)));
        List<FormStore.Submission> subs = formStore.list(shareId, limit);
        List<Map<String, Object>> arr = new ArrayList<>(subs.size());
        for (FormStore.Submission s : subs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.id());
            m.put("form", s.form());
            m.put("created", s.created());
            m.put("fields", s.fields());
            m.put("read", s.read());
            arr.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("submissions", arr);
        return MiniJson.stringify(out);
    }

    private String handleNotify(Map<String, Object> args) {
        if (notifyCount.incrementAndGet() > FunctionIpc.MAX_NOTIFICATIONS_PER_REQUEST) {
            return err("Notification limit exceeded for this request");
        }
        String message = MiniJson.optString(args, "message", "").trim();
        if (message.isEmpty()) return err("Notification message required");
        if (message.length() > 240) message = message.substring(0, 240);
        if (notifier != null) {
            notifier.notifyOwner(shareId, message);
        }
        return "{\"ok\":true}";
    }

    private static String err(String msg) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", false);
        m.put("error", msg);
        return MiniJson.stringify(m);
    }
}
