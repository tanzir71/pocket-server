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
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class HttpServerTest {
    private static final String TEST_PASS = "K7Q4 MX2P 9TFA";
    private File tempRoot;
    private File sessionsDir;
    private HttpServer server;
    private int port;
    private byte[] sampleBytes;
    private File sampleFile;

    @Before
    public void setUp() throws Exception {
        tempRoot = Files.createTempDirectory("ps-http-test-").toFile();
        sessionsDir = Files.createTempDirectory("ps-sessions-test-").toFile();

        sampleBytes = new byte[1000];
        for (int i = 0; i < sampleBytes.length; i++) {
            sampleBytes[i] = (byte) (i % 251);
        }
        sampleFile = new File(tempRoot, "sample.bin");
        Files.write(sampleFile.toPath(), sampleBytes);

        Files.writeString(new File(tempRoot, "note.html").toPath(),
                "<html><script>alert(1)</script></html>", StandardCharsets.UTF_8);
        Files.writeString(new File(tempRoot, "pic.svg").toPath(),
                "<svg onload=\"alert(1)\"></svg>", StandardCharsets.UTF_8);
        File sub = new File(tempRoot, "sub");
        assertTrue(sub.mkdir());
        Files.writeString(new File(sub, "hello.txt").toPath(), "hello world", StandardCharsets.UTF_8);

        PasswordHasher.HashResult hashed = PasswordHasher.hash(TEST_PASS, 1000);
        ShareDescriptor share = ShareDescriptor.folder(
                "s_12345678", "Family photos", "Tanzir",
                hashed.saltBase64(), hashed.hashBase64(), false, false);
        FileStorage storage = new FileStorage(tempRoot);
        AuthGate authGate = new AuthGate(share, sessionsDir, System::currentTimeMillis, 1000);
        File assetsDir = new File("src/main/assets");
        if (!assetsDir.exists()) assetsDir = new File("app/src/main/assets");
        Pages pages = new Pages(AssetProvider.forDirectory(assetsDir));
        Router router = new Router(share, storage, authGate, pages);
        server = new HttpServer(InetAddress.getLoopbackAddress(), 0, router::route);
        server.start();
        port = server.getLocalPort();
    }

    @After
    public void tearDown() {
        if (server != null) server.stop();
        deleteDir(tempRoot);
        deleteDir(sessionsDir);
    }

    // ---- Ported utility tests from LanHttpServerTest ----

    @Test
    public void validNameRejectsTraversalAndSeparators() {
        assertFalse(ShareStorage.validName(null));
        assertFalse(ShareStorage.validName(""));
        assertFalse(ShareStorage.validName("."));
        assertFalse(ShareStorage.validName(".."));
        assertFalse(ShareStorage.validName("folder/file"));
        assertFalse(ShareStorage.validName("folder\\file"));
        assertFalse(ShareStorage.validName("bad\0name"));
        assertTrue(ShareStorage.validName("Holiday photos 2026"));
    }

    @Test
    public void queryParserDecodesUnicodeAndPreservesPlus() {
        Map<String, String> values = Request.parseQuery(
                "upload=notes%2Bideas.txt&mkdir=Family%20Photos");
        assertEquals("notes+ideas.txt", values.get("upload"));
        assertEquals("Family Photos", values.get("mkdir"));
    }

    @Test
    public void htmlEscapesUntrustedFilenames() {
        assertEquals("&lt;script&gt;&amp;&quot;&#39;", Pages.htmlEscape("<script>&\"'"));
    }

    @Test
    public void fileSizesAreReadable() {
        assertEquals("42 B", Pages.humanSize(42));
        assertEquals("1.0 KB", Pages.humanSize(1024));
        assertEquals("2.0 MB", Pages.humanSize(2L * 1024 * 1024));
    }

    // ---- Keep-alive & Connection: close ----

    @Test
    public void keepAliveHandlesTwoRequestsOnOneSocketAndHonoursClose() throws Exception {
        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setSoTimeout(5000);
            OutputStream out = sock.getOutputStream();
            InputStream in = sock.getInputStream();

            out.write(("GET /_ps/health HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            RawResponse r1 = readResponse(in);
            assertEquals(200, r1.status);
            assertEquals("keep-alive", r1.header("connection"));
            assertEquals("PocketServer/2", r1.header("server"));
            assertEquals("nosniff", r1.header("x-content-type-options"));
            assertTrue(r1.bodyString().contains("\"ok\":true"));

            out.write(("GET /_ps/health HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            RawResponse r2 = readResponse(in);
            assertEquals(200, r2.status);
            assertEquals("close", r2.header("connection"));
            assertEquals(-1, in.read());
        }
    }

    // ---- Sign-in, cookie, spaces/case insensitivity, CSP, Basic fallback ----

    @Test
    public void signInFlowAcceptsCaseAndSpaceVariantsAndSetsCookie() throws Exception {
        // Unauthenticated GET returns 200 W2 sign-in page, no WWW-Authenticate
        RawResponse unauth = sendRaw("GET / HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nConnection: close\r\n\r\n");
        assertEquals(200, unauth.status);
        assertNull(unauth.header("www-authenticate"));
        assertNotNull(unauth.header("content-security-policy"));
        assertEquals("DENY", unauth.header("x-frame-options"));
        assertTrue(unauth.bodyString().contains("Family photos"));

        // Wrong password -> 200 with error message
        String badBody = "password=WRONGPASS&next=%2F";
        RawResponse bad = sendRaw("POST /_ps/login HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: " + badBody.length()
                + "\r\nConnection: close\r\n\r\n" + badBody);
        assertEquals(200, bad.status);
        assertTrue(bad.bodyString().contains("That password doesn&#39;t match") || bad.bodyString().contains("That password doesn't match"));

        // Correct password without spaces and lowercase -> 303 + cookie
        String goodBody = "password=k7q4mx2p9tfa&next=%2Fsub%2F";
        RawResponse ok = sendRaw("POST /_ps/login HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: " + goodBody.length()
                + "\r\nConnection: close\r\n\r\n" + goodBody);
        assertEquals(303, ok.status);
        assertEquals("/sub/", ok.header("location"));
        String setCookie = ok.header("set-cookie");
        assertNotNull(setCookie);
        assertTrue(setCookie.contains("HttpOnly"));
        assertTrue(setCookie.contains("SameSite=Lax"));
        String cookiePair = setCookie.split(";")[0];

        // Cookie grants access to listing and file
        RawResponse listing = sendRaw("GET /sub/ HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookiePair + "\r\nConnection: close\r\n\r\n");
        assertEquals(200, listing.status);
        assertTrue(listing.bodyString().contains("hello.txt"));

        // Basic auth fallback works
        String basic = Base64.getEncoder().encodeToString(("anyuser:" + TEST_PASS).getBytes(StandardCharsets.UTF_8));
        RawResponse viaBasic = sendRaw("GET /sub/hello.txt HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nAuthorization: Basic " + basic + "\r\nConnection: close\r\n\r\n");
        assertEquals(200, viaBasic.status);
        assertEquals("hello world", viaBasic.bodyString());
    }

    // ---- Rate limiting ----

    @Test
    public void tenFailedSignInsBlockClientWith429() throws Exception {
        String badBody = "password=wrong&next=%2F";
        for (int i = 1; i <= 9; i++) {
            RawResponse r = sendRaw("POST /_ps/login HTTP/1.1\r\nHost: 127.0.0.1:" + port
                    + "\r\nCF-Connecting-IP: 203.0.113.55"
                    + "\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: " + badBody.length()
                    + "\r\nConnection: close\r\n\r\n" + badBody);
            assertEquals("Failure #" + i + " should be 200", 200, r.status);
        }
        RawResponse tenth = sendRaw("POST /_ps/login HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCF-Connecting-IP: 203.0.113.55"
                + "\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: " + badBody.length()
                + "\r\nConnection: close\r\n\r\n" + badBody);
        assertEquals(429, tenth.status);
        assertEquals("900", tenth.header("retry-after"));
    }

    // ---- CSRF ----

    @Test
    public void csrfTokenRequiredOnPostAndOriginChecked() throws Exception {
        String cookiePair = signInAndGetCookie();
        RawResponse page = sendRaw("GET / HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookiePair + "\r\nConnection: close\r\n\r\n");
        Matcher m = Pattern.compile("name=\"ps-csrf\" content=\"([^\"]+)\"").matcher(page.bodyString());
        assertTrue("Expected ps-csrf meta tag", m.find());
        String csrf = m.group(1);

        // Missing CSRF -> 403
        RawResponse noCsrf = sendRaw("POST /_ps/logout HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookiePair + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
        assertEquals(403, noCsrf.status);

        // Wrong Origin even with valid CSRF -> 403
        RawResponse badOrigin = sendRaw("POST /_ps/logout HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nOrigin: https://evil.example"
                + "\r\nCookie: " + cookiePair + "\r\nX-PS-CSRF: " + csrf
                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
        assertEquals(403, badOrigin.status);

        // Valid CSRF -> 303
        RawResponse ok = sendRaw("POST /_ps/logout HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookiePair + "\r\nX-PS-CSRF: " + csrf
                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
        assertEquals(303, ok.status);
    }

    // ---- Ranges, If-Range, 416, multi-range ----

    @Test
    public void rangesSupport206And416AndIfRangeAndMultiRangeFallback() throws Exception {
        String cookie = signInAndGetCookie();

        // bytes=0-99 -> 206
        RawResponse r1 = sendRaw("GET /sample.bin HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookie + "\r\nRange: bytes=0-99\r\nConnection: close\r\n\r\n");
        assertEquals(206, r1.status);
        assertEquals("bytes 0-99/1000", r1.header("content-range"));
        assertEquals("bytes", r1.header("accept-ranges"));
        assertEquals(100, r1.body.length);
        assertArrayEquals(slice(sampleBytes, 0, 100), r1.body);

        // bytes=-100 -> last 100 bytes
        RawResponse r2 = sendRaw("GET /sample.bin HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookie + "\r\nRange: bytes=-100\r\nConnection: close\r\n\r\n");
        assertEquals(206, r2.status);
        assertEquals("bytes 900-999/1000", r2.header("content-range"));
        assertArrayEquals(slice(sampleBytes, 900, 100), r2.body);

        // bytes=100- -> 100..999
        RawResponse r3 = sendRaw("GET /sample.bin HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookie + "\r\nRange: bytes=100-\r\nConnection: close\r\n\r\n");
        assertEquals(206, r3.status);
        assertEquals("bytes 100-999/1000", r3.header("content-range"));
        assertEquals(900, r3.body.length);
        assertArrayEquals(slice(sampleBytes, 100, 900), r3.body);

        // Past the end -> 416
        RawResponse r416 = sendRaw("GET /sample.bin HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookie + "\r\nRange: bytes=2000-2500\r\nConnection: close\r\n\r\n");
        assertEquals(416, r416.status);
        assertEquals("bytes */1000", r416.header("content-range"));

        // If-Range mismatch -> full 200
        RawResponse rIfRange = sendRaw("GET /sample.bin HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookie + "\r\nRange: bytes=0-99\r\nIf-Range: \"wrong-etag\"\r\nConnection: close\r\n\r\n");
        assertEquals(200, rIfRange.status);
        assertEquals(1000, rIfRange.body.length);

        // Multiple ranges -> full 200
        RawResponse rMulti = sendRaw("GET /sample.bin HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookie + "\r\nRange: bytes=0-10, 20-30\r\nConnection: close\r\n\r\n");
        assertEquals(200, rMulti.status);
        assertEquals(1000, rMulti.body.length);
    }

    // ---- Conditional requests: 304 ----

    @Test
    public void conditionalRequestsReturn304ForEtagAndLastModified() throws Exception {
        String cookie = signInAndGetCookie();
        RawResponse full = sendRaw("GET /sample.bin HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookie + "\r\nConnection: close\r\n\r\n");
        assertEquals(200, full.status);
        String etag = full.header("etag");
        String lastMod = full.header("last-modified");
        assertNotNull(etag);
        assertNotNull(lastMod);

        RawResponse rEtag = sendRaw("GET /sample.bin HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookie + "\r\nIf-None-Match: " + etag + "\r\nConnection: close\r\n\r\n");
        assertEquals(304, rEtag.status);
        assertEquals(0, rEtag.body.length);

        RawResponse rIms = sendRaw("GET /sample.bin HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookie + "\r\nIf-Modified-Since: " + lastMod + "\r\nConnection: close\r\n\r\n");
        assertEquals(304, rIms.status);
        assertEquals(0, rIms.body.length);
    }

    // ---- Path traversal ----

    @Test
    public void pathTraversalAttemptsReturn400() throws Exception {
        String[] attacks = {
                "/../secret.txt",
                "/%2e%2e/secret.txt",
                "/sub%2Fhello.txt",
                "/sub\\hello.txt",
                "/hello%00.txt"
        };
        for (String target : attacks) {
            RawResponse r = sendRaw("GET " + target + " HTTP/1.1\r\nHost: 127.0.0.1:" + port
                    + "\r\nConnection: close\r\n\r\n");
            assertEquals("Attack path " + target + " must return 400", 400, r.status);
        }
    }

    // ---- Chunked request bodies ----

    @Test
    public void chunkedRequestBodyDecodesOverRealSocket() throws Exception {
        String part1 = "password=k7q4";
        String part2 = "mx2p9tfa&next=%2F";
        String chunkedPayload = Integer.toHexString(part1.length()) + "\r\n" + part1 + "\r\n"
                + Integer.toHexString(part2.length()) + "\r\n" + part2 + "\r\n"
                + "0\r\n\r\n";
        RawResponse r = sendRaw("POST /_ps/login HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nContent-Type: application/x-www-form-urlencoded"
                + "\r\nTransfer-Encoding: chunked"
                + "\r\nConnection: close\r\n\r\n" + chunkedPayload);
        assertEquals(303, r.status);
        assertNotNull(r.header("set-cookie"));
    }

    @Test
    public void chunkedInputStreamDecodesMultipleChunksWithExtensionsAndTrailers() throws Exception {
        String raw = "5;ext=1\r\nHello\r\n7\r\n, world\r\n0\r\nX-Trailer: ok\r\n\r\n";
        ChunkedInputStream cis = new ChunkedInputStream(
                new ByteArrayInputStream(raw.getBytes(StandardCharsets.ISO_8859_1)));
        byte[] all = cis.readAllBytes();
        assertEquals("Hello, world", new String(all, StandardCharsets.UTF_8));
        assertTrue(cis.isEof());
    }

    // ---- Header limits ----

    @Test
    public void headersOver32KbReturn431AndLongUriReturns414() throws Exception {
        StringBuilder huge = new StringBuilder();
        huge.append("GET /_ps/health HTTP/1.1\r\nHost: 127.0.0.1:").append(port).append("\r\n");
        String pad = "a".repeat(1000);
        for (int i = 0; i < 36; i++) {
            huge.append("X-Pad-").append(i).append(": ").append(pad).append("\r\n");
        }
        huge.append("\r\n");
        RawResponse r431 = sendRaw(huge.toString());
        assertEquals(431, r431.status);

        String longUri = "/" + "x".repeat(9000);
        RawResponse r414 = sendRaw("GET " + longUri + " HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n\r\n");
        assertEquals(414, r414.status);
    }

    // ---- Active content as attachment in FOLDER shares ----

    @Test
    public void activeWebContentInFolderShareServedAsAttachment() throws Exception {
        String cookie = signInAndGetCookie();
        RawResponse html = sendRaw("GET /note.html HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookie + "\r\nConnection: close\r\n\r\n");
        assertEquals(200, html.status);
        String cd = html.header("content-disposition");
        assertNotNull(cd);
        assertTrue(cd.startsWith("attachment;"));

        RawResponse svg = sendRaw("GET /pic.svg HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: " + cookie + "\r\nConnection: close\r\n\r\n");
        assertEquals(200, svg.status);
        assertNotNull(svg.header("content-disposition"));
        assertTrue(svg.header("content-disposition").startsWith("attachment;"));
    }

    // ---- Helpers ----

    private String signInAndGetCookie() throws Exception {
        String body = "password=" + TEST_PASS.replace(" ", "+") + "&next=%2F";
        RawResponse ok = sendRaw("POST /_ps/login HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: " + body.length()
                + "\r\nConnection: close\r\n\r\n" + body);
        assertEquals(303, ok.status);
        return ok.header("set-cookie").split(";")[0];
    }

    private RawResponse sendRaw(String payload) throws IOException {
        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setSoTimeout(5000);
            OutputStream out = sock.getOutputStream();
            out.write(payload.getBytes(StandardCharsets.ISO_8859_1));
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
        String[] statusParts = lines[0].split(" ", 3);
        int status = Integer.parseInt(statusParts[1]);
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
        String header(String name) {
            return headers.get(name.toLowerCase());
        }

        String bodyString() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    private static byte[] slice(byte[] src, int off, int len) {
        byte[] out = new byte[len];
        System.arraycopy(src, off, out, 0, len);
        return out;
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
