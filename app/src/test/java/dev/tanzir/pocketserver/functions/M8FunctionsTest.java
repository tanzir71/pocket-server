package dev.tanzir.pocketserver.functions;

import dev.tanzir.pocketserver.http.MiniJson;
import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.Request;
import dev.tanzir.pocketserver.http.Response;
import dev.tanzir.pocketserver.http.ShareDescriptor;
import dev.tanzir.pocketserver.http.ShareKind;
import dev.tanzir.pocketserver.website.FormStore;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.Assert.*;

public class M8FunctionsTest {
    private File tempRoot;
    private Pages pages;
    private ShareDescriptor share;

    @Before
    public void setUp() throws Exception {
        tempRoot = new File(System.getProperty("java.io.tmpdir"), "ps-m8-" + System.nanoTime());
        assertTrue(tempRoot.mkdirs());
        pages = new Pages(rel -> "<html><body>{{CODE}} {{MESSAGE}}</body></html>".getBytes(StandardCharsets.UTF_8));
        share = new ShareDescriptor("w8", ShareKind.WEBSITE, "Demo Site", "Owner",
                false, "", "", false, false, null, "2.0.0", "site.example.com", true, true, false, List.of());
    }

    @After
    public void tearDown() {
        deleteRecursive(tempRoot);
    }

    @Test
    public void functionRouterMatchesExactParamAndCatchAll() throws Exception {
        File rel = new File(tempRoot, "rel1");
        writeFile(rel, "functions/api/hello.js", "export default { fetch() {} }");
        writeFile(rel, "functions/users/[id].js", "export default { fetch() {} }");
        writeFile(rel, "functions/files/[[path]].js", "export default { fetch() {} }");

        FunctionRouter.RouteMatch exact = FunctionRouter.resolve(rel, "/api/hello");
        assertNotNull(exact);
        assertEquals("hello.js", exact.scriptFile().getName());

        FunctionRouter.RouteMatch param = FunctionRouter.resolve(rel, "/users/42");
        assertNotNull(param);
        assertEquals("42", param.params().get("id"));

        FunctionRouter.RouteMatch catchAll = FunctionRouter.resolve(rel, "/files/a/b/c.txt");
        assertNotNull(catchAll);
        assertEquals("a/b/c.txt", catchAll.params().get("path"));

        assertNull(FunctionRouter.resolve(rel, "/static/missing"));
    }

    @Test
    public void ipcRoundTripPreservesRequestAndResponse() {
        FunctionIpc.InvokeRequest req = new FunctionIpc.InvokeRequest(
                "s1", "export default {}", "POST", "/api/echo", "a=1",
                Map.of("content-type", "application/json"), Map.of("id", "7"),
                "{\"ok\":true}".getBytes(StandardCharsets.UTF_8),
                50L, 64L * 1024L * 1024L);
        FunctionIpc.InvokeRequest decoded = FunctionIpc.InvokeRequest.fromJson(req.toJson());
        assertEquals("s1", decoded.shareId());
        assertEquals("POST", decoded.method());
        assertEquals("7", decoded.params().get("id"));
        assertEquals("{\"ok\":true}", new String(decoded.body(), StandardCharsets.UTF_8));
        assertEquals(50L, decoded.cpuLimitMs());
        assertEquals(64L * 1024L * 1024L, decoded.memoryLimitBytes());

        FunctionIpc.InvokeResponse resp = new FunctionIpc.InvokeResponse(
                201, Map.of("Content-Type", "application/json"),
                "{\"created\":1}".getBytes(StandardCharsets.UTF_8), "");
        FunctionIpc.InvokeResponse decodedResp = FunctionIpc.InvokeResponse.fromJson(resp.toJson());
        assertEquals(201, decodedResp.status());
        assertEquals("{\"created\":1}", new String(decodedResp.body(), StandardCharsets.UTF_8));
        assertFalse(decodedResp.isError());
    }

    @Test
    public void hostBridgeEnforcesDbPreparedStatementsSizeCapKvFormsAndNotifyLimits() throws Exception {
        File dbFile = new File(tempRoot, "site.db");
        List<String> notifications = new ArrayList<>();
        FormStore fakeForms = new FormStore() {
            @Override public long insert(String shareId, String form, long created, Map<String, String> fields, String maskedClient, String userAgent) { return 1; }
            @Override public List<Submission> list(String shareId, int limit) {
                return List.of(new Submission(1L, shareId, "contact", 1000L, Map.of("name", "Rafi"), "1.2.3.x", "", false));
            }
            @Override public int countUnread(String shareId) { return 1; }
            @Override public void markRead(long id) {}
            @Override public void delete(long id) {}
            @Override public void deleteAllForShare(String shareId) {}
        };

        try (JdbcScopedDb db = new JdbcScopedDb(dbFile)) {
            FunctionHostBridge bridge = new FunctionHostBridge("w8", db, fakeForms,
                    (sid, msg) -> notifications.add(sid + ":" + msg));

            // env.DB exec + prepared query
            Map<String, Object> createRes = MiniJson.parseObject(bridge.handleCall(
                    new FunctionIpc.HostCall("DB_EXEC", Map.of(
                            "sql", "CREATE TABLE items(id INTEGER PRIMARY KEY, title TEXT)",
                            "bindings", List.of())).toJson()));
            assertEquals(true, createRes.get("ok"));

            MiniJson.parseObject(bridge.handleCall(
                    new FunctionIpc.HostCall("DB_EXEC", Map.of(
                            "sql", "INSERT INTO items(title) VALUES(?)",
                            "bindings", List.of("Notebook"))).toJson()));

            Map<String, Object> qRes = MiniJson.parseObject(bridge.handleCall(
                    new FunctionIpc.HostCall("DB_QUERY", Map.of(
                            "sql", "SELECT title FROM items WHERE title=?",
                            "bindings", List.of("Notebook"))).toJson()));
            assertEquals(true, qRes.get("ok"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rows = (List<Map<String, Object>>) qRes.get("rows");
            assertEquals(1, rows.size());
            assertEquals("Notebook", rows.get(0).get("title"));

            // env.KV put / get / delete
            assertEquals(true, MiniJson.parseObject(bridge.handleCall(
                    new FunctionIpc.HostCall("KV_PUT", Map.of("key", "theme", "value", "dark")).toJson())).get("ok"));
            assertEquals("dark", MiniJson.parseObject(bridge.handleCall(
                    new FunctionIpc.HostCall("KV_GET", Map.of("key", "theme")).toJson())).get("value"));
            assertEquals(true, MiniJson.parseObject(bridge.handleCall(
                    new FunctionIpc.HostCall("KV_DELETE", Map.of("key", "theme")).toJson())).get("ok"));
            assertNull(MiniJson.parseObject(bridge.handleCall(
                    new FunctionIpc.HostCall("KV_GET", Map.of("key", "theme")).toJson())).get("value"));

            // env.FORMS list
            Map<String, Object> formsRes = MiniJson.parseObject(bridge.handleCall(
                    new FunctionIpc.HostCall("FORMS_LIST", Map.of("limit", 10)).toJson()));
            assertEquals(true, formsRes.get("ok"));
            assertTrue(MiniJson.stringify(formsRes).contains("Rafi"));

            // env.notify capped at 3 per request
            for (int i = 0; i < 3; i++) {
                assertEquals(true, MiniJson.parseObject(bridge.handleCall(
                        new FunctionIpc.HostCall("NOTIFY", Map.of("message", "Ping " + i)).toJson())).get("ok"));
            }
            Map<String, Object> fourth = MiniJson.parseObject(bridge.handleCall(
                    new FunctionIpc.HostCall("NOTIFY", Map.of("message", "Too many")).toJson()));
            assertEquals(false, fourth.get("ok"));
            assertEquals(3, notifications.size());

            // 10 MB DB cap enforcement (test with small 1-byte limit)
            FunctionHostBridge cappedBridge = new FunctionHostBridge("w8", db, fakeForms, null, 1L);
            Map<String, Object> capErr = MiniJson.parseObject(cappedBridge.handleCall(
                    new FunctionIpc.HostCall("DB_EXEC", Map.of(
                            "sql", "INSERT INTO items(title) VALUES(?)",
                            "bindings", List.of("Overflow"))).toJson()));
            assertEquals(false, capErr.get("ok"));
        }
    }

    @Test
    public void executorEnforcesCpuTimeoutAndMapsWorkersResponse() throws Exception {
        File script = new File(tempRoot, "hello.js");
        writeFile(tempRoot, "hello.js", "export default { async fetch() {} }");

        // 1. Fake engine returning JSON response & calling host bridge
        FunctionEngine okEngine = (req, host) -> {
            assertEquals(50L, req.cpuLimitMs());
            assertEquals(64L * 1024L * 1024L, req.memoryLimitBytes());
            String r = host.handleCall(new FunctionIpc.HostCall("NOTIFY", Map.of("message", "Hello from fn")).toJson());
            assertTrue(r.contains("\"ok\":true"));
            return new FunctionIpc.InvokeResponse(200,
                    Map.of("Content-Type", "application/json", "X-Fn", "ok"),
                    "{\"hello\":\"world\"}".getBytes(StandardCharsets.UTF_8), "");
        };
        List<String> notes = new ArrayList<>();
        FunctionHostBridge bridge = new FunctionHostBridge("w8", null, null, (s, m) -> notes.add(m));
        FunctionExecutor exec = new FunctionExecutor(okEngine);

        Response resp = exec.invoke(script, Map.of(), req("GET", "/api/hello"), share, bridge, pages);
        assertEquals(200, resp.status);
        assertEquals("{\"hello\":\"world\"}", new String(resp.bodyBytes, StandardCharsets.UTF_8));
        assertEquals(List.of("Hello from fn"), notes);

        // 2. Fake engine hanging beyond CPU/wall timeout -> 503 cleanly
        FunctionEngine slowEngine = (req, host) -> {
            try {
                Thread.sleep(500);
            } catch (InterruptedException ignored) {
            }
            return FunctionIpc.InvokeResponse.error(500, "Late");
        };
        FunctionExecutor fastTimeoutExec = new FunctionExecutor(slowEngine, 50L, 64L * 1024L * 1024L);
        Response timeoutResp = fastTimeoutExec.invoke(script, Map.of(), req("GET", "/api/slow"), share, bridge, pages);
        assertEquals(503, timeoutResp.status);
    }

    private static Request req(String method, String target) throws Exception {
        Map<String, List<String>> hdrs = new LinkedHashMap<>();
        hdrs.put("host", List.of("site.example.com"));
        return new Request(method, target, "HTTP/1.1", hdrs, InetAddress.getByName("127.0.0.1"),
                new ByteArrayInputStream(new byte[0]), 0, false);
    }

    private static void writeFile(File root, String rel, String content) throws IOException {
        File f = new File(root, rel);
        File p = f.getParentFile();
        if (p != null && !p.exists()) assertTrue(p.mkdirs());
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.delete();
    }

    private static final class JdbcScopedDb implements FunctionHostBridge.ScopedDb, AutoCloseable {
        private final File file;
        private final Connection conn;

        JdbcScopedDb(File file) throws SQLException {
            this.file = file;
            this.conn = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS _ps_kv(k TEXT PRIMARY KEY, v TEXT NOT NULL)");
            }
        }

        @Override public long sizeBytes() { return file.exists() ? file.length() : 0L; }

        @Override
        public List<Map<String, Object>> query(String sql, List<Object> bindings) throws IOException {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < bindings.size(); i++) ps.setObject(i + 1, bindings.get(i));
                List<Map<String, Object>> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData md = rs.getMetaData();
                    int cols = md.getColumnCount();
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (int c = 1; c <= cols; c++) row.put(md.getColumnLabel(c), rs.getObject(c));
                        out.add(row);
                    }
                }
                return out;
            } catch (SQLException e) {
                throw new IOException(e.getMessage(), e);
            }
        }

        @Override
        public int exec(String sql, List<Object> bindings) throws IOException {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < bindings.size(); i++) ps.setObject(i + 1, bindings.get(i));
                return ps.executeUpdate();
            } catch (SQLException e) {
                throw new IOException(e.getMessage(), e);
            }
        }

        @Override
        public String kvGet(String key) throws IOException {
            try (PreparedStatement ps = conn.prepareStatement("SELECT v FROM _ps_kv WHERE k=?")) {
                ps.setString(1, key);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            } catch (SQLException e) {
                throw new IOException(e.getMessage(), e);
            }
        }

        @Override
        public void kvPut(String key, String value) throws IOException {
            try (PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO _ps_kv(k,v) VALUES(?,?)")) {
                ps.setString(1, key);
                ps.setString(2, value);
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new IOException(e.getMessage(), e);
            }
        }

        @Override
        public void kvDelete(String key) throws IOException {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM _ps_kv WHERE k=?")) {
                ps.setString(1, key);
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new IOException(e.getMessage(), e);
            }
        }

        @Override public void close() throws SQLException { conn.close(); }
    }
}
