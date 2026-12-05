package com.zeroplayer.tidalsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMatcherTest {
    private fun src(
        title: String,
        artist: String = "Daft Punk",
        durationMs: Long? = 240_000,
        isrc: String? = null,
        album: String? = null,
    ) = SourceTrack(position = 0, title = title, artists = listOf(artist), album = album, durationMs = durationMs, isrc = isrc)

    private fun tidal(
        id: String,
        title: String,
        version: String? = null,
        artist: String = "Daft Punk",
        durationMs: Long? = 240_000,
        isrc: String? = null,
    ) = TidalTrack(id = id, title = title, version = version, artists = listOf(artist), durationMs = durationMs, isrc = isrc)

    @Test
    fun sameIsrcIsMatched() {
        val m = TrackMatcher.pick(src("One More Time", isrc = "GBDUW0000059"), listOf(tidal("1", "One More Time", isrc = "GBDUW0000059")), MatchMethod.ISRC)
        assertEquals(MatchStatus.MATCHED, m.status)
        assertEquals("1", m.tidal?.id)
    }

    @Test
    fun sameIsrcButLiveVersionGoesToReview() {
        val m =
            TrackMatcher.pick(
                src("One More Time", isrc = "GBDUW0000059"),
                listOf(tidal("2", "One More Time", version = "Live", isrc = "GBDUW0000059")),
                MatchMethod.ISRC,
            )
        assertEquals(MatchStatus.REVIEW, m.status)
        assertTrue(m.notes.any { it.contains("ao vivo") })
    }

    @Test
    fun prefersStudioOverRemixWithSameIsrc() {
        val m =
            TrackMatcher.pick(
                src("Get Lucky", isrc = "USQX91300108"),
                listOf(
                    tidal("remix", "Get Lucky", version = "Daft Punk Remix", isrc = "USQX91300108"),
                    tidal("studio", "Get Lucky", isrc = "USQX91300108"),
                ),
                MatchMethod.ISRC,
            )
        assertEquals("studio", m.tidal?.id)
        assertEquals(MatchStatus.MATCHED, m.status)
    }

    @Test
    fun searchMatchesWithFeatAndAccentsIgnored() {
        val m =
            TrackMatcher.pick(
                src("Águas de Março (feat. Elis Regina)", artist = "Tom Jobim", durationMs = 213_000),
                listOf(tidal("9", "Aguas de Marco", artist = "Tom Jobim", durationMs = 214_000)),
                MatchMethod.SEARCH,
            )
        assertEquals(MatchStatus.MATCHED, m.status)
    }

    @Test
    fun differentArtistIsRejected() {
        val m =
            TrackMatcher.pick(
                src("Hello", artist = "Adele", durationMs = 295_000),
                listOf(tidal("x", "Hello", artist = "Lionel Richie", durationMs = 251_000)),
                MatchMethod.SEARCH,
            )
        assertEquals(MatchStatus.NOT_FOUND, m.status)
        assertNull(m.tidal)
        assertEquals(1, m.alternatives.size)
    }

    @Test
    fun liveSourceMatchesLiveCandidate() {
        val m =
            TrackMatcher.pick(
                src("Tempo Perdido - Ao Vivo", artist = "Legião Urbana", durationMs = 300_000),
                listOf(
                    tidal("studio", "Tempo Perdido", artist = "Legião Urbana", durationMs = 302_000),
                    tidal("live", "Tempo Perdido", version = "Ao Vivo", artist = "Legião Urbana", durationMs = 301_000),
                ),
                MatchMethod.SEARCH,
            )
        assertEquals("live", m.tidal?.id)
    }

    @Test
    fun noCandidatesIsNotFound() {
        val m = TrackMatcher.pick(src("Nada"), emptyList(), MatchMethod.SEARCH)
        assertEquals(MatchStatus.NOT_FOUND, m.status)
    }

    @Test
    fun isoDurations() {
        assertEquals(185_000L, IsoDuration.toMillis("PT3M5S"))
        assertEquals(3_723_500L, IsoDuration.toMillis("PT1H2M3.5S"))
        assertEquals(1_805_000L, IsoDuration.toMillis("P30M5S".replace("P30", "PT30")))
        assertNull(IsoDuration.toMillis("abc"))
        assertNull(IsoDuration.toMillis(null))
    }

    @Test
    fun versionTagsDetected() {
        assertTrue(TrackMatcher.VersionTag.REMIX in TrackMatcher.versionTags("Song (Club Remix)"))
        assertTrue(TrackMatcher.VersionTag.ACOUSTIC in TrackMatcher.versionTags("Canção", "Acústico"))
        assertTrue(TrackMatcher.versionTags("Song - Remastered 2011").isEmpty())
    }
}
