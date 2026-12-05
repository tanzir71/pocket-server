package dev.tanzir.pocketserver;

import org.junit.Test;

import java.net.InetAddress;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class SiteConfigTest {
    @Test
    public void hostnameNormalizationAcceptsPastedUrls() {
        assertEquals("files.example.com",
                SiteConfig.normalizeHostname(" HTTPS://Files.Example.COM/path "));
        assertEquals("files.example.com",
                SiteConfig.normalizeHostname("files.example.com."));
    }

    @Test
    public void hostnameValidationRejectsUnsafeLabels() {
        assertTrue(SiteConfig.validHostname("files.example.com"));
        assertFalse(SiteConfig.validHostname("localhost"));
        assertFalse(SiteConfig.validHostname("-files.example.com"));
        assertFalse(SiteConfig.validHostname("files_.example.com"));
    }

    @Test
    public void tailscaleRangesAreRecognized() throws Exception {
        assertTrue(NetworkAddresses.isTailscaleAddress(InetAddress.getByName("100.64.0.1")));
        assertTrue(NetworkAddresses.isTailscaleAddress(InetAddress.getByName("100.127.255.254")));
        assertTrue(NetworkAddresses.isTailscaleAddress(InetAddress.getByName("fd7a:115c:a1e0::1")));
        assertFalse(NetworkAddresses.isTailscaleAddress(InetAddress.getByName("100.128.0.1")));
        assertFalse(NetworkAddresses.isTailscaleAddress(InetAddress.getByName("192.168.1.10")));
    }

    @Test
    public void ipv6UrlsUseBrackets() {
        assertEquals("http://[fd7a:115c:a1e0::1]:8080/",
                NetworkAddresses.httpUrl("fd7a:115c:a1e0::1", 8080));
    }
}
