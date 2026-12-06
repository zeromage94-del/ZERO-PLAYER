package moe.rukamori.archivetune.download

import java.text.Normalizer

/**
 * Regras puras (sem Android) para evitar downloads repetidos e verificar a biblioteca.
 * Portadas do Zero Music para Windows (library_tools.py) para as duas versões decidirem igual.
 */
object LibraryCheck {
    private val FEAT = Regex("""[\(\[]\s*(feat\.?|ft\.?|featuring|com|part\.?)\s[^\)\]]*[\)\]]|\s+(feat\.?|ft\.?|featuring)\s.*$""", RegexOption.IGNORE_CASE)
    private val BRACKETS = Regex("""[\(\[][^\)\]]*[\)\]]""")
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val MARKS = Regex("""\p{Mn}+""")

    /** Etiquetas que tornam duas faixas DIFERENTES (remaster ≠ original, ao vivo ≠ estúdio). */
    private val VERSION_TAGS = linkedMapOf(
        "remaster" to Regex("""remaster""", RegexOption.IGNORE_CASE),
        "live" to Regex("""\blive\b|ao vivo|en vivo""", RegexOption.IGNORE_CASE),
        "acoustic" to Regex("""acoustic|ac[uú]stic""", RegexOption.IGNORE_CASE),
        "remix" to Regex("""\bremix\b|\bmix\)""", RegexOption.IGNORE_CASE),
        "instrumental" to Regex("""instrumental""", RegexOption.IGNORE_CASE),
        "deluxe" to Regex("""deluxe""", RegexOption.IGNORE_CASE),
        "explicit" to Regex("""explicit""", RegexOption.IGNORE_CASE),
        "clean" to Regex("""\bclean\b""", RegexOption.IGNORE_CASE),
        "radio" to Regex("""radio edit""", RegexOption.IGNORE_CASE),
        "demo" to Regex("""\bdemo\b""", RegexOption.IGNORE_CASE),
    )

    private fun fold(s: String): String =
        MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase()

    /** Chave de comparação: sem acento, sem "feat.", sem parênteses, só letras e números. */
    fun normalizedKey(title: String): String {
        val base = BRACKETS.replace(FEAT.replace(title, ""), " ")
        return NON_WORD.replace(fold(base), " ").trim()
    }

    fun versionTags(title: String): Set<String> =
        VERSION_TAGS.filterValues { it.containsMatchIn(title) }.keys

    fun sameTrack(a: String, b: String): Boolean =
        normalizedKey(a).isNotEmpty() && normalizedKey(a) == normalizedKey(b) && versionTags(a) == versionTags(b)

    /** Procura entre os nomes de arquivo já existentes um que seja a mesma faixa. */
    fun findExisting(title: String, fileNames: Collection<String>): String? =
        fileNames.firstOrNull { name ->
            val stem = name.substringBeforeLast('.')
            name.endsWith(".flac", ignoreCase = true) && sameTrack(title, stem)
        }

    enum class Problem { OK, EMPTY, TOO_SMALL, NOT_FLAC, BAD_STREAMINFO }

    data class FlacInfo(val sampleRate: Int, val bitsPerSample: Int, val channels: Int, val totalSamples: Long) {
        val seconds: Double get() = if (sampleRate > 0) totalSamples.toDouble() / sampleRate else 0.0
        val label: String get() = "$bitsPerSample-bit / ${"%.1f".format(sampleRate / 1000.0)} kHz"
    }

    /** Lê o bloco STREAMINFO (primeiros 42 bytes). Não decodifica o áudio. */
    fun parseStreamInfo(header: ByteArray): FlacInfo? {
        if (header.size < 42 || header[0] != 'f'.code.toByte() || header[1] != 'L'.code.toByte() ||
            header[2] != 'a'.code.toByte() || header[3] != 'C'.code.toByte()
        ) return null
        if ((header[4].toInt() and 0x7F) != 0) return null // primeiro bloco precisa ser STREAMINFO
        val b = IntArray(42) { header[it].toInt() and 0xFF }
        val o = 8 + 10 // depois do cabeçalho do bloco + min/max block/frame size
        val sampleRate = (b[o] shl 12) or (b[o + 1] shl 4) or (b[o + 2] shr 4)
        val channels = ((b[o + 2] shr 1) and 0x07) + 1
        val bits = (((b[o + 2] and 0x01) shl 4) or (b[o + 3] shr 4)) + 1
        val total = ((b[o + 3] and 0x0F).toLong() shl 32) or (b[o + 4].toLong() shl 24) or
            (b[o + 5].toLong() shl 16) or (b[o + 6].toLong() shl 8) or b[o + 7].toLong()
        if (sampleRate !in 8000..768000 || bits !in 4..32) return null
        return FlacInfo(sampleRate, bits, channels, total)
    }

    fun classify(size: Long, header: ByteArray): Problem = when {
        size <= 0L -> Problem.EMPTY
        size < 64 * 1024 -> Problem.TOO_SMALL
        header.size < 4 || String(header, 0, 4, Charsets.ISO_8859_1) != "fLaC" -> Problem.NOT_FLAC
        parseStreamInfo(header) == null -> Problem.BAD_STREAMINFO
        else -> Problem.OK
    }

    /** Arquivo saudável já existente? Um arquivo quebrado não deve impedir um novo download. */
    fun isHealthy(size: Long, header: ByteArray): Boolean = classify(size, header) == Problem.OK

    /** Agrupa nomes (com caminho) que representam a mesma faixa: duplicatas. */
    fun duplicateGroups(paths: Collection<String>): List<List<String>> =
        paths.groupBy { p ->
            val stem = p.substringAfterLast('/').substringBeforeLast('.')
            val dir = p.substringBeforeLast('/', "")
            dir.lowercase() + "|" + normalizedKey(stem) + "|" + versionTags(stem).sorted().joinToString(",")
        }.values.filter { it.size > 1 }

    /**
     * Qualidade pedida já atendida? Evita baixar de novo quando o arquivo existente é igual
     * ou melhor; só baixa de novo se pediram mais do que o arquivo tem.
     */
    fun existingIsAdequate(existing: FlacInfo?, requestedBits: Int, requestedRate: Int): Boolean =
        existing != null && existing.bitsPerSample >= requestedBits && existing.sampleRate >= requestedRate
}
