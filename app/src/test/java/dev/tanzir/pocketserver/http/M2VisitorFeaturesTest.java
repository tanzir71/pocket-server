package dev.tanzir.pocketserver.http;

import dev.tanzir.pocketserver.data.PasswordHasher;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class M2VisitorFeaturesTest {
    private static final String PASS = "ABCD EFGH 2345";
    private File tempRoot;
    private File stateDir;
    private File assetsDir;
    private final List<HttpServer> servers = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        tempRoot = Files.createTempDirectory("ps-m2-root-").toFile();
        stateDir = Files.createTempDirectory("ps-m2-state-").toFile();
        assetsDir = new File("src/main/assets");
        if (!assetsDir.exists()) assetsDir = new File("app/src/main/assets");
    }

    @After
    public void tearDown() {
        for (HttpServer s : servers) s.stop();
        servers.clear();
        deleteDir(tempRoot);
        deleteDir(stateDir);
    }

    private record RunningShare(HttpServer server, Router router, int port) {}

    private RunningShare startShare(ShareDescriptor desc, File root) throws Exception {
        FileStorage storage = new FileStorage(root);
        AuthGate auth = new AuthGate(desc, new File(stateDir, "sessions"), System::currentTimeMillis, 1000);
        Pages pages = new Pages(AssetProvider.forDirectory(assetsDir));
        Router router = new Router(desc, storage, auth, pages,
                new File(stateDir, "activity"),
                new File(stateDir, "uploads.json"),
                new File(stateDir, "cache"));
        HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, router::route);
        server.start();
        servers.add(server);
        return new RunningShare(server, router, server.getLocalPort());
    }

    private ShareDescriptor folderShare(boolean allowUploads, boolean allowModify,
                                        List<ShareDescriptor.GuestLinkRecord> links) {
        PasswordHasher.HashResult h = PasswordHasher.hash(PASS, 1000);
        return new ShareDescriptor("s_m2folder", ShareKind.FOLDER, "Work", "Tanzir",
                true, h.saltBase64(), h.hashBase64(),
                allowUploads, allowModify, null, "2.0.0", "", false, false, false, links);
    }

    // ---- 1. Uploads: init, 3 patches, 409 conflict, resume across restart, uniqueName, hidden part, chunked ----

    @Test
    public void resumableUploadsSupportPatchesConflictsRestartUniqueNamesAndHiddenParts() throws Exception {
        Files.writeString(new File(tempRoot, "report.txt").toPath(), "original-do-not-overwrite", StandardCharsets.UTF_8);

        ShareDescriptor desc = folderShare(true, true, List.of());
        RunningShare run1 = startShare(desc, tempRoot);
        SessionCreds creds = signIn(run1.port);

        byte[] partA = "AAAA-chunk-1-".getBytes(StandardCharsets.UTF_8);
        byte[] partB = "BBBB-chunk-2-".getBytes(StandardCharsets.UTF_8);
        byte[] partC = "CCCC-chunk-3!".getBytes(StandardCharsets.UTF_8);
        int totalSize = partA.length + partB.length + partC.length;

        // Init upload with colliding name "report.txt"
        String initJson = "{\"path\":\"/\",\"name\":\"report.txt\",\"size\":" + totalSize + "}";
        RawResponse init = sendJson(run1.port, "POST", "/_ps/upload", creds, initJson);
        assertEquals(200, init.status);
        Map<String, Object> initObj = MiniJson.parseObject(init.bodyString());
        String uploadId = (String) initObj.get("id");
        assertNotNull(uploadId);
        assertEquals(0L, MiniJson.optLong(initObj, "offset", -1));

        // Part file must NEVER appear in listings or search
        RawResponse listResp = sendGet(run1.port, "/_ps/api/list?path=/", creds);
        assertEquals(200, listResp.status);
        assertFalse(listResp.bodyString().contains(".pspart"));
        RawResponse searchResp = sendGet(run1.port, "/_ps/api/search?q=pspart", creds);
        assertEquals(200, searchResp.status);
        assertFalse(searchResp.bodyString().contains(".pspart"));

        // Patch 1 (offset 0)
        RawResponse p1 = sendPatch(run1.port, "/_ps/upload/" + uploadId, creds, 0, partA, false);
        assertEquals(204, p1.status);
        assertEquals(String.valueOf(partA.length), p1.header("upload-offset"));

        // Offset mismatch -> 409 with true Upload-Offset
        RawResponse conflict = sendPatch(run1.port, "/_ps/upload/" + uploadId, creds, 0, partB, false);
        assertEquals(409, conflict.status);
        assertEquals(String.valueOf(partA.length), conflict.header("upload-offset"));

        // Simulate server restart mid-upload!
        run1.server.stop();
        RunningShare run2 = startShare(desc, tempRoot);

        // HEAD after restart reports exact persisted offset
        RawResponse head = sendRaw(run2.port, "HEAD /_ps/upload/" + uploadId + " HTTP/1.1\r\n"
                + "Host: 127.0.0.1:" + run2.port + "\r\nCookie: " + creds.cookie + "\r\nConnection: close\r\n\r\n");
        assertEquals(204, head.status);
        assertEquals(String.valueOf(partA.length), head.header("upload-offset"));
        assertEquals(String.valueOf(totalSize), head.header("upload-length"));

        // Patch 2 using Transfer-Encoding: chunked
        RawResponse p2 = sendPatch(run2.port, "/_ps/upload/" + uploadId, creds, partA.length, partB, true);
        assertEquals(204, p2.status);
        assertEquals(String.valueOf(partA.length + partB.length), p2.header("upload-offset"));

        // Patch 3 finishes upload and renames to unique name "report (2).txt"
        RawResponse p3 = sendPatch(run2.port, "/_ps/upload/" + uploadId, creds, partA.length + partB.length, partC, false);
        assertEquals(200, p3.status);
        Map<String, Object> doneObj = MiniJson.parseObject(p3.bodyString());
        assertTrue(MiniJson.optBoolean(doneObj, "done", false));
        assertEquals("report (2).txt", doneObj.get("name"));

        // Original file untouched; new file has exact bytes
        assertEquals("original-do-not-overwrite", Files.readString(new File(tempRoot, "report.txt").toPath()));
        assertEquals("AAAA-chunk-1-BBBB-chunk-2-CCCC-chunk-3!",
                Files.readString(new File(tempRoot, "report (2).txt").toPath()));

        // Activity log recorded UPLOAD
        List<ActivityLog.Event> events = run2.router.activityLog().recent(10);
        assertTrue(events.stream().anyMatch(e -> e.type() == ActivityLog.EventType.UPLOAD
                && e.sentence().contains("report (2).txt")));
    }

    // ---- 2. Zip round trip ----

    @Test
    public void zipReturnsExactSelectedNamesAndBytes() throws Exception {
        byte[] aBytes = "Alpha content 123".getBytes(StandardCharsets.UTF_8);
        byte[] bBytes = "Beta binary \0\1\2\3".getBytes(StandardCharsets.ISO_8859_1);
        Files.write(new File(tempRoot, "alpha.txt").toPath(), aBytes);
        Files.write(new File(tempRoot, "beta.bin").toPath(), bBytes);
        Files.writeString(new File(tempRoot, "ignored.txt").toPath(), "not selected");

        RunningShare run = startShare(folderShare(false, false, List.of()), tempRoot);
        SessionCreds creds = signIn(run.port);

        String form = "paths=%2Falpha.txt&paths=%2Fbeta.bin";
        RawResponse zipResp = sendRaw(run.port, "POST /_ps/zip HTTP/1.1\r\n"
                + "Host: 127.0.0.1:" + run.port + "\r\n"
                + "Cookie: " + creds.cookie + "\r\n"
                + "X-PS-CSRF: " + creds.csrf + "\r\n"
                + "Content-Type: application/x-www-form-urlencoded\r\n"
                + "Content-Length: " + form.length() + "\r\n"
                + "Connection: close\r\n\r\n" + form);
        assertEquals(200, zipResp.status);
        assertEquals("application/zip", zipResp.header("content-type"));

        Map<String, byte[]> extracted = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipResp.body))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                extracted.put(entry.getName(), zis.readAllBytes());
            }
        }
        assertEquals(2, extracted.size());
        assertArrayEquals(aBytes, extracted.get("alpha.txt"));
        assertArrayEquals(bBytes, extracted.get("beta.bin"));
        assertNull(extracted.get("ignored.txt"));
    }

    // ---- 3. Search, mkdir, rename, delete permission gating ----

    @Test
    public void searchAndModifyApisEnforceFlagsAndInvalidateIndex() throws Exception {
        Files.writeString(new File(tempRoot, "invoice_2026.pdf").toPath(), "pdfdata");

        // Read-only share rejects mkdir/rename/delete with 403
        RunningShare ro = startShare(folderShare(false, false, List.of()), tempRoot);
        SessionCreds roCreds = signIn(ro.port);
        assertEquals(403, sendJson(ro.port, "POST", "/_ps/api/mkdir", roCreds, "{\"path\":\"/\",\"name\":\"newdir\"}").status);
        assertEquals(403, sendJson(ro.port, "POST", "/_ps/api/rename", roCreds, "{\"path\":\"/invoice_2026.pdf\",\"name\":\"a.pdf\"}").status);
        assertEquals(403, sendJson(ro.port, "POST", "/_ps/api/delete", roCreds, "{\"paths\":[\"/invoice_2026.pdf\"]}").status);
        ro.server.stop();

        // Writable + modifiable share allows all and updates search index
        RunningShare rw = startShare(folderShare(true, true, List.of()), tempRoot);
        SessionCreds rwCreds = signIn(rw.port);

        RawResponse s1 = sendGet(rw.port, "/_ps/api/search?q=invoice", rwCreds);
        assertEquals(200, s1.status);
        assertTrue(s1.bodyString().contains("invoice_2026.pdf"));

        assertEquals(200, sendJson(rw.port, "POST", "/_ps/api/mkdir", rwCreds, "{\"path\":\"/\",\"name\":\"Receipts\"}").status);
        assertEquals(200, sendJson(rw.port, "POST", "/_ps/api/rename", rwCreds, "{\"path\":\"/invoice_2026.pdf\",\"name\":\"receipt_final.pdf\"}").status);

        RawResponse s2 = sendGet(rw.port, "/_ps/api/search?q=receipt_final", rwCreds);
        assertTrue(s2.bodyString().contains("receipt_final.pdf"));

        assertEquals(200, sendJson(rw.port, "POST", "/_ps/api/delete", rwCreds, "{\"paths\":[\"/receipt_final.pdf\"]}").status);
        assertFalse(new File(tempRoot, "receipt_final.pdf").exists());
    }

    // ---- 4. Guest links: 410 expiry, download limit, upload-only W3 ----

    @Test
    public void guestLinksEnforceExpiryDownloadLimitAndUploadOnly() throws Exception {
        Files.writeString(new File(tempRoot, "photo.jpg").toPath(), "jpeg-bytes");

        String expiredTok = "expiredToken1234567890";
        String limitedTok = "limitedToken1234567890";
        String uploadOnlyTok = "uploadOnlyTok123456789";

        List<ShareDescriptor.GuestLinkRecord> links = List.of(
                new ShareDescriptor.GuestLinkRecord("g_exp", PasswordHasher.sha256Base64Url(expiredTok),
                        "Old", System.currentTimeMillis() - 60_000, null, 0, false, false),
                new ShareDescriptor.GuestLinkRecord("g_lim", PasswordHasher.sha256Base64Url(limitedTok),
                        "OneShot", null, 1, 0, false, false),
                new ShareDescriptor.GuestLinkRecord("g_up", PasswordHasher.sha256Base64Url(uploadOnlyTok),
                        "Clients", null, null, 0, true, false)
        );
        RunningShare run = startShare(folderShare(false, false, links), tempRoot);

        // Expired -> 410
        RawResponse expResp = sendGet(run.port, "/g/" + expiredTok, null);
        assertEquals(410, expResp.status);
        assertTrue(expResp.bodyString().contains("This link has ended"));

        // Download-limited guest link -> 303 + cookie, 1st download succeeds, 2nd fails and link returns 410
        RawResponse limEntry = sendGet(run.port, "/g/" + limitedTok, null);
        assertEquals(303, limEntry.status);
        String limCookie = limEntry.header("set-cookie").split(";")[0];
        RawResponse dl1 = sendGet(run.port, "/photo.jpg", new SessionCreds(limCookie, ""));
        assertEquals(200, dl1.status);
        assertEquals("jpeg-bytes", dl1.bodyString());

        // Now download limit (1) is exhausted: re-entering returns 410 and existing cookie is rejected
        assertEquals(410, sendGet(run.port, "/g/" + limitedTok, null).status);
        RawResponse dl2 = sendGet(run.port, "/photo.jpg", new SessionCreds(limCookie, ""));
        assertFalse("Exhausted guest session must not download again", "jpeg-bytes".equals(dl2.bodyString()));

        // Upload-only guest link -> GET / shows Drop box W3, file GET returns 404, upload works
        RawResponse upEntry = sendGet(run.port, "/g/" + uploadOnlyTok, null);
        assertEquals(303, upEntry.status);
        String upCookie = upEntry.header("set-cookie").split(";")[0];
        RawResponse upHome = sendGet(run.port, "/", new SessionCreds(upCookie, ""));
        assertEquals(200, upHome.status);
        assertTrue(upHome.bodyString().contains("Drop box"));
        assertEquals(404, sendGet(run.port, "/photo.jpg", new SessionCreds(upCookie, "")).status);
        assertEquals(404, sendGet(run.port, "/_ps/api/list?path=/", new SessionCreds(upCookie, "")).status);
    }

    // ---- 5. Drop box kind ----

    @Test
    public void dropboxReturns404OnReadsAndAllowsUploads() throws Exception {
        Files.writeString(new File(tempRoot, "secret.txt").toPath(), "private");
        ShareDescriptor db = new ShareDescriptor("s_db", ShareKind.DROPBOX, "Client uploads", "Tanzir",
                false, "", "", true, false, null, "2.0.0", "", false, false, false, List.of());
        RunningShare run = startShare(db, tempRoot);

        RawResponse home = sendGet(run.port, "/", null);
        assertEquals(200, home.status);
        assertTrue(home.bodyString().contains("Send files to Tanzir"));

        assertEquals(404, sendGet(run.port, "/secret.txt", null).status);
        assertEquals(404, sendGet(run.port, "/_ps/api/list?path=/", null).status);
        assertEquals(404, sendGet(run.port, "/_ps/api/search?q=secret", null).status);
        assertEquals(404, sendGet(run.port, "/_ps/zip?path=/", null).status);

        // Extract CSRF from open dropbox page and upload a file
        String csrf = extractCsrf(home.bodyString());
        SessionCreds openCreds = new SessionCreds("", csrf);
        RawResponse init = sendJson(run.port, "POST", "/_ps/upload", openCreds,
                "{\"path\":\"/\",\"name\":\"brief.pdf\",\"size\":4}");
        assertEquals(200, init.status);
        String id = (String) MiniJson.parseObject(init.bodyString()).get("id");
        RawResponse finish = sendPatch(run.port, "/_ps/upload/" + id, openCreds, 0,
                "PDF!".getBytes(StandardCharsets.UTF_8), false);
        assertEquals(200, finish.status);
        assertEquals("PDF!", Files.readString(new File(tempRoot, "brief.pdf").toPath()));
    }

    // ---- 6. Website kind ----

    @Test
    public void websiteServesIndexCustom404AndRejectsPutWith405() throws Exception {
        Files.writeString(new File(tempRoot, "index.html").toPath(), "<h1>Portfolio</h1>");
        Files.writeString(new File(tempRoot, "404.html").toPath(), "<h1>Custom Missing</h1>");

        ShareDescriptor web = new ShareDescriptor("s_web", ShareKind.WEBSITE, "Portfolio", "Tanzir",
                false, "", "", false, false, null, "2.0.0", "work.tanziro.com", true, true, false, List.of());
        RunningShare run = startShare(web, tempRoot);

        RawResponse idx = sendGet(run.port, "/", null);
        assertEquals(200, idx.status);
        assertEquals("<h1>Portfolio</h1>", idx.bodyString());
        assertNull("Website content must not receive Pocket Server CSP", idx.header("content-security-policy"));

        RawResponse miss = sendGet(run.port, "/does-not-exist", null);
        assertEquals(404, miss.status);
        assertEquals("<h1>Custom Missing</h1>", miss.bodyString());

        RawResponse put = sendRaw(run.port, "PUT /index.html HTTP/1.1\r\nHost: 127.0.0.1:" + run.port
                + "\r\nX-PS-CSRF: open-" + web.shareId8() + "\r\nContent-Length: 2\r\nConnection: close\r\n\r\nhi");
        assertEquals(405, put.status);
    }

    // ---- Helpers ----

    private record SessionCreds(String cookie, String csrf) {}

    private SessionCreds signIn(int port) throws Exception {
        String body = "password=" + PASS.replace(" ", "+") + "&next=%2F";
        RawResponse ok = sendRaw(port, "POST /_ps/login HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: " + body.length()
                + "\r\nConnection: close\r\n\r\n" + body);
        assertEquals(303, ok.status);
        String cookie = ok.header("set-cookie").split(";")[0];
        RawResponse home = sendGet(port, "/", new SessionCreds(cookie, ""));
        return new SessionCreds(cookie, extractCsrf(home.bodyString()));
    }

    private static String extractCsrf(String html) {
        Matcher m = Pattern.compile("name=\"ps-csrf\" content=\"([^\"]+)\"").matcher(html);
        assertTrue("Expected ps-csrf meta tag", m.find());
        return m.group(1);
    }

    private RawResponse sendGet(int port, String path, SessionCreds creds) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("GET ").append(path).append(" HTTP/1.1\r\nHost: 127.0.0.1:").append(port).append("\r\n");
        if (creds != null && !creds.cookie.isEmpty()) sb.append("Cookie: ").append(creds.cookie).append("\r\n");
        sb.append("Connection: close\r\n\r\n");
        return sendRaw(port, sb.toString());
    }

    private RawResponse sendJson(int port, String method, String path, SessionCreds creds, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        sb.append(method).append(" ").append(path).append(" HTTP/1.1\r\nHost: 127.0.0.1:").append(port).append("\r\n");
        if (creds != null && !creds.cookie.isEmpty()) sb.append("Cookie: ").append(creds.cookie).append("\r\n");
        if (creds != null && !creds.csrf.isEmpty()) sb.append("X-PS-CSRF: ").append(creds.csrf).append("\r\n");
        sb.append("Content-Type: application/json\r\nContent-Length: ").append(bytes.length).append("\r\nConnection: close\r\n\r\n");
        return sendRawBytes(port, sb.toString().getBytes(StandardCharsets.ISO_8859_1), bytes);
    }

    private RawResponse sendPatch(int port, String path, SessionCreds creds, long offset, byte[] data, boolean chunked) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("PATCH ").append(path).append(" HTTP/1.1\r\nHost: 127.0.0.1:").append(port).append("\r\n");
        if (creds != null && !creds.cookie.isEmpty()) sb.append("Cookie: ").append(creds.cookie).append("\r\n");
        if (creds != null && !creds.csrf.isEmpty()) sb.append("X-PS-CSRF: ").append(creds.csrf).append("\r\n");
        sb.append("Upload-Offset: ").append(offset).append("\r\n");
        if (chunked) {
            sb.append("Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n");
            ByteArrayOutputStream framed = new ByteArrayOutputStream();
            framed.write((Integer.toHexString(data.length) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            framed.write(data);
            framed.write("\r\n0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            return sendRawBytes(port, sb.toString().getBytes(StandardCharsets.ISO_8859_1), framed.toByteArray());
        } else {
            sb.append("Content-Length: ").append(data.length).append("\r\nConnection: close\r\n\r\n");
            return sendRawBytes(port, sb.toString().getBytes(StandardCharsets.ISO_8859_1), data);
        }
    }

    private RawResponse sendRaw(int port, String payload) throws IOException {
        return sendRawBytes(port, payload.getBytes(StandardCharsets.ISO_8859_1), null);
    }

    private RawResponse sendRawBytes(int port, byte[] head, byte[] body) throws IOException {
        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setSoTimeout(5000);
            OutputStream out = sock.getOutputStream();
            out.write(head);
            if (body != null && body.length > 0) out.write(body);
            out.flush();
            return readResponse(sock.getInputStream());
        }
    }

    private static RawResponse readResponse(InputStream in) throws IOException {
        ByteArrayOutputStream headerBuf = new ByteArrayOutputStream();
        int prev3 = 0, prev2 = 0, prev1 = 0;
        while (true) {
            int b = in.read();
            if (b < 0) throw new IOException("EOF before end of headers");
            headerBuf.write(b);
            if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && b == '\n') break;
            prev3 = prev2;
            prev2 = prev1;
            prev1 = b;
        }
        String headerText = headerBuf.toString(StandardCharsets.ISO_8859_1);
        String[] lines = headerText.split("\r\n");
        int status = Integer.parseInt(lines[0].split(" ", 3)[1]);
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                headers.put(lines[i].substring(0, colon).trim().toLowerCase(),
                        lines[i].substring(colon + 1).trim());
            }
        }
        byte[] body;
        String cl = headers.get("content-length");
        String te = headers.get("transfer-encoding");
        if (status == 204 || status == 304) {
            body = new byte[0];
        } else if (te != null && te.toLowerCase().contains("chunked")) {
            body = new ChunkedInputStream(in).readAllBytes();
        } else if (cl != null) {
            int len = Integer.parseInt(cl);
            body = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(body, off, len - off);
                if (n < 0) break;
                off += n;
            }
        } else {
            body = in.readAllBytes();
        }
        return new RawResponse(status, headers, body);
    }

    private record RawResponse(int status, Map<String, String> headers, byte[] body) {
        String header(String name) { return headers.get(name.toLowerCase()); }
        String bodyString() { return new String(body, StandardCharsets.UTF_8); }
    }

    private static void deleteDir(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) deleteDir(c);
        }
        dir.delete();
    }
}
