package moe.rukamori.archivetune.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CopiedLinksTest {
    @Test
    fun `finds youtube music links of every routable kind`() {
        assertEquals(CopiedLinks.Kind.SONG, CopiedLinks.find("https://music.youtube.com/watch?v=abc123&si=x")?.kind)
        assertEquals(CopiedLinks.Kind.SONG, CopiedLinks.find("olha isso https://youtu.be/dQw4w9WgXcQ?si=1")?.kind)
        assertEquals(CopiedLinks.Kind.PLAYLIST, CopiedLinks.find("https://music.youtube.com/playlist?list=PL123")?.kind)
        assertEquals(CopiedLinks.Kind.PLAYLIST, CopiedLinks.find("https://www.youtube.com/watch?list=RDAMVM1")?.kind)
        assertEquals(CopiedLinks.Kind.ALBUM, CopiedLinks.find("https://music.youtube.com/browse/MPREb_abc")?.kind)
        assertEquals(CopiedLinks.Kind.ARTIST, CopiedLinks.find("https://music.youtube.com/channel/UC123")?.kind)
    }

    @Test
    fun `trims trailing punctuation and returns the first usable link`() {
        val found = CopiedLinks.find("Ouça (https://youtu.be/abc). Também https://music.youtube.com/channel/UC1")
        assertEquals("https://youtu.be/abc", found?.url)
    }

    @Test
    fun `ignores other sites, bare pages and huge text`() {
        assertNull(CopiedLinks.find("https://open.spotify.com/track/123"))
        assertNull(CopiedLinks.find("https://music.youtube.com/"))
        assertNull(CopiedLinks.find("https://www.youtube.com/watch"))
        assertNull(CopiedLinks.find("https://music.youtube.com/playlist"))
        assertNull(CopiedLinks.find("texto sem link"))
        assertNull(CopiedLinks.find(null))
        assertNull(CopiedLinks.find("https://youtu.be/a " + "x".repeat(5000)))
    }
}
