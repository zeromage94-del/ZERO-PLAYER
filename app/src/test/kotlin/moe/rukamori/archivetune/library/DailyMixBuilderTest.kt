package moe.rukamori.archivetune.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DailyMixBuilderTest {
    private fun tracks(vararg artists: Pair<String, Int>) =
        artists.flatMap { (a, n) -> (1..n).map { DailyMixBuilder.Track("$a-$it", listOf(a), "$a-$it") } }

    @Test
    fun `familias de genero iguais ao pc`() {
        assertEquals("MPB & Brasil", DailyMixBuilder.genreFamily(listOf("mpb", "bossa nova")))
        assertEquals("Hip-Hop", DailyMixBuilder.genreFamily(listOf("trap brasileiro")))
        assertEquals("Variados", DailyMixBuilder.genreFamily(emptyList()))
    }

    @Test
    fun `nao repete faixa entre mixes e respeita tamanho`() {
        val all = tracks("A" to 10, "B" to 10, "C" to 10, "D" to 10, "E" to 10, "F" to 10, "G" to 10, "H" to 10)
        val mixes = DailyMixBuilder.build(all, mixSize = 20, minSize = 8, artistsPerMix = 4)
        assertTrue(mixes.size >= 2)
        val ids = mixes.flatMap { it.tracks }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(mixes.all { it.tracks.size in 8..20 })
    }

    @Test
    fun `mesmo dia mesmo mix e dia seguinte muda`() {
        val all = tracks("A" to 15, "B" to 15, "C" to 15)
        val d = LocalDate.of(2026, 12, 6)
        val a = DailyMixBuilder.build(all, day = d, minSize = 8)
        val b = DailyMixBuilder.build(all, day = d, minSize = 8)
        val c = DailyMixBuilder.build(all, day = d.plusDays(1), minSize = 8)
        assertEquals(a.map { it.tracks }, b.map { it.tracks })
        assertTrue(a.map { it.tracks } != c.map { it.tracks })
    }

    @Test
    fun `agrupa por estilo quando ha generos`() {
        val all = tracks("Rock1" to 8, "Rock2" to 8, "Rap1" to 8, "Rap2" to 8)
        val genres = mapOf("Rock1" to listOf("rock"), "Rock2" to listOf("metal"), "Rap1" to listOf("rap"), "Rap2" to listOf("trap"))
        val mixes = DailyMixBuilder.build(all, artistGenres = genres, minSize = 8)
        assertEquals(setOf("Rock", "Hip-Hop"), mixes.map { it.family }.toSet())
    }
}
