package dev.tanzir.pocketserver.http;

import dev.tanzir.pocketserver.data.PasswordHasher;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.Assert.*;

public class M7ExtrasTest {
    private File tempRoot;
    private File shareDir;
    private Pages pages;

    @Before
    public void setUp() throws Exception {
        tempRoot = new File(System.getProperty("java.io.tmpdir"), "ps-m7-" + System.nanoTime());
        shareDir = new File(tempRoot, "share");
        assertTrue(shareDir.mkdirs());
        writeFile(shareDir, "notes.txt", "hello world");
        writeFile(shareDir, "sub/photo.jpg", "JPGDATA");
        writeFile(shareDir, ".uploading.pspart", "partial");

        pages = new Pages(rel -> {
            if ("signin.html".equals(rel)) return "<html><body>Sign in</body></html>".getBytes(StandardCharsets.UTF_8);
            if ("error.html".equals(rel)) return "<html><body>{{CODE}} {{MESSAGE}}</body></html>".getBytes(StandardCharsets.UTF_8);
            return null;
        });
    }

    @After
    public void tearDown() {
        deleteRecursive(tempRoot);
    }

    @Test
    public void webdavRequiresAuthAndSupportsOptionsPropfindDepth0And1AndGet() throws Exception {
        PasswordHasher.HashResult hashed = PasswordHasher.hash("cedar-4812-mint");
        ShareDescriptor share = ShareDescriptor.folder("s1", "Docs", "Owner",
                hashed.saltBase64(), hashed.hashBase64(), false, false);
        Router router = new Router(share, new FileStorage(shareDir),
                new AuthGate(share, new File(tempRoot, "sess")), pages);

        // Unauthenticated PROPFIND -> 401 with WWW-Authenticate Basic ONLY under /_ps/dav/
        Response unauth = router.route(req("PROPFIND", "/_ps/dav/", Map.of("Depth", "1"), null));
        assertEquals(401, unauth.status);
        String wwwAuth = header(unauth, "WWW-Authenticate");
        assertNotNull(wwwAuth);
        assertTrue(wwwAuth.startsWith("Basic "));

        // Confirm normal root never sends WWW-Authenticate
        Response rootUnauth = router.route(req("GET", "/", Map.of(), null));
        assertNull(header(rootUnauth, "WWW-Authenticate"));

        String basic = "Basic " + Base64.getEncoder().encodeToString("pocket:cedar-4812-mint".getBytes(StandardCharsets.UTF_8));

        // OPTIONS returns DAV: 1 and read-only Allow
        Response opts = router.route(req("OPTIONS", "/_ps/dav/", Map.of("Authorization", basic), null));
        assertEquals(200, opts.status);
        assertEquals("1", header(opts, "DAV"));
        assertEquals("OPTIONS, PROPFIND, GET, HEAD", header(opts, "Allow"));

        // PROPFIND Depth 0 -> only target itself
        Response d0 = router.route(req("PROPFIND", "/_ps/dav/", Map.of("Authorization", basic, "Depth", "0"), null));
        assertEquals(207, d0.status);
        String xml0 = bodyStr(d0);
        assertTrue(xml0.contains("<D:collection/>"));
        assertFalse(xml0.contains("notes.txt"));

        // PROPFIND Depth 1 -> target + children, skipping .pspart
        Response d1 = router.route(req("PROPFIND", "/_ps/dav/", Map.of("Authorization", basic, "Depth", "1"), null));
        assertEquals(207, d1.status);
        String xml1 = bodyStr(d1);
        assertTrue(xml1.contains("notes.txt"));
        assertTrue(xml1.contains("sub"));
        assertFalse(xml1.contains(".pspart"));

        // Depth: infinity rejected with 403
        Response dinf = router.route(req("PROPFIND", "/_ps/dav/", Map.of("Authorization", basic, "Depth", "infinity"), null));
        assertEquals(403, dinf.status);

        // GET downloads file
        Response get = router.route(req("GET", "/_ps/dav/notes.txt", Map.of("Authorization", basic), null));
        assertEquals(200, get.status);
        assertEquals("hello world", bodyStr(get));

        // PUT / MKCOL / DELETE blocked when allowUploads / allowModify are off
        assertEquals(403, router.route(req("PUT", "/_ps/dav/new.txt", Map.of("Authorization", basic), "x".getBytes())).status);
        assertEquals(403, router.route(req("MKCOL", "/_ps/dav/newdir", Map.of("Authorization", basic), null)).status);
        assertEquals(403, router.route(req("DELETE", "/_ps/dav/notes.txt", Map.of("Authorization", basic), null)).status);
    }

    @Test
    public void webdavPutMkcolDeleteMoveRespectFlags() throws Exception {
        ShareDescriptor share = ShareDescriptor.folder("s2", "Docs", "Owner", "", "", true, true);
        Router router = new Router(share, new FileStorage(shareDir),
                new AuthGate(share, new File(tempRoot, "sess2")), pages);

        // MKCOL
        assertEquals(201, router.route(req("MKCOL", "/_ps/dav/uploads", Map.of(), null)).status);
        assertTrue(new File(shareDir, "uploads").isDirectory());

        // PUT creates non-overwriting file
        assertEquals(201, router.route(req("PUT", "/_ps/dav/notes.txt", Map.of(),
                "second copy".getBytes(StandardCharsets.UTF_8))).status);
        assertTrue(new File(shareDir, "notes (2).txt").isFile());

        // MOVE renames file within same parent
        assertEquals(201, router.route(req("MOVE", "/_ps/dav/notes (2).txt",
                Map.of("Destination", "http://localhost/_ps/dav/renamed.txt"), null)).status);
        assertTrue(new File(shareDir, "renamed.txt").isFile());

        // DELETE removes file
        assertEquals(204, router.route(req("DELETE", "/_ps/dav/renamed.txt", Map.of(), null)).status);
        assertFalse(new File(shareDir, "renamed.txt").exists());
    }

    @Test
    public void llmsTxtIsBehindAuthReadOnlyAndNeverExposesPassword() throws Exception {
        String secretPw = "cedar-4812-mint";
        PasswordHasher.HashResult hashed = PasswordHasher.hash(secretPw);
        ShareDescriptor enabled = new ShareDescriptor("s3", ShareKind.FOLDER, "Archive", "Owner",
                true, hashed.saltBase64(), hashed.hashBase64(), false, false, null, "2.0.0",
                "", false, false, false, List.of(), true, 0);
        Router router = new Router(enabled, new FileStorage(shareDir),
                new AuthGate(enabled, new File(tempRoot, "sess3")), pages);

        // Without auth -> sign-in page (not llms.txt)
        Response unauth = router.route(req("GET", "/llms.txt", Map.of(), null));
        assertFalse(bodyStr(unauth).contains("/_ps/api/list"));

        // With auth -> plain text summary, never leaks password
        String basic = "Basic " + Base64.getEncoder().encodeToString(("pocket:" + secretPw).getBytes(StandardCharsets.UTF_8));
        Response ok = router.route(req("GET", "/llms.txt", Map.of("Authorization", basic), null));
        assertEquals(200, ok.status);
        String text = bodyStr(ok);
        assertTrue(text.contains("# Archive"));
        assertTrue(text.contains("/_ps/api/list"));
        assertTrue(text.contains("notes.txt"));
        assertFalse(text.contains(secretPw));
        assertFalse(text.contains(hashed.hashBase64()));
    }

    @Test
    public void localProxyForwardsToLoopbackAppBehindAuth() throws Exception {
        HttpServer backend = new HttpServer(InetAddress.getLoopbackAddress(), 0, req -> {
            String forwarded = req.header("X-Forwarded-For");
            return Response.text(200, "UPSTREAM:" + req.method + ":" + req.rawTarget + ":" + forwarded);
        });
        backend.start();
        try {
            int targetPort = backend.getLocalPort();
            ShareDescriptor proxyShare = new ShareDescriptor("s4", ShareKind.WEBSITE, "Termux App", "Owner",
                    false, "", "", false, false, null, "2.0.0", "", false, false, false, List.of(), false, targetPort);
            Router router = new Router(proxyShare, new FileStorage(shareDir),
                    new AuthGate(proxyShare, new File(tempRoot, "sess4")), pages);

            Response r = router.route(req("GET", "/api/ping?x=1", Map.of("Host", "app.example.com"), null));
            assertEquals(200, r.status);
            assertEquals("UPSTREAM:GET:/api/ping?x=1:127.0.0.1", bodyStr(r));
        } finally {
            backend.stop();
        }
    }

    private static Request req(String method, String target, Map<String, String> headers, byte[] body) throws Exception {
        Map<String, List<String>> hdrMap = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            hdrMap.put(e.getKey().toLowerCase(Locale.ROOT), List.of(e.getValue()));
        }
        byte[] data = body == null ? new byte[0] : body;
        return new Request(method, target, "HTTP/1.1", hdrMap, InetAddress.getByName("127.0.0.1"),
                new ByteArrayInputStream(data), data.length, false);
    }

    private static String header(Response r, String name) {
        for (Map.Entry<String, List<String>> e : r.headers.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) {
                return e.getValue().get(0);
            }
        }
        return null;
    }

    private static String bodyStr(Response r) throws IOException {
        if (r.bodyBytes != null) return new String(r.bodyBytes, StandardCharsets.UTF_8);
        if (r.streamWriter != null) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            r.streamWriter.writeTo(baos);
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
        return "";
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
}
