package dev.tanzir.pocketserver.cloudflare;

import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public final class CloudflareApiTest {

    private static String fixture(String name) throws Exception {
        try (InputStream is = CloudflareApiTest.class.getResourceAsStream("/cloudflare/" + name)) {
            if (is == null) throw new IllegalStateException("Missing fixture: " + name);
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    public void verifyTokenParsesSuccessAndErrorEnvelopes() throws Exception {
        String okJson = fixture("verify_ok.json");
        CloudflareApi okApi = new CloudflareApi("tok", (m, u, b, body) -> new CloudflareApi.HttpResult(200, okJson));
        assertTrue(okApi.verifyToken());

        String errJson = fixture("verify_error.json");
        CloudflareApi errApi = new CloudflareApi("bad", (m, u, b, body) -> new CloudflareApi.HttpResult(401, errJson));
        try {
            errApi.verifyToken();
            fail("Expected ApiException");
        } catch (CloudflareApi.ApiException e) {
            assertEquals(401, e.httpCode);
            assertTrue(e.getMessage().contains("Invalid API Token"));
        }
    }

    @Test
    public void listZonesExtractsZoneAndAccountIds() throws Exception {
        String zonesJson = fixture("zones.json");
        CloudflareApi api = new CloudflareApi("tok", (m, u, b, body) -> new CloudflareApi.HttpResult(200, zonesJson));
        List<CloudflareApi.ZoneInfo> zones = api.listActiveZones();
        assertEquals(2, zones.size());
        assertEquals("zone_11111111", zones.get(0).id());
        assertEquals("example.test", zones.get(0).name());
        assertEquals("acc_99999999", zones.get(0).accountId());
        assertEquals("studio.test", zones.get(1).name());
    }

    @Test
    public void createTunnelReturnsTunnelId() throws Exception {
        String createJson = fixture("tunnel_create.json");
        CloudflareApi api = new CloudflareApi("tok", (m, u, b, body) -> {
            assertEquals("POST", m);
            assertTrue(body.contains("\"config_src\":\"cloudflare\""));
            return new CloudflareApi.HttpResult(200, createJson);
        });
        assertEquals("tun_aaaaaaaa_1111", api.createTunnel("acc_99999999", "pocket-server-a1b2c3"));
    }

    @Test
    public void deleteManagedDnsOnlyDeletesPocketServerCommentedRecords() throws Exception {
        String dnsJson = fixture("dns_list.json");
        List<String> deletedUrls = new ArrayList<>();
        CloudflareApi api = new CloudflareApi("tok", (m, u, b, body) -> {
            if ("GET".equals(m)) return new CloudflareApi.HttpResult(200, dnsJson);
            if ("DELETE".equals(m)) {
                deletedUrls.add(u);
                return new CloudflareApi.HttpResult(200, "{\"success\":true,\"result\":{\"id\":\"dns_rec_1\"}}");
            }
            throw new AssertionError("Unexpected method " + m);
        });

        List<CloudflareApi.DnsRecord> records = api.listDnsRecords("zone_11111111", null);
        assertEquals(2, records.size());
        assertTrue(records.get(0).isManagedByPocketServer());
        assertFalse(records.get(1).isManagedByPocketServer());

        int deleted = api.deleteManagedDnsRecords("zone_11111111", null);
        assertEquals(1, deleted);
        assertEquals(1, deletedUrls.size());
        assertTrue(deletedUrls.get(0).endsWith("/dns_records/dns_rec_1"));
    }
}
