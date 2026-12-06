package moe.rukamori.archivetune.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryCheckTest {
    private fun streamInfo(rate: Int, bits: Int, channels: Int, total: Long): ByteArray {
        val h = ByteArray(42)
        "fLaC".forEachIndexed { i, c -> h[i] = c.code.toByte() }
        h[4] = 0x80.toByte() // último bloco, tipo 0 = STREAMINFO
        h[7] = 34
        val o = 18
        h[o] = (rate shr 12).toByte()
        h[o + 1] = (rate shr 4).toByte()
        h[o + 2] = (((rate and 0x0F) shl 4) or ((channels - 1) shl 1) or ((bits - 1) shr 4)).toByte()
        h[o + 3] = ((((bits - 1) and 0x0F) shl 4) or ((total shr 32).toInt() and 0x0F)).toByte()
        h[o + 4] = (total shr 24).toByte()
        h[o + 5] = (total shr 16).toByte()
        h[o + 6] = (total shr 8).toByte()
        h[o + 7] = total.toByte()
        return h
    }

    @Test
    fun `mesma faixa ignora acento caixa e feat`() {
        assertTrue(LibraryCheck.sameTrack("Coração (feat. Fulano)", "coracao"))
        assertTrue(LibraryCheck.sameTrack("Song ft. Someone", "Song"))
    }

    @Test
    fun `remaster e ao vivo sao faixas diferentes`() {
        assertFalse(LibraryCheck.sameTrack("Song - Remastered 2011", "Song"))
        assertFalse(LibraryCheck.sameTrack("Song (Ao Vivo)", "Song"))
        assertTrue(LibraryCheck.sameTrack("Song (Live)", "Song (Ao Vivo)"))
    }

    @Test
    fun `encontra arquivo existente equivalente`() {
        val files = listOf("capa.jpg", "Coracao.flac", "Outra.flac")
        assertEquals("Coracao.flac", LibraryCheck.findExisting("Coração", files))
        assertNull(LibraryCheck.findExisting("Coração (Ao Vivo)", files))
    }

    @Test
    fun `le streaminfo 24 bit 96 khz`() {
        val info = LibraryCheck.parseStreamInfo(streamInfo(96000, 24, 2, 96000L * 200))
        assertNotNull(info)
        assertEquals(96000, info!!.sampleRate)
        assertEquals(24, info.bitsPerSample)
        assertEquals(2, info.channels)
        assertEquals(200.0, info.seconds, 0.01)
    }

    @Test
    fun `classifica arquivos quebrados`() {
        val ok = streamInfo(44100, 16, 2, 44100L * 180)
        assertEquals(LibraryCheck.Problem.OK, LibraryCheck.classify(5_000_000, ok))
        assertEquals(LibraryCheck.Problem.EMPTY, LibraryCheck.classify(0, ok))
        assertEquals(LibraryCheck.Problem.TOO_SMALL, LibraryCheck.classify(1000, ok))
        assertEquals(LibraryCheck.Problem.NOT_FLAC, LibraryCheck.classify(5_000_000, "ID3\u0004".toByteArray() + ByteArray(40)))
    }

    @Test
    fun `agrupa duplicatas na mesma pasta`() {
        val groups = LibraryCheck.duplicateGroups(
            listOf("A/B/Coracao.flac", "A/B/Coração (feat. X).flac", "A/B/Coração (Ao Vivo).flac", "A/C/Coracao.flac"),
        )
        assertEquals(1, groups.size)
        assertEquals(2, groups[0].size)
    }

    @Test
    fun `qualidade existente suficiente evita novo download`() {
        val cd = LibraryCheck.FlacInfo(44100, 16, 2, 1)
        assertTrue(LibraryCheck.existingIsAdequate(cd, 16, 44100))
        assertFalse(LibraryCheck.existingIsAdequate(cd, 24, 96000))
        assertFalse(LibraryCheck.existingIsAdequate(null, 16, 44100))
    }

    private fun tones(topHz: Int, sr: Int = 44100): FloatArray {
        val rnd = java.util.Random(1)
        val freqs = (100 until topHz step 50).map { it.toDouble() to rnd.nextDouble() * 6.28 }
        return FloatArray(sr * 2) { i ->
            val t = i.toDouble() / sr
            (freqs.sumOf { (f, ph) -> kotlin.math.sin(2 * Math.PI * f * t + ph) } / freqs.size).toFloat()
        }
    }

    @Test
    fun `espectro cheio e lossless genuino`() {
        val r = LibraryCheck.spectralCheck(tones(21000), 44100)
        assertTrue(r.cutoffKhz >= 19.5)
        assertFalse(r.suspicious)
    }

    @Test
    fun `corte em 15 khz e suspeito de conversao`() {
        val r = LibraryCheck.spectralCheck(tones(15000), 44100)
        assertTrue(r.suspicious)
    }
}
