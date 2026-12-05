package com.zeroplayer.tidalsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryDedupTest {
    @Test
    fun normRemovesAccentsAndPunctuation() {
        assertEquals("cafe del mar", LibraryDedup.norm("Café, Del  Mar!"))
    }

    @Test
    fun stripsChainedSuffixes() {
        assertEquals("Yesterday", LibraryDedup.stripChainedSuffixes("Yesterday (Remastered 2009) (feat. X)"))
        assertEquals("Song", LibraryDedup.stripChainedSuffixes("Song - Radio Edit"))
    }

    @Test
    fun keysMatchAcrossEditions() {
        assertEquals(
            LibraryDedup.dedupKey("The Beatles", "Yesterday"),
            LibraryDedup.dedupKey("the beatles", "Yesterday (Remastered 2009)"),
        )
        assertEquals("", LibraryDedup.dedupKey("", "Yesterday"))
    }

    @Test
    fun splitsFileNames() {
        assertEquals("Queen" to "Bohemian Rhapsody", LibraryDedup.splitFileName("01 - Queen - Bohemian Rhapsody"))
        assertEquals("" to "Faixa", LibraryDedup.splitFileName("Faixa"))
    }

    @Test
    fun keepsLosslessOverMp3() {
        val mp3 = LibraryDedup.Item("a", "Queen", "Bohemian Rhapsody", "mp3", 9_000_000)
        val flac = LibraryDedup.Item("b", "Queen", "Bohemian Rhapsody (Remastered 2011)", "flac", 30_000_000)
        val other = LibraryDedup.Item("c", "Queen", "Another One Bites the Dust", "flac", 20_000_000)
        val plan = LibraryDedup.plan(listOf(mp3, flac, other))
        assertEquals(1, plan.size)
        assertEquals("b", plan[0].keep.id)
        assertEquals(listOf("a"), plan[0].remove.map { it.id })
        assertEquals(9_000_000L, plan[0].savedBytes)
    }

    @Test
    fun hiResBeatsCdQualityFlac() {
        val cd = LibraryDedup.Item("a", "A", "T", "flac", 40_000_000, 16, 44_100)
        val hi = LibraryDedup.Item("b", "A", "T", "flac", 30_000_000, 24, 96_000)
        assertEquals("b", LibraryDedup.plan(listOf(cd, hi))[0].keep.id)
    }

    @Test
    fun ignoresItemsWithoutArtist() {
        assertTrue(LibraryDedup.plan(listOf(LibraryDedup.Item("a", "", "T", "mp3", 1), LibraryDedup.Item("b", "", "T", "mp3", 1))).isEmpty())
    }
}
