package dev.jellywater.jellyfin;

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.*;

class FrameLinkTest {
    private static final String SERVER = "fdaa52290a1e480baec48bc5ec7707d1", ITEM = "0123456789abcdef0123456789abcdef";

    private static FrameLink parse(final String text) { return FrameLink.parse(URI.create(text)); }

    @Test
    void ownLinkSurvivesTheTrip() {
        final FrameLink link = new FrameLink(SERVER, ITEM);
        assertEquals("https://jellyfin.invalid/" + SERVER + "/" + ITEM, link.text());
        assertEquals(link, parse(link.text()));
    }

    @Test
    void readsLinksOfTheWebPage() {
        final FrameLink expected = new FrameLink(SERVER, ITEM);
        assertEquals(expected, parse("https://films.example/web/#/details?id=" + ITEM + "&serverId=" + SERVER));
        assertEquals(expected, parse("http://10.0.0.2:8096/web/index.html#!/details?id=" + ITEM + "&context=home&serverId=" + SERVER));
        assertEquals(expected, parse("https://films.example/jelly/web/#/details?serverId=" + SERVER + "&id=" + ITEM));
        assertEquals(new FrameLink(null, ITEM), parse("https://films.example/web/#/details?id=" + ITEM));
        assertEquals(expected, parse("https://films.example/web/#/details?id=01234567-89ab-cdef-0123-456789abcdef&serverId=" + SERVER));
    }

    @Test
    void leavesOtherLinksAlone() {
        for (final String other: new String[]{"https://youtube.com/watch?v=abc", "https://films.example/web/#/home", "https://films.example/web/#/details?id=short",
                "https://jellyfin.invalid/", "https://jellyfin.invalid/" + SERVER, "https://jellyfin.invalid/x/y", "water://global/a.png", "file:///tmp/a.mp4", "mailto:a@b.example"})
            assertNull(parse(other), other);
        assertNull(FrameLink.parse(null));
    }

    @Test
    void refusesWhatIsNoId() {
        assertThrows(IllegalArgumentException.class, () -> new FrameLink(SERVER, "../../etc"));
        assertThrows(IllegalStateException.class, () -> new FrameLink(null, ITEM).text());
    }
}
