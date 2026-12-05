package com.zeroplayer.tidalsync

import java.text.Normalizer

/**
 * Normalização e detecção de duplicatas da biblioteca.
 * Portado do ZeroMusic (flacMatcher.ts / duplicateCleaner.ts), sem dependências de rede.
 */
object LibraryDedup {
    private val SUFFIXES =
        listOf(
            Regex(
                """\s*[(\[]\s*((\d{4}\s+)?remaster(ed)?(\s+\d{4})?|deluxe(\s+edition)?|radio\s+edit|album\s+version|single\s+version|feat\.?[^)\]]*|ft\.?[^)\]]*|explicit|clean|bonus\s+track)\s*[)\]]""",
                RegexOption.IGNORE_CASE,
            ),
            Regex(
                """\s*-\s*((\d{4}\s+)?remaster(ed)?(\s+\d{4})?|radio\s+edit|single\s+version|album\s+version|deluxe|mono|stereo)\s*$""",
                RegexOption.IGNORE_CASE,
            ),
        )

    /** Sem acentos, minúsculas, só letras/números e espaços simples. */
    fun norm(input: String): String =
        Normalizer
            .normalize(input, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** Remove sufixos encadeados como "(Remastered 2011)", "(feat. X)", "- Radio Edit". */
    fun stripChainedSuffixes(title: String): String {
        var current = title.trim()
        var previous = ""
        var guard = 0
        while (current != previous && guard < 6) {
            previous = current
            for (p in SUFFIXES) current = p.replace(current, "").trim()
            guard++
        }
        return current
    }

    /** Chave "artista|título" normalizada; vazia se faltar um dos dois. */
    fun dedupKey(
        artist: String,
        title: String,
    ): String {
        val t = norm(stripChainedSuffixes(title))
        val a = norm(artist)
        return if (t.isEmpty() || a.isEmpty()) "" else "$a|$t"
    }

    /** Interpreta "Artista - Título" de nomes de arquivo; sem hífen devolve artista vazio. */
    fun splitFileName(name: String): Pair<String, String> {
        val clean = name.replace(Regex("^\\d{1,3}[.\\-\\s]+\\s*"), "")
        val idx = clean.indexOf(" - ")
        return if (idx > 0) clean.substring(0, idx).trim() to clean.substring(idx + 3).trim() else "" to clean.trim()
    }

    data class Item(
        val id: String,
        val artist: String,
        val title: String,
        val extension: String,
        val sizeBytes: Long,
        val bitDepth: Int = 0,
        val sampleRateHz: Int = 0,
    )

    data class Group(
        val key: String,
        val keep: Item,
        val remove: List<Item>,
    ) {
        val savedBytes: Long get() = remove.sumOf { it.sizeBytes }
    }

    /** Pontuação: formato sem perdas vence, depois profundidade/taxa, depois tamanho. */
    fun quality(item: Item): Long {
        val format =
            when (item.extension.lowercase()) {
                "flac", "wav", "aiff", "alac" -> 4L
                "m4a" -> 2L
                "mp3" -> 1L
                else -> 0L
            }
        val hires = if (item.bitDepth > 16 || item.sampleRateHz > 48_000) 1L else 0L
        return format * 1_000_000_000_000L + hires * 100_000_000_000L + minOf(item.sizeBytes, 99_000_000_000L)
    }

    /** Agrupa itens iguais e mantém a melhor cópia de cada grupo. Itens sem artista ou título são ignorados. */
    fun plan(items: List<Item>): List<Group> =
        items
            .filter { dedupKey(it.artist, it.title).isNotEmpty() }
            .groupBy { dedupKey(it.artist, it.title) }
            .filterValues { it.size > 1 }
            .map { (key, list) ->
                val sorted = list.sortedByDescending(::quality)
                Group(key, sorted.first(), sorted.drop(1))
            }.sortedBy { it.key }
}
