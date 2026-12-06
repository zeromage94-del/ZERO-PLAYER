package moe.rukamori.archivetune.download

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Grava metadados em FLAC nativo sem tocar no áudio (Kotlin puro, sem dependências Android).
 *
 * Reescreve só o cabeçalho: STREAMINFO, SEEKTABLE, CUESHEET e APPLICATION são copiados como estão,
 * o bloco VORBIS_COMMENT é mesclado (tags da fonte são mantidas; só campos vazios são preenchidos),
 * uma capa (PICTURE tipo 3) é adicionada quando o arquivo não tem nenhuma, e os quadros de áudio são
 * copiados byte a byte. Nunca inventa valores: campos vazios não são gravados.
 */
object FlacMetadataWriter {
    private const val TYPE_STREAMINFO = 0
    private const val TYPE_PADDING = 1
    private const val TYPE_VORBIS_COMMENT = 4
    private const val TYPE_PICTURE = 6
    private const val MAX_BLOCK = 0xFFFFFF
    private const val PADDING_BYTES = 4096

    class InvalidFlacException(message: String) : Exception(message)

    data class Tags(
        val title: String? = null,
        val artists: List<String> = emptyList(),
        val album: String? = null,
        val albumArtist: String? = null,
        val date: String? = null,
        val trackNumber: String? = null,
        val trackTotal: String? = null,
        val discNumber: String? = null,
        val genre: String? = null,
        val isrc: String? = null,
        val comment: String? = null,
    ) {
        /** Pares (CHAVE, valor) não vazios, no padrão Vorbis Comment. Vários artistas = várias tags ARTIST. */
        fun toComments(): List<Pair<String, String>> {
            val out = mutableListOf<Pair<String, String>>()
            fun add(key: String, v: String?) {
                val s = v?.trim().orEmpty()
                if (s.isNotEmpty() && s != "0") out += key to s
            }
            add("TITLE", title)
            artists.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { out += "ARTIST" to it }
            add("ALBUM", album)
            add("ALBUMARTIST", albumArtist)
            add("DATE", date)
            add("TRACKNUMBER", trackNumber)
            add("TRACKTOTAL", trackTotal)
            add("DISCNUMBER", discNumber)
            add("GENRE", genre)
            add("ISRC", isrc?.uppercase()?.filter { it.isLetterOrDigit() }?.takeIf { ISRC_RE.matches(it) })
            add("COMMENT", comment)
            return out
        }
    }

    private val ISRC_RE = Regex("^[A-Z]{2}[A-Z0-9]{3}\\d{7}$")

    private class Block(val type: Int, val data: ByteArray)

    /** Lê os blocos de metadados; o stream fica posicionado no primeiro quadro de áudio. */
    private fun readBlocks(input: InputStream): List<Block> {
        val magic = input.readExactly(4)
        if (!(magic[0] == 'f'.code.toByte() && magic[1] == 'L'.code.toByte() &&
                magic[2] == 'a'.code.toByte() && magic[3] == 'C'.code.toByte())
        ) {
            throw InvalidFlacException("Não é um FLAC nativo (assinatura fLaC ausente)")
        }
        val blocks = mutableListOf<Block>()
        while (true) {
            val h = input.readExactly(4)
            val last = (h[0].toInt() and 0x80) != 0
            val type = h[0].toInt() and 0x7F
            val len = ((h[1].toInt() and 0xFF) shl 16) or ((h[2].toInt() and 0xFF) shl 8) or (h[3].toInt() and 0xFF)
            if (type == 127) throw InvalidFlacException("Bloco de metadados inválido")
            blocks += Block(type, input.readExactly(len))
            if (last) break
            if (blocks.size > 1024) throw InvalidFlacException("Metadados em excesso")
        }
        if (blocks.firstOrNull()?.type != TYPE_STREAMINFO || blocks.first().data.size != 34) {
            throw InvalidFlacException("STREAMINFO ausente ou inválido")
        }
        return blocks
    }

    /** Comentários Vorbis existentes (chave em maiúsculas). */
    fun parseVorbisComment(data: ByteArray): Pair<String, List<Pair<String, String>>> {
        var p = 0
        fun le32(): Int {
            if (p + 4 > data.size) throw InvalidFlacException("VORBIS_COMMENT truncado")
            val v = (data[p].toInt() and 0xFF) or ((data[p + 1].toInt() and 0xFF) shl 8) or
                ((data[p + 2].toInt() and 0xFF) shl 16) or ((data[p + 3].toInt() and 0xFF) shl 24)
            p += 4
            return v
        }
        fun str(n: Int): String {
            if (n < 0 || p + n > data.size) throw InvalidFlacException("VORBIS_COMMENT truncado")
            val s = String(data, p, n, Charsets.UTF_8)
            p += n
            return s
        }
        val vendor = str(le32())
        val count = le32()
        val out = mutableListOf<Pair<String, String>>()
        repeat(count.coerceIn(0, 10_000)) {
            val kv = str(le32())
            val i = kv.indexOf('=')
            if (i > 0) out += kv.substring(0, i).uppercase() to kv.substring(i + 1)
        }
        return vendor to out
    }

    fun buildVorbisComment(vendor: String, comments: List<Pair<String, String>>): ByteArray {
        val bos = ByteArrayOutputStream()
        fun le32(v: Int) {
            bos.write(v and 0xFF); bos.write((v ushr 8) and 0xFF); bos.write((v ushr 16) and 0xFF); bos.write((v ushr 24) and 0xFF)
        }
        val vb = vendor.toByteArray(Charsets.UTF_8)
        le32(vb.size); bos.write(vb)
        le32(comments.size)
        for ((k, v) in comments) {
            val b = "$k=$v".toByteArray(Charsets.UTF_8)
            le32(b.size); bos.write(b)
        }
        return bos.toByteArray()
    }

    fun imageMime(data: ByteArray): String? = when {
        data.size > 3 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte() && data[2] == 0xFF.toByte() -> "image/jpeg"
        data.size > 8 && data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte() && data[2] == 'N'.code.toByte() -> "image/png"
        else -> null
    }

    fun buildPicture(image: ByteArray): ByteArray? {
        val mime = imageMime(image) ?: return null
        val bos = ByteArrayOutputStream()
        fun be32(v: Int) {
            bos.write((v ushr 24) and 0xFF); bos.write((v ushr 16) and 0xFF); bos.write((v ushr 8) and 0xFF); bos.write(v and 0xFF)
        }
        be32(3) // capa frontal
        val m = mime.toByteArray(Charsets.US_ASCII)
        be32(m.size); bos.write(m)
        val d = "Cover".toByteArray(Charsets.UTF_8)
        be32(d.size); bos.write(d)
        be32(0); be32(0); be32(24); be32(0) // largura/altura desconhecidas são permitidas (0)
        be32(image.size); bos.write(image)
        return bos.toByteArray().takeIf { it.size <= MAX_BLOCK }
    }

    /** Resultado da reescrita: campos gravados e se a capa foi adicionada. */
    data class Result(val writtenKeys: List<String>, val coverAdded: Boolean, val audioBytes: Long)

    /**
     * Copia [input] (FLAC nativo) para [output] com os metadados mesclados.
     * Lança [InvalidFlacException] se a entrada não for FLAC nativo — nada deve ser salvo nesse caso.
     */
    fun rewrite(input: InputStream, output: OutputStream, tags: Tags, cover: ByteArray? = null): Result {
        val blocks = readBlocks(input)
        val existingVc = blocks.firstOrNull { it.type == TYPE_VORBIS_COMMENT }
        val (vendor, existing) = existingVc?.let { parseVorbisComment(it.data) } ?: ("Zero Player" to emptyList())
        val existingKeys = existing.filter { it.second.isNotBlank() }.map { it.first }.toSet()
        val additions = tags.toComments().filter { (k, _) -> k !in existingKeys }
        val merged = existing + additions
        val hasPicture = blocks.any { it.type == TYPE_PICTURE }
        val picture = if (!hasPicture && cover != null) buildPicture(cover) else null

        val kept = blocks.filter { it.type != TYPE_VORBIS_COMMENT && it.type != TYPE_PADDING }
        val vcData = buildVorbisComment(vendor, merged)
        if (vcData.size > MAX_BLOCK) throw InvalidFlacException("Tags grandes demais")
        val outBlocks = mutableListOf<Block>()
        outBlocks += kept.first() // STREAMINFO sempre primeiro
        outBlocks += Block(TYPE_VORBIS_COMMENT, vcData)
        outBlocks += kept.drop(1)
        if (picture != null) outBlocks += Block(TYPE_PICTURE, picture)
        outBlocks += Block(TYPE_PADDING, ByteArray(PADDING_BYTES))

        output.write(byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte()))
        outBlocks.forEachIndexed { i, b ->
            val last = i == outBlocks.lastIndex
            output.write((if (last) 0x80 else 0) or (b.type and 0x7F))
            output.write((b.data.size ushr 16) and 0xFF)
            output.write((b.data.size ushr 8) and 0xFF)
            output.write(b.data.size and 0xFF)
            output.write(b.data)
        }
        val audio = input.copyTo(output, 64 * 1024)
        output.flush()
        if (audio <= 0L) throw InvalidFlacException("FLAC sem quadros de áudio")
        return Result(additions.map { it.first }.distinct(), picture != null, audio)
    }

    private fun InputStream.readExactly(n: Int): ByteArray {
        val buf = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = read(buf, read, n - read)
            if (r < 0) throw EOFException("Fim inesperado do arquivo FLAC")
            read += r
        }
        return buf
    }

    /** Tipo real do conteúdo pelos primeiros bytes (para não chamar de FLAC o que não é). */
    fun sniffContainer(header: ByteArray): String = when {
        header.size >= 4 && header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte() -> "flac"
        header.size >= 8 && header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte() -> "m4a"
        header.size >= 4 && header[0] == 'O'.code.toByte() && header[1] == 'g'.code.toByte() &&
            header[2] == 'g'.code.toByte() && header[3] == 'S'.code.toByte() -> "ogg"
        header.size >= 3 && header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte() -> "mp3"
        header.size >= 2 && header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0 -> "mp3"
        else -> "desconhecido"
    }
}
