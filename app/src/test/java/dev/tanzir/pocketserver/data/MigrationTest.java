package dev.tanzir.pocketserver.data;

import dev.tanzir.pocketserver.http.ShareKind;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class MigrationTest {
    private File tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ps-mig-test-").toFile();
    }

    @After
    public void tearDown() {
        deleteDir(tempDir);
    }

    @Test
    public void migratesV11SitesToV2SharesEncryptsPasswordsAndMapsReach() {
        FakePrefs prefs = new FakePrefs();
        FakeSecrets secrets = new FakeSecrets();
        secrets.put(SecretStore.CF_TUNNEL_TOKEN, "tok_cf_tunnel");

        String legacyJson = "["
                + "{\"id\":\"site-1\",\"name\":\"Family Photos\",\"treeUri\":\"content://tree/1\","
                + "\"folderName\":\"DCIM\",\"port\":8080,\"password\":\"mySecretPass123\","
                + "\"uploadsAllowed\":true,\"enabled\":true,\"cloudflareHostname\":\"photos.tanziro.com\"},"
                + "{\"id\":\"site-2\",\"name\":\"Local Notes\",\"treeUri\":\"content://tree/2\","
                + "\"folderName\":\"Notes\",\"port\":8081,\"password\":\"localpass99\","
                + "\"uploadsAllowed\":false,\"enabled\":false,\"cloudflareHostname\":\"\"}"
                + "]";
        prefs.map.put(Migration.KEY_SITES, legacyJson);
        prefs.map.put(Migration.KEY_CF_ACCOUNT_ID, "acc_1");
        prefs.map.put(Migration.KEY_CF_ZONE_ID, "zone_1");
        prefs.map.put(Migration.KEY_CF_ZONE_NAME, "tanziro.com");
        prefs.map.put(Migration.KEY_CF_TUNNEL_ID, "tun_1");

        ShareRepository repo = new ShareRepository(new File(tempDir, "shares.json"));
        File cfFile = new File(tempDir, "cloudflare.json");

        boolean migrated = Migration.runIfNeeded(prefs, secrets, repo, cfFile, 1000);
        assertTrue(migrated);

        // Plain-text legacy sites key must be removed
        assertFalse(prefs.contains(Migration.KEY_SITES));
        assertTrue(repo.exists());
        assertTrue(cfFile.exists());

        List<ShareConfig> shares = repo.listShares();
        assertEquals(2, shares.size());

        // Site 1: PUBLIC + DOMAIN
        ShareConfig s1 = shares.get(0);
        assertEquals("site-1", s1.id);
        assertEquals(ShareKind.FOLDER, s1.kind);
        assertEquals("Family Photos", s1.name);
        assertEquals("DCIM", s1.folderLabel);
        assertEquals(8080, s1.port);
        assertEquals(Reach.PUBLIC, s1.reach);
        assertEquals(PublicMode.DOMAIN, s1.publicMode);
        assertEquals("photos.tanziro.com", s1.hostname);
        assertTrue(s1.allowUploads);
        assertFalse(s1.paused);
        assertTrue(s1.passwordOn);
        assertEquals("mySecretPass123", secrets.get(s1.passwordSecretRef));
        assertTrue(PasswordHasher.verify("mySecretPass123", s1.pwSalt, s1.pwHash, 1000));

        // Site 2: TAILNET, paused = !enabled = true
        ShareConfig s2 = shares.get(1);
        assertEquals("site-2", s2.id);
        assertEquals(Reach.TAILNET, s2.reach);
        assertTrue(s2.paused);
        assertFalse(s2.allowUploads);
        assertEquals("localpass99", secrets.get(s2.passwordSecretRef));
        assertTrue(PasswordHasher.verify("localpass99", s2.pwSalt, s2.pwHash, 1000));

        // Running migration a second time is a no-op
        assertFalse(Migration.runIfNeeded(prefs, secrets, repo, cfFile, 1000));
    }

    private static final class FakePrefs implements Migration.PrefsBackend {
        final Map<String, Object> map = new HashMap<>();

        @Override public boolean contains(String key) { return map.containsKey(key); }
        @Override public String getString(String key, String def) {
            Object v = map.get(key); return v instanceof String s ? s : def;
        }
        @Override public int getInt(String key, int def) {
            Object v = map.get(key); return v instanceof Integer i ? i : def;
        }
        @Override public boolean getBoolean(String key, boolean def) {
            Object v = map.get(key); return v instanceof Boolean b ? b : def;
        }
        @Override public void remove(String key) { map.remove(key); }
    }

    private static final class FakeSecrets implements SecretStore.Backend {
        final Map<String, String> map = new HashMap<>();

        @Override public void put(String key, String value) { map.put(key, value); }
        @Override public String get(String key) { return map.getOrDefault(key, ""); }
        @Override public void remove(String key) { map.remove(key); }
        @Override public boolean contains(String key) { return map.containsKey(key); }
    }

    private static void deleteDir(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteDir(c);
        f.delete();
    }
}
