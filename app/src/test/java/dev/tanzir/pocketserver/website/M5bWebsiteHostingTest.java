package dev.tanzir.pocketserver.website;

import dev.tanzir.pocketserver.cloudflare.CloudflareApi;
import dev.tanzir.pocketserver.http.AssetProvider;
import dev.tanzir.pocketserver.http.AuthGate;
import dev.tanzir.pocketserver.http.FileStorage;
import dev.tanzir.pocketserver.http.MiniJson;
import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.Request;
import dev.tanzir.pocketserver.http.Response;
import dev.tanzir.pocketserver.http.Router;
import dev.tanzir.pocketserver.http.ShareDescriptor;
import dev.tanzir.pocketserver.http.ShareKind;
import dev.tanzir.pocketserver.http.ShareStorage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class M5bWebsiteHostingTest {
    private File tempRoot;
    private Pages pages;

    @Before
    public void setUp() throws Exception {
        tempRoot = new File(System.getProperty("java.io.tmpdir"), "ps-m5b-" + System.nanoTime());
        assertTrue(tempRoot.mkdirs());
        pages = new Pages(relativePath -> {
            if ("error.html".equals(relativePath)) {
                return "<html><body>{{CODE}} {{MESSAGE}}</body></html>".getBytes(StandardCharsets.UTF_8);
            }
            if ("deploy.html".equals(relativePath)) {
                return "<html><body>{{SITE_NAME}} deploys until {{SESSION_UNTIL}}</body></html>".getBytes(StandardCharsets.UTF_8);
            }
            return null;
        });
    }

    @After
    public void tearDown() {
        deleteRecursive(tempRoot);
    }

    // ---- 1. Host routing ----
    @Test
    public void hostRoutingDispatchesByHostAndReturns404ForUnknown() throws Exception {
        HostRoutedListener listener = new HostRoutedListener(0, pages);
        listener.registerHost("site-a.example.com", req -> Response.text(200, "ALPHA"));
        listener.registerHost("site-b.example.com", req -> Response.text(200, "BETA"));

        Response rA = listener.dispatch(req("GET", "/", Map.of("Host", "site-a.example.com"), null));
        assertEquals(200, rA.status);
        assertEquals("ALPHA", bodyStr(rA));

        Response rB = listener.dispatch(req("GET", "/", Map.of("Host", "SITE-B.EXAMPLE.COM:8090"), null));
        assertEquals(200, rB.status);
        assertEquals("BETA", bodyStr(rB));

        Response rUnknown = listener.dispatch(req("GET", "/", Map.of("Host", "unknown.example.com"), null));
        assertEquals(404, rUnknown.status);
    }

    // ---- 2. Clean URLs & nearest 404 ----
    @Test
    public void cleanUrlsRedirectsFolderIndexAndNearest404() throws Exception {
        File site = new File(tempRoot, "clean");
        writeFile(site, "index.html", "<h1>Home</h1>");
        writeFile(site, "about.html", "<h1>About</h1>");
        writeFile(site, "blog/index.html", "<h1>Blog</h1>");
        writeFile(site, "blog/404.html", "<h1>Blog Missing</h1>");
        writeFile(site, "404.html", "<h1>Root Missing</h1>");

        ShareDescriptor share = websiteShare("w1", "Portfolio", false, true, false, true);
        WebsiteHandler handler = new WebsiteHandler(null, true);
        FileStorage storage = new FileStorage(site);

        // /about -> serves about.html with 200
        Response about = handler.handleLive(req("GET", "/about", Map.of(), null), share, storage, pages);
        assertEquals(200, about.status);
        assertEquals("<h1>About</h1>", bodyStr(about));

        // /about.html -> 308 to /about
        Response aboutHtml = handler.handleLive(req("GET", "/about.html", Map.of(), null), share, storage, pages);
        assertEquals(308, aboutHtml.status);
        assertEquals("/about", header(aboutHtml, "Location"));

        // /blog (no trailing slash) -> 308 to /blog/
        Response blogNoSlash = handler.handleLive(req("GET", "/blog", Map.of(), null), share, storage, pages);
        assertEquals(308, blogNoSlash.status);
        assertEquals("/blog/", header(blogNoSlash, "Location"));

        // /blog/ -> 200 blog/index.html
        Response blogSlash = handler.handleLive(req("GET", "/blog/", Map.of(), null), share, storage, pages);
        assertEquals(200, blogSlash.status);
        assertEquals("<h1>Blog</h1>", bodyStr(blogSlash));

        // Nearest 404: /blog/deep/missing -> blog/404.html
        Response blog404 = handler.handleLive(req("GET", "/blog/deep/missing", Map.of(), null), share, storage, pages);
        assertEquals(404, blog404.status);
        assertEquals("<h1>Blog Missing</h1>", bodyStr(blog404));

        // Root 404: /nope -> 404.html
        Response root404 = handler.handleLive(req("GET", "/nope", Map.of(), null), share, storage, pages);
        assertEquals(404, root404.status);
        assertEquals("<h1>Root Missing</h1>", bodyStr(root404));
    }

    // ---- 3. SPA fallback ----
    @Test
    public void spaFallbackOnAndOff() throws Exception {
        File site = new File(tempRoot, "spa");
        writeFile(site, "index.html", "<div id=app>SPA</div>");
        FileStorage storage = new FileStorage(site);
        WebsiteHandler handler = new WebsiteHandler(null, true);

        ShareDescriptor spaOff = websiteShare("w2", "App", false, true, false, true);
        assertEquals(404, handler.handleLive(req("GET", "/users/42", Map.of(), null), spaOff, storage, pages).status);

        ShareDescriptor spaOn = websiteShare("w2", "App", false, true, true, true);
        Response rRoute = handler.handleLive(req("GET", "/users/42", Map.of(), null), spaOn, storage, pages);
        assertEquals(200, rRoute.status);
        assertEquals("<div id=app>SPA</div>", bodyStr(rRoute));

        // Missing file WITH extension still returns 404 even in SPA mode
        Response rAsset = handler.handleLive(req("GET", "/missing.png", Map.of(), null), spaOn, storage, pages);
        assertEquals(404, rAsset.status);
    }

    // ---- 4. _redirects and _headers ----
    @Test
    public void siteRulesParsingMatchingLimitsAndSkippingBadLines() throws Exception {
        String headers = "/assets/*\n"
                + "  X-Custom: one\n"
                + "  X-Frame-Options: DENY\n"
                + "bad-path-no-slash\n"
                + "  InvalidHeaderNoColon\n";
        String redirects = "/old /new 301\n"
                + "/blog/:year/:slug /posts/:year-:slug 302\n"
                + "/docs/* /guide/:splat 308\n"
                + "/app-rewrite /index.html 200\n"
                + "bad-redirect-line\n"
                + "/bad-code /x 999\n";

        SiteRules rules = SiteRules.parse(headers, redirects);
        assertEquals(1, rules.headerRules.size());
        assertEquals(4, rules.redirectRules.size());
        assertTrue("Expected parse errors recorded", rules.parseErrors.size() >= 3);

        SiteRules.RedirectMatch m1 = rules.matchRedirect("/old");
        assertNotNull(m1);
        assertEquals(301, m1.status());
        assertEquals("/new", m1.target());

        SiteRules.RedirectMatch m2 = rules.matchRedirect("/blog/2026/hello");
        assertNotNull(m2);
        assertEquals(302, m2.status());
        assertEquals("/posts/2026-hello", m2.target());

        SiteRules.RedirectMatch m3 = rules.matchRedirect("/docs/a/b/c");
        assertNotNull(m3);
        assertEquals(308, m3.status());
        assertEquals("/guide/a/b/c", m3.target());

        Map<String, String> hdrs = rules.matchHeaders("/assets/logo.png");
        assertEquals("one", hdrs.get("X-Custom"));
        assertEquals("DENY", hdrs.get("X-Frame-Options"));

        // Verify limits: 100 header rules, 2000 static, 100 dynamic
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 120; i++) many.append("/p").append(i).append("\n  X-Test: 1\n");
        StringBuilder manyRedir = new StringBuilder();
        for (int i = 0; i < 2005; i++) manyRedir.append("/s").append(i).append(" /t").append(i).append(" 301\n");
        for (int i = 0; i < 105; i++) manyRedir.append("/d").append(i).append("/* /x/:splat 302\n");
        SiteRules limited = SiteRules.parse(many.toString(), manyRedir.toString());
        assertEquals(100, limited.headerRules.size());
        assertEquals(2100, limited.redirectRules.size());
        assertFalse(limited.parseErrors.isEmpty());
    }

    // ---- 5. Precompressed selection ----
    @Test
    public void precompressedSelectionPrefersBrOverGzipAndSetsVary() throws Exception {
        File site = new File(tempRoot, "precomp");
        writeFile(site, "app.js", "console.log('raw');");
        writeFile(site, "app.js.gz", "GZIP_BYTES");
        writeFile(site, "app.js.br", "BROTLI_BYTES");

        ShareDescriptor share = websiteShare("w3", "Site", false, true, false, true);
        WebsiteHandler handler = new WebsiteHandler(null, true);
        FileStorage storage = new FileStorage(site);

        Response br = handler.handleLive(
                req("GET", "/app.js", Map.of("Accept-Encoding", "gzip, deflate, br"), null), share, storage, pages);
        assertEquals(200, br.status);
        assertEquals("br", header(br, "Content-Encoding"));
        assertEquals("Accept-Encoding", header(br, "Vary"));
        assertEquals("BROTLI_BYTES", bodyStr(br));

        Response gz = handler.handleLive(
                req("GET", "/app.js", Map.of("Accept-Encoding", "gzip"), null), share, storage, pages);
        assertEquals(200, gz.status);
        assertEquals("gzip", header(gz, "Content-Encoding"));
        assertEquals("Accept-Encoding", header(gz, "Vary"));
        assertEquals("GZIP_BYTES", bodyStr(gz));

        Response raw = handler.handleLive(
                req("GET", "/app.js", Map.of(), null), share, storage, pages);
        assertEquals(200, raw.status);
        assertNull(header(raw, "Content-Encoding"));
        assertEquals("Accept-Encoding", header(raw, "Vary"));
        assertEquals("console.log('raw');", bodyStr(raw));
    }

    // ---- 6. Cache headers ----
    @Test
    public void cacheHeadersPerAssetTypeAndPasswordProtection() throws Exception {
        File site = new File(tempRoot, "cache");
        writeFile(site, "index.html", "<h1>Hi</h1>");
        writeFile(site, "app.3f9a1c2e.js", "/* hashed */");
        writeFile(site, "logo.png", "PNGDATA");

        WebsiteHandler handler = new WebsiteHandler(null, true);
        FileStorage storage = new FileStorage(site);

        ShareDescriptor pub = websiteShare("w4", "Pub", false, true, false, true);
        Response html = handler.handleLive(req("GET", "/", Map.of(), null), pub, storage, pages);
        assertEquals("public, max-age=60, stale-while-revalidate=86400, stale-if-error=86400",
                header(html, "Cache-Control"));
        assertFalse(header(html, "Cache-Control").contains("s-maxage"));
        assertFalse(header(html, "Cache-Control").contains("must-revalidate"));

        Response hashed = handler.handleLive(req("GET", "/app.3f9a1c2e.js", Map.of(), null), pub, storage, pages);
        assertEquals("public, max-age=31536000, immutable", header(hashed, "Cache-Control"));

        Response other = handler.handleLive(req("GET", "/logo.png", Map.of(), null), pub, storage, pages);
        assertEquals("public, max-age=86400, stale-while-revalidate=604800", header(other, "Cache-Control"));

        // Password-protected website share
        ShareDescriptor priv = websiteShare("w5", "Priv", true, true, false, true);
        Response privResp = handler.handleLive(req("GET", "/", Map.of(), null), priv, storage, pages);
        assertEquals("private, no-store", header(privResp, "Cache-Control"));
        assertEquals("noindex", header(privResp, "X-Robots-Tag"));
    }

    // ---- 7. Releases: create, publish, rollback, atomic crash, retention ----
    @Test
    public void releasesLifecycleAtomicCrashAndRetention() throws Exception {
        ReleaseManager rm = new ReleaseManager(new File(tempRoot, "sites"), "site1");

        ReleaseManager.ReleaseMeta r1 = rm.importZip(zipOf(Map.of("index.html", "v1")), "browser", "r1");
        assertEquals(1, r1.n());
        rm.publish(1, 3);
        assertEquals(1, rm.loadManifest().live());

        ReleaseManager.ReleaseMeta r2 = rm.importZip(zipOf(Map.of("index.html", "v2", "about.html", "about")), "browser", "r2");
        assertEquals(2, r2.n());
        ReleaseManager.ReleaseDiff diff = rm.diffAgainstLive(2);
        assertEquals(List.of("/index.html"), diff.changed());
        assertEquals(List.of("/about.html"), diff.added());

        // Simulate crash before atomic rename -> live must stay at 1!
        rm.setSimulateCrashBeforeRename(true);
        try {
            rm.publish(2, 3);
            fail("Expected simulated crash IOException");
        } catch (IOException expected) {
        } finally {
            rm.setSimulateCrashBeforeRename(false);
        }
        assertEquals(1, rm.loadManifest().live());

        // Now publish 2, 3, 4, 5 with keepCount=3
        rm.publish(2, 3);
        rm.importZip(zipOf(Map.of("index.html", "v3")), "browser", "r3");
        rm.publish(3, 3);
        rm.importZip(zipOf(Map.of("index.html", "v4")), "browser", "r4");
        rm.publish(4, 3);
        rm.importZip(zipOf(Map.of("index.html", "v5")), "browser", "r5");
        rm.publish(5, 3);

        // Live is 5; retention=3 keeps 5, 4, 3
        ReleaseManager.SiteManifest m = rm.loadManifest();
        assertEquals(5, m.live());
        assertEquals(3, m.releases().size());
        assertNotNull(rm.findRelease(5));
        assertNotNull(rm.findRelease(4));
        assertNull(rm.findRelease(1));

        // Rollback to 3, then add 6 & 7 without publishing -> live (3) and live-1 must still be kept!
        rm.rollback(3, 3);
        assertEquals(3, rm.loadManifest().live());
        rm.importZip(zipOf(Map.of("index.html", "v6")), "browser", "r6");
        rm.importZip(zipOf(Map.of("index.html", "v7")), "browser", "r7");
        rm.pruneOldReleases(3);
        assertNotNull("Live release must never be pruned", rm.findRelease(3));
    }

    // ---- 8. Zip import: zip-slip, single top-folder unwrap, limits ----
    @Test
    public void zipImportUnwrapsTopFolderAndRejectsSlipAndLimits() throws Exception {
        ReleaseManager rm = new ReleaseManager(new File(tempRoot, "sites-zip"), "z1");

        // Single top-level folder "dist/" should unwrap cleanly
        ReleaseManager.ReleaseMeta unwrapped = rm.importZip(
                zipOf(Map.of("dist/index.html", "<h1>Unwrapped</h1>", "dist/style.css", "body{}")),
                "phone-zip", "site.zip");
        assertTrue(unwrapped.sha256Index().containsKey("/index.html"));
        assertTrue(unwrapped.sha256Index().containsKey("/style.css"));

        // Zip-slip rejected
        try {
            rm.importZip(zipOf(Map.of("../evil.txt", "boom")), "phone-zip", "bad.zip");
            fail("Expected zip-slip rejection");
        } catch (IOException expected) {
        }

        // File count limit enforced
        try {
            rm.importZip(zipOf(Map.of("a.txt", "1", "b.txt", "2", "c.txt", "3")),
                    "phone-zip", "too-many.zip", "/", 2, 1024 * 1024);
            fail("Expected file count limit failure");
        } catch (IOException expected) {
        }

        // Byte limit enforced
        try {
            rm.importZip(zipOf(Map.of("big.txt", "0123456789ABCDEF")),
                    "phone-zip", "too-big.zip", "/", 10, 8);
            fail("Expected byte limit failure");
        } catch (IOException expected) {
        }
    }

    // ---- 9. Deploy auth: code expiry, single use, token hash & revoke, preview 403 ----
    @Test
    public void deployAuthCodeExpirySingleUseTokenRevokeAndPreview403() throws Exception {
        AtomicLong clock = new AtomicLong(1_000_000L);
        AtomicBoolean internetDeploys = new AtomicBoolean(false);
        String rawToken = DeployController.generateRawDeployToken();
        AtomicReference<String> tokenHash = new AtomicReference<>(DeployController.hashDeployToken(rawToken));

        ReleaseManager rm = new ReleaseManager(new File(tempRoot, "sites-auth"), "a1");
        ReleaseManager.ReleaseMeta r1 = rm.importZip(zipOf(Map.of("index.html", "<h1>Draft</h1>")), "browser", "d1");
        WebsiteHandler wh = new WebsiteHandler(rm, false);
        DeployController dc = new DeployController(rm, wh, internetDeploys::get, tokenHash::get, () -> 10, () -> "", clock::get);
        ShareDescriptor share = websiteShare("a1", "MySite", false, true, false, true);
        FileStorage dummy = new FileStorage(tempRoot);

        // Preview without session -> 403
        Response noAuthPrev = dc.handle("/_ps/preview/" + r1.n() + "/", req("GET", "/_ps/preview/" + r1.n() + "/", Map.of(), null), share, dummy, pages);
        assertEquals(403, noAuthPrev.status);

        // Public /_ps/deploy returns 404 when internetDeploys is off
        Request cfReq = req("GET", "/_ps/deploy", Map.of("CF-Connecting-IP", "1.2.3.4"), null);
        Response cf404 = dc.handle("/_ps/deploy", cfReq, share, dummy, pages);
        assertEquals(404, cf404.status);

        // Deploy code expires after 10 minutes
        DeployController.DeployCode c1 = dc.generateDeployCode();
        clock.addAndGet(DeployController.CODE_TTL_MS + 1000L);
        Response expired = dc.handle("/_ps/deploy/login",
                req("POST", "/_ps/deploy/login", Map.of(), ("code=" + c1.code()).getBytes(StandardCharsets.UTF_8)),
                share, dummy, pages);
        assertEquals(401, expired.status);

        // Deploy code succeeds once and is single-use
        DeployController.DeployCode c2 = dc.generateDeployCode();
        Response ok = dc.handle("/_ps/deploy/login",
                req("POST", "/_ps/deploy/login", Map.of(), ("code=" + c2.code()).getBytes(StandardCharsets.UTF_8)),
                share, dummy, pages);
        assertEquals(303, ok.status);
        String setCookie = header(ok, "Set-Cookie");
        assertNotNull(setCookie);
        String cookiePair = setCookie.split(";")[0];

        // Reusing same code fails
        Response reuse = dc.handle("/_ps/deploy/login",
                req("POST", "/_ps/deploy/login", Map.of(), ("code=" + c2.code()).getBytes(StandardCharsets.UTF_8)),
                share, dummy, pages);
        assertEquals(401, reuse.status);

        // Preview with session -> 200 + noindex + private, no-store
        Response prevOk = dc.handle("/_ps/preview/" + r1.n() + "/",
                req("GET", "/_ps/preview/" + r1.n() + "/", Map.of("Cookie", cookiePair), null),
                share, dummy, pages);
        assertEquals(200, prevOk.status);
        assertEquals("noindex", header(prevOk, "X-Robots-Tag"));
        assertEquals("private, no-store", header(prevOk, "Cache-Control"));

        // Bearer token works even over Cloudflare
        byte[] zipBytes = readAll(zipOf(Map.of("index.html", "<h1>API</h1>")));
        Request apiPut = req("PUT", "/_ps/deploy?publish=1",
                Map.of("CF-Connecting-IP", "1.2.3.4", "Authorization", "Bearer " + rawToken), zipBytes);
        Response apiResp = dc.handle("/_ps/deploy", apiPut, share, dummy, pages);
        assertEquals(200, apiResp.status);
        assertTrue(bodyStr(apiResp).contains("\"live\":true"));

        // Revoking token immediately blocks further API calls
        tokenHash.set("");
        Response revoked = dc.handle("/_ps/deploy", apiPut, share, dummy, pages);
        assertEquals(404, revoked.status);
    }

    // ---- 10. Forms with real SQLite (sqlite-jdbc) ----
    @Test
    public void formsHoneypotRateLimitSizeLimitSameOriginRedirectAndSqliteStorage() throws Exception {
        File dbFile = new File(tempRoot, "forms.db");
        try (JdbcFormStore store = new JdbcFormStore(dbFile)) {
            AtomicLong clock = new AtomicLong(5_000_000L);
            FormHandler fh = new FormHandler(store, clock::get);
            ShareDescriptor share = websiteShare("f1", "Portfolio", false, true, false, true);

            // Missing Origin/Referer -> 403
            Response noOrigin = fh.handle("/_ps/forms/contact",
                    req("POST", "/_ps/forms/contact", Map.of("Host", "work.example.com"),
                            "name=Rafi&message=Hi".getBytes(StandardCharsets.UTF_8)),
                    share, pages);
            assertEquals(403, noOrigin.status);

            // Cross-origin -> 403
            Response badOrigin = fh.handle("/_ps/forms/contact",
                    req("POST", "/_ps/forms/contact", Map.of("Host", "work.example.com", "Origin", "https://evil.com"),
                            "name=Rafi".getBytes(StandardCharsets.UTF_8)),
                    share, pages);
            assertEquals(403, badOrigin.status);

            // External _redirect rejected with 400
            Response badRedir = fh.handle("/_ps/forms/contact",
                    req("POST", "/_ps/forms/contact", Map.of("Host", "work.example.com", "Origin", "https://work.example.com"),
                            "name=Rafi&_redirect=https://evil.com".getBytes(StandardCharsets.UTF_8)),
                    share, pages);
            assertEquals(400, badRedir.status);

            // Honeypot _gotcha -> 200, stores nothing
            Response bot = fh.handle("/_ps/forms/contact",
                    req("POST", "/_ps/forms/contact", Map.of("Host", "work.example.com", "Origin", "https://work.example.com"),
                            "name=Bot&_gotcha=spam".getBytes(StandardCharsets.UTF_8)),
                    share, pages);
            assertEquals(200, bot.status);
            assertEquals(0, store.list("f1", 10).size());

            // Valid post with same-origin _redirect -> 303 + stored in SQLite
            Response ok1 = fh.handle("/_ps/forms/contact",
                    req("POST", "/_ps/forms/contact", Map.of("Host", "work.example.com", "Origin", "https://work.example.com"),
                            "name=Rafi+Ahmed&email=rafi@example.com&message=Hello&_redirect=/thanks".getBytes(StandardCharsets.UTF_8)),
                    share, pages);
            assertEquals(303, ok1.status);
            assertEquals("/thanks", header(ok1, "Location"));
            assertEquals("no-store", header(ok1, "Cache-Control"));

            List<FormStore.Submission> saved = store.list("f1", 10);
            assertEquals(1, saved.size());
            assertEquals("Rafi Ahmed", saved.get(0).senderDisplay());
            assertEquals(1, store.countUnread("f1"));
            store.markRead(saved.get(0).id());
            assertEquals(0, store.countUnread("f1"));

            // CSV export includes union of field names
            String csv = FormStore.toCsv(saved);
            assertTrue(csv.startsWith("id,form,created,client,name,email,message"));
            assertTrue(csv.contains("Rafi Ahmed"));

            // Size limit > 32 KB -> 413 (from a fresh client IP so rate limit doesn't trip)
            byte[] huge = new byte[FormHandler.MAX_BODY_BYTES + 100];
            java.util.Arrays.fill(huge, (byte) 'a');
            Response tooBig = fh.handle("/_ps/forms/contact",
                    reqWithIp("POST", "/_ps/forms/contact", "10.0.0.99",
                            Map.of("Host", "work.example.com", "Origin", "https://work.example.com"), huge),
                    share, pages);
            assertEquals(413, tooBig.status);

            // Rate limit: 5 per minute per client -> 6th returns 429
            for (int i = 0; i < 5; i++) {
                Response r = fh.handle("/_ps/forms/contact",
                        reqWithIp("POST", "/_ps/forms/contact", "10.0.0.50",
                                Map.of("Host", "work.example.com", "Origin", "https://work.example.com"),
                                ("name=User" + i).getBytes(StandardCharsets.UTF_8)),
                        share, pages);
                assertEquals(200, r.status);
            }
            Response sixth = fh.handle("/_ps/forms/contact",
                    reqWithIp("POST", "/_ps/forms/contact", "10.0.0.50",
                            Map.of("Host", "work.example.com", "Origin", "https://work.example.com"),
                            "name=User6".getBytes(StandardCharsets.UTF_8)),
                    share, pages);
            assertEquals(429, sixth.status);
        }
    }

    // ---- 11. GitHub poller ----
    @Test
    public void githubPollerSkipsSameShaAndCreatesReleaseFromConfiguredFolder() throws Exception {
        byte[] zipball = readAll(zipOf(Map.of(
                "owner-repo-4f2a91c/README.md", "ignore me",
                "owner-repo-4f2a91c/dist/index.html", "<h1>From GitHub</h1>",
                "owner-repo-4f2a91c/dist/app.js", "console.log(1);"
        )));
        String sha = "4f2a91c000000000000000000000000000000000";

        GitHubPoller poller = new GitHubPoller((url, hdrs) -> {
            if (url.contains("/commits/")) {
                return new GitHubPoller.HttpResponse(200, ("{\"sha\":\"" + sha + "\"}").getBytes(StandardCharsets.UTF_8));
            }
            if (url.contains("/zipball/")) {
                return new GitHubPoller.HttpResponse(200, zipball);
            }
            return new GitHubPoller.HttpResponse(404, new byte[0]);
        });

        ReleaseManager rm = new ReleaseManager(new File(tempRoot, "sites-gh"), "gh1");

        // Same SHA -> no release
        GitHubPoller.PollResult skipped = poller.poll("owner/repo", "gh-pages", "dist", "", sha, rm, true, 10);
        assertFalse(skipped.updated());
        assertEquals(0, rm.loadManifest().releases().size());

        // New SHA -> creates release from dist/ and auto-publishes
        GitHubPoller.PollResult pulled = poller.poll("owner/repo", "gh-pages", "dist", "", "oldsha", rm, true, 10);
        assertTrue(pulled.updated());
        assertTrue(pulled.published());
        assertEquals("gh-pages 4f2a91c", pulled.release().sourceDetail());
        assertTrue(pulled.release().sha256Index().containsKey("/index.html"));
        assertFalse(pulled.release().sha256Index().containsKey("/README.md"));
        assertEquals(1, rm.loadManifest().live());
    }

    // ---- 12. Cloudflare cache rule, purge payload, analytics fixture ----
    @Test
    public void cloudflareCacheRulePurgeAndAnalyticsFixture() throws Exception {
        Map<String, Object> rule = CloudflareApi.buildWebsiteCacheRulePayload(List.of("work.tanziro.com", "blog.tanziro.com"));
        assertEquals("pocket-server-sites", rule.get("description"));
        assertEquals("(http.host in {\"work.tanziro.com\" \"blog.tanziro.com\"})", rule.get("expression"));

        // <=30 paths -> files payload with clean-URL variants
        Map<String, Object> smallPurge = CloudflareApi.buildPurgePayload("work.tanziro.com", List.of("/about.html", "/style.css"));
        assertTrue(smallPurge.containsKey("files"));
        @SuppressWarnings("unchecked")
        List<String> files = (List<String>) smallPurge.get("files");
        assertTrue(files.contains("https://work.tanziro.com/about.html"));
        assertTrue(files.contains("https://work.tanziro.com/about"));
        assertTrue(files.contains("https://work.tanziro.com/about/"));

        // >30 paths -> hosts payload
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 35; i++) many.add("/p" + i + ".png");
        Map<String, Object> bigPurge = CloudflareApi.buildPurgePayload("work.tanziro.com", many);
        assertTrue(bigPurge.containsKey("hosts"));
        assertEquals(List.of("work.tanziro.com"), bigPurge.get("hosts"));

        // Rollback (null paths) -> hosts payload
        Map<String, Object> rollbackPurge = CloudflareApi.buildPurgePayload("work.tanziro.com", null);
        assertEquals(List.of("work.tanziro.com"), rollbackPurge.get("hosts"));

        // GraphQL analytics fixture
        try (InputStream is = getClass().getClassLoader().getResourceAsStream("cloudflare/analytics.json")) {
            assertNotNull(is);
            String json = new String(readAll(is), StandardCharsets.UTF_8);
            CloudflareApi.AnalyticsSummary sum = CloudflareApi.parseAnalyticsResponse(json);
            assertEquals(420L, sum.totalRequests());
            assertEquals(378L, sum.cachedRequests());
            assertEquals(90, sum.cachedPercent());
        }
    }

    // ---- Helpers ----

    private static ShareDescriptor websiteShare(String id, String name, boolean pwOn,
                                                boolean cleanUrls, boolean spaMode, boolean forms) {
        return new ShareDescriptor(id, ShareKind.WEBSITE, name, "Owner", pwOn, "", "",
                false, false, null, "2.0.0", "work.example.com", forms, cleanUrls, spaMode, List.of());
    }

    private static Request req(String method, String target, Map<String, String> headers, byte[] body) throws Exception {
        return reqWithIp(method, target, "127.0.0.1", headers, body);
    }

    private static Request reqWithIp(String method, String target, String ip,
                                     Map<String, String> headers, byte[] body) throws Exception {
        Map<String, List<String>> hdrMap = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            hdrMap.put(e.getKey().toLowerCase(Locale.ROOT), List.of(e.getValue()));
        }
        byte[] data = body == null ? new byte[0] : body;
        return new Request(method, target, "HTTP/1.1", hdrMap, InetAddress.getByName(ip),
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

    private static InputStream zipOf(Map<String, String> files) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (Map.Entry<String, String> e : files.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return new ByteArrayInputStream(baos.toByteArray());
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) >= 0) baos.write(buf, 0, n);
        return baos.toByteArray();
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.delete();
    }

    /** Real SQLite JVM implementation of FormStore using org.xerial:sqlite-jdbc. */
    private static final class JdbcFormStore implements FormStore, AutoCloseable {
        private final Connection conn;

        JdbcFormStore(File dbFile) throws SQLException {
            this.conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath());
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS submissions("
                        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "share_id TEXT NOT NULL,"
                        + "form TEXT NOT NULL,"
                        + "created INTEGER NOT NULL,"
                        + "fields TEXT NOT NULL,"
                        + "client TEXT,"
                        + "user_agent TEXT,"
                        + "read INTEGER NOT NULL DEFAULT 0)");
                st.execute("CREATE INDEX IF NOT EXISTS idx_sub_share_created ON submissions(share_id, created DESC)");
            }
        }

        @Override
        public long insert(String shareId, String form, long created, Map<String, String> fields,
                           String maskedClient, String userAgent) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO submissions(share_id, form, created, fields, client, user_agent, read) VALUES(?,?,?,?,?,?,0)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, shareId);
                ps.setString(2, form);
                ps.setLong(3, created);
                ps.setString(4, MiniJson.stringify(fields));
                ps.setString(5, maskedClient);
                ps.setString(6, userAgent);
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    return rs.next() ? rs.getLong(1) : -1;
                }
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public List<Submission> list(String shareId, int limit) {
            List<Submission> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT id, share_id, form, created, fields, client, user_agent, read FROM submissions WHERE share_id=? ORDER BY created DESC LIMIT ?")) {
                ps.setString(1, shareId);
                ps.setInt(2, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, String> fields = new LinkedHashMap<>();
                        Map<String, Object> raw = MiniJson.parseObject(rs.getString(5));
                        for (Map.Entry<String, Object> e : raw.entrySet()) {
                            fields.put(e.getKey(), String.valueOf(e.getValue()));
                        }
                        out.add(new Submission(rs.getLong(1), rs.getString(2), rs.getString(3),
                                rs.getLong(4), fields, rs.getString(6), rs.getString(7), rs.getInt(8) != 0));
                    }
                }
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
            return out;
        }

        @Override
        public int countUnread(String shareId) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM submissions WHERE share_id=? AND read=0")) {
                ps.setString(1, shareId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public void markRead(long id) {
            try (PreparedStatement ps = conn.prepareStatement("UPDATE submissions SET read=1 WHERE id=?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public void delete(long id) {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM submissions WHERE id=?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public void deleteAllForShare(String shareId) {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM submissions WHERE share_id=?")) {
                ps.setString(1, shareId);
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public void close() throws SQLException {
            conn.close();
        }
    }
}
