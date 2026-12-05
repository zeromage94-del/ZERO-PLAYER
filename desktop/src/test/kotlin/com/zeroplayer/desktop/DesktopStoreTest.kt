package com.zeroplayer.desktop

import com.zeroplayer.tidalsync.TidalTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DesktopStoreTest {
    private fun tempStore(dir: File = Files.createTempDirectory("zp").toFile()) = dir to DesktopStore(File(dir, "tidal.properties"))

    @Test
    fun persistsSettingsAcrossRestart() {
        val (dir, first) = tempStore()
        first.clientId = " abc123 "
        first.libraryDir = "/musica"
        first.tokens = TidalTokens("acc", "ref", 123L, "u1", "playlists.read")
        first.saveHistory(listOf("/a.flac", "/b.mp3"))

        val second = DesktopStore(File(dir, "tidal.properties"))
        assertEquals("abc123", second.clientId)
        assertEquals("/musica", second.libraryDir)
        assertEquals("acc", second.tokens?.accessToken)
        assertEquals("ref", second.tokens?.refreshToken)
        assertEquals(123L, second.tokens?.expiresAtEpochMs)
        assertEquals(listOf("/a.flac", "/b.mp3"), second.history())
    }

    @Test
    fun clearingTokensRemovesThemFromDisk() {
        val (dir, store) = tempStore()
        store.tokens = TidalTokens("acc", "ref", 1L)
        store.tokens = null
        assertNull(DesktopStore(File(dir, "tidal.properties")).tokens)
    }

    @Test
    fun parsesSpotifyLinks() {
        assertEquals("playlist" to "37i9dQZF1DXcBWIGoYBM5M", parseSpotifyLink("https://open.spotify.com/intl-pt/playlist/37i9dQZF1DXcBWIGoYBM5M?si=x"))
        assertEquals("track" to "4uLU6hMCjMI75M1A2tKUQC", parseSpotifyLink("spotify:track:4uLU6hMCjMI75M1A2tKUQC"))
        assertNull(parseSpotifyLink("https://example.com"))
    }
}
