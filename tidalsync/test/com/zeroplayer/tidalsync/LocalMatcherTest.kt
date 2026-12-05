package com.zeroplayer.tidalsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMatcherTest {
    private fun src(
        pos: Int,
        title: String,
        vararg artists: String,
        isrc: String? = null,
        ms: Long? = null,
    ) = SourceTrack(pos, title, artists.toList(), durationMs = ms, isrc = isrc)

    private fun file(
        path: String,
        artist: String,
        title: String,
        ext: String,
        ms: Long? = null,
    ) = LocalFile(path, artist, title, ext, ms)

    @Test
    fun exactMatchPrefersFlacOverMp3() {
        val files =
            listOf(
                file("/m/a.mp3", "Queen", "Bohemian Rhapsody", "mp3"),
                file("/m/a.flac", "Queen", "Bohemian Rhapsody (Remastered 2011)", "flac"),
            )
        val r = LocalMatcher.match(listOf(src(0, "Bohemian Rhapsody", "Queen")), files)
        assertEquals("/m/a.flac", r[0].file?.path)
        assertEquals(1.0, r[0].confidence, 0.0)
    }

    @Test
    fun liveVersionIsNotTheStudioTrack() {
        val files = listOf(file("/m/live.flac", "Queen", "Bohemian Rhapsody (Live)", "flac"))
        val r = LocalMatcher.match(listOf(src(0, "Bohemian Rhapsody - Live at Wembley", "Queen")), files)
        assertNotNull(r[0].file)
        val studio = LocalMatcher.match(listOf(src(0, "Bohemian Rhapsody", "Queen")), files)
        assertNull(studio[0].file)
    }

    @Test
    fun notFoundWhenNothingSimilar() {
        val files = listOf(file("/m/x.flac", "Outro", "Outra Musica", "flac"))
        assertNull(LocalMatcher.match(listOf(src(0, "Bohemian Rhapsody", "Queen")), files)[0].file)
    }

    @Test
    fun accentsAndFeatDoNotBreakMatch() {
        val files = listOf(file("/m/c.flac", "Anitta", "Envolver", "flac"))
        val r = LocalMatcher.match(listOf(src(0, "Envolver (feat. Alguem)", "Anitta")), files)
        assertEquals("/m/c.flac", r[0].file?.path)
    }

    @Test
    fun m3u8KeepsPlaylistOrderAndSkipsMissing() {
        val a = file("/m/a.flac", "A", "Um", "flac")
        val c = file("/m/c.mp3", "C", "Tres", "mp3")
        val matches =
            listOf(
                LocalMatch(src(2, "Tres", "C", ms = 180_000), c, 1.0),
                LocalMatch(src(1, "Dois", "B"), null, 0.0),
                LocalMatch(src(0, "Um", "A", ms = 200_000), a, 1.0),
            )
        val text = LocalMatcher.m3u8("Lista", matches)
        val lines = text.lines().filter { it.isNotBlank() }
        assertEquals("#EXTM3U", lines[0])
        assertEquals("#PLAYLIST:Lista", lines[1])
        assertEquals("#EXTINF:200,A - Um", lines[2])
        assertEquals("/m/a.flac", lines[3])
        assertEquals("/m/c.mp3", lines[5])
        assertEquals(6, lines.size)
    }

    @Test
    fun missingFiltersByIsrcOrKey() {
        val owned = listOf(src(0, "Um", "A", isrc = "BR123"))
        val cands = listOf(src(0, "Outro nome", "Z", isrc = "br123"), src(1, "Um (Remastered)", "A"), src(2, "Novo", "N"))
        assertEquals(listOf("Novo"), LocalMatcher.missing(cands, owned).map { it.title })
    }

    @Test
    fun sanitizesFileNames() {
        assertEquals("AC_DC_ Back in Black", FileNames.sanitize("AC/DC: Back in Black"))
        assertEquals("_CON", FileNames.sanitize("CON"))
        assertEquals("track", FileNames.sanitize("  "))
        assertTrue(FileNames.tidalCoverUrl("ab-cd-ef", "320x320").endsWith("/ab/cd/ef/320x320.jpg"))
        assertEquals("", FileNames.tidalCoverUrl(null))
    }
}
