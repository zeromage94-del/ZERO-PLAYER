package moe.rukamori.archivetune.download

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class FlacMetadataWriterTest {
    private fun res(name: String): ByteArray =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("flac/$name")) { "fixture $name" }.readBytes()

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(64) +
        byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    /** Lê (tipo, dados) de cada bloco e devolve também o deslocamento do primeiro quadro de áudio. */
    private fun blocks(flac: ByteArray): Pair<List<Pair<Int, ByteArray>>, Int> {
        var p = 4
        val out = mutableListOf<Pair<Int, ByteArray>>()
        while (true) {
            val last = (flac[p].toInt() and 0x80) != 0
            val type = flac[p].toInt() and 0x7F
            val len = ((flac[p + 1].toInt() and 0xFF) shl 16) or ((flac[p + 2].toInt() and 0xFF) shl 8) or (flac[p + 3].toInt() and 0xFF)
            out += type to flac.copyOfRange(p + 4, p + 4 + len)
            p += 4 + len
            if (last) break
        }
        return out to p
    }

    @Test
    fun `tags and cover are written and audio frames stay byte-identical`() {
        val src = res("tone_24bit.flac")
        val (srcBlocks, srcAudio) = blocks(src)
        val out = ByteArrayOutputStream()
        val result = FlacMetadataWriter.rewrite(
            ByteArrayInputStream(src), out,
            FlacMetadataWriter.Tags(
                title = "Song", artists = listOf("Main", "Guest"), album = "Album", date = "2021",
                isrc = "us-abc-21-00001", trackNumber = "3",
            ),
            jpeg,
        )
        val dst = out.toByteArray()
        val (dstBlocks, dstAudio) = blocks(dst)
        assertArrayEquals(srcBlocks.first().second, dstBlocks.first().second) // STREAMINFO intacto
        assertEquals(0, dstBlocks.first().first)
        assertArrayEquals(src.copyOfRange(srcAudio, src.size), dst.copyOfRange(dstAudio, dst.size)) // áudio idêntico
        val vc = FlacMetadataWriter.parseVorbisComment(dstBlocks.first { it.first == 4 }.second).second
        assertTrue("TITLE" to "Song" in vc)
        assertEquals(listOf("Main", "Guest"), vc.filter { it.first == "ARTIST" }.map { it.second })
        assertTrue("ISRC" to "USABC2100001" in vc)
        assertTrue("DATE" to "2021" in vc)
        assertTrue(dstBlocks.any { it.first == 6 })
        assertTrue(result.coverAdded)
        assertEquals(src.size - srcAudio, dst.size - dstAudio)
    }

    @Test
    fun `existing source tags are kept and only missing ones are filled`() {
        val src = res("tagged.flac")
        val out = ByteArrayOutputStream()
        val r = FlacMetadataWriter.rewrite(
            ByteArrayInputStream(src), out,
            FlacMetadataWriter.Tags(title = "Other", artists = listOf("Other"), album = "New Album"),
        )
        val vc = FlacMetadataWriter.parseVorbisComment(blocks(out.toByteArray()).first.first { it.first == 4 }.second).second
        assertEquals(listOf("Source Title"), vc.filter { it.first == "TITLE" }.map { it.second })
        assertEquals(listOf("Src Artist"), vc.filter { it.first == "ARTIST" }.map { it.second })
        assertTrue("ALBUM" to "New Album" in vc)
        assertEquals(listOf("ALBUM"), r.writtenKeys)
    }

    @Test
    fun `rewriting twice is stable and adds no second picture`() {
        val once = ByteArrayOutputStream().also {
            FlacMetadataWriter.rewrite(ByteArrayInputStream(res("tone_24bit.flac")), it, FlacMetadataWriter.Tags(title = "A"), jpeg)
        }.toByteArray()
        val twice = ByteArrayOutputStream().also {
            FlacMetadataWriter.rewrite(ByteArrayInputStream(once), it, FlacMetadataWriter.Tags(title = "A"), jpeg)
        }.toByteArray()
        assertEquals(1, blocks(twice).first.count { it.first == 6 })
        assertArrayEquals(once, twice)
    }

    @Test
    fun `non flac input is rejected so nothing is saved as flac`() {
        val mp4 = byteArrayOf(0, 0, 0, 0x20, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()) + ByteArray(64)
        assertEquals("m4a", FlacMetadataWriter.sniffContainer(mp4))
        try {
            FlacMetadataWriter.rewrite(ByteArrayInputStream(mp4), ByteArrayOutputStream(), FlacMetadataWriter.Tags(title = "x"))
            fail("deveria rejeitar")
        } catch (_: FlacMetadataWriter.InvalidFlacException) {
        }
    }

    @Test
    fun `truncated header is rejected`() {
        val src = res("tone_24bit.flac").copyOf(20)
        try {
            FlacMetadataWriter.rewrite(ByteArrayInputStream(src), ByteArrayOutputStream(), FlacMetadataWriter.Tags())
            fail("deveria rejeitar")
        } catch (_: Exception) {
        }
    }

    @Test
    fun `invalid isrc and blank values are not written`() {
        val c = FlacMetadataWriter.Tags(title = " ", isrc = "nope", artists = listOf("", "A", "A")).toComments()
        assertEquals(listOf("ARTIST" to "A"), c)
        assertFalse(c.any { it.first == "ISRC" })
    }
}
