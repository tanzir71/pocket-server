package dev.tanzir.pocketserver;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class LanHttpServerTest {
    @Test
    public void validNameRejectsTraversalAndSeparators() {
        assertFalse(LanHttpServer.validName(null));
        assertFalse(LanHttpServer.validName(""));
        assertFalse(LanHttpServer.validName(".."));
        assertFalse(LanHttpServer.validName("folder/file"));
        assertFalse(LanHttpServer.validName("folder\\file"));
        assertTrue(LanHttpServer.validName("Holiday photos 2026"));
    }

    @Test
    public void queryParserDecodesUnicodeAndPreservesPlus() {
        Map<String, String> values = LanHttpServer.parseQuery(
                "upload=notes%2Bideas.txt&mkdir=Family%20Photos");
        assertEquals("notes+ideas.txt", values.get("upload"));
        assertEquals("Family Photos", values.get("mkdir"));
    }

    @Test
    public void htmlEscapesUntrustedFilenames() {
        assertEquals("&lt;script&gt;&amp;&quot;&#39;", LanHttpServer.html("<script>&\"'"));
    }

    @Test
    public void fileSizesAreReadable() {
        assertEquals("42 B", LanHttpServer.humanSize(42));
        assertEquals("1.0 KB", LanHttpServer.humanSize(1024));
        assertEquals("2.0 MB", LanHttpServer.humanSize(2L * 1024 * 1024));
    }
}
