package com.zeroplayer.tidalsync

/** Arquivo de áudio já existente no computador. */
data class LocalFile(
    val path: String,
    val artist: String,
    val title: String,
    val extension: String,
    val durationMs: Long? = null,
)

data class LocalMatch(
    val source: SourceTrack,
    val file: LocalFile?,
    val confidence: Double,
    val notes: List<String> = emptyList(),
)

/**
 * Liga as faixas de uma playlist (Spotify) aos arquivos FLAC/MP3 que a pessoa já tem.
 * Combina a chave normalizada do ZeroMusic (artista|título) com a pontuação do [TrackMatcher].
 * Se houver mais de uma cópia, prefere a de melhor qualidade (FLAC antes de MP3).
 */
object LocalMatcher {
    const val ACCEPT = 0.85

    private fun formatRank(ext: String): Int =
        when (ext.lowercase()) {
            "flac", "wav", "aiff", "alac" -> 3
            "m4a" -> 2
            "mp3" -> 1
            else -> 0
        }

    fun match(
        tracks: List<SourceTrack>,
        files: List<LocalFile>,
    ): List<LocalMatch> {
        val byKey = files.groupBy { LibraryDedup.dedupKey(it.artist, it.title) }.filterKeys { it.isNotEmpty() }
        return tracks.map { t ->
            val key = LibraryDedup.dedupKey(t.artists.joinToString(" "), t.title)
            val exact = byKey[key] ?: byKey[LibraryDedup.dedupKey(t.artists.firstOrNull().orEmpty(), t.title)]
            if (exact != null) {
                val best = exact.maxWith(compareBy({ formatRank(it.extension) }, { it.path.length * -1 }))
                return@map LocalMatch(t, best, 1.0, listOf("título e artista iguais"))
            }
            var best: LocalFile? = null
            var bestScore = 0.0
            for (f in files) {
                val artist = TrackMatcher.artistSimilarity(t.artists, listOf(f.artist))
                val title = TrackMatcher.titleSimilarity(t.title, f.title)
                // Versões diferentes (ao vivo, remix...) não contam como a mesma faixa.
                if (TrackMatcher.versionTags(t.title) != TrackMatcher.versionTags(f.title)) continue
                val duration = TrackMatcher.durationScore(t.durationMs, f.durationMs)
                val score = title * 0.55 + artist * 0.35 + duration * 0.10
                val better = score > bestScore || (score == bestScore && best != null && formatRank(f.extension) > formatRank(best.extension))
                if (title >= 0.85 && artist >= 0.6 && better) {
                    best = f
                    bestScore = score
                }
            }
            if (best != null && bestScore >= ACCEPT) {
                LocalMatch(t, best, bestScore, listOf("parecido, confira o nome"))
            } else {
                LocalMatch(t, null, 0.0, emptyList())
            }
        }
    }

    /** Playlist .m3u8 (UTF-8) com os arquivos encontrados, na ordem da playlist. */
    fun m3u8(
        name: String,
        matches: List<LocalMatch>,
    ): String =
        buildString {
            appendLine("#EXTM3U")
            if (name.isNotBlank()) appendLine("#PLAYLIST:$name")
            matches.filter { it.file != null }.sortedBy { it.source.position }.forEach { m ->
                val secs = ((m.source.durationMs ?: m.file!!.durationMs ?: 1_000L) / 1000).coerceAtLeast(1)
                appendLine("#EXTINF:$secs,${m.source.artists.joinToString(", ")} - ${m.source.title}")
                appendLine(m.file!!.path)
            }
        }

    /** Remove da lista de candidatas o que a biblioteca já tem (por ISRC ou artista|título). */
    fun missing(
        candidates: List<SourceTrack>,
        owned: List<SourceTrack>,
    ): List<SourceTrack> {
        val keys = HashSet<String>()
        for (o in owned) {
            o.isrc?.takeIf { it.isNotBlank() }?.let { keys += "isrc:${it.trim().uppercase()}" }
            LibraryDedup.dedupKey(o.artists.joinToString(" "), o.title).takeIf { it.isNotEmpty() }?.let { keys += "ta:$it" }
        }
        return candidates.filter { c ->
            val ks =
                listOfNotNull(
                    c.isrc?.takeIf { it.isNotBlank() }?.let { "isrc:${it.trim().uppercase()}" },
                    LibraryDedup.dedupKey(c.artists.joinToString(" "), c.title).takeIf { it.isNotEmpty() }?.let { "ta:$it" },
                )
            ks.none { it in keys }
        }
    }
}

/** Utilitários de nomes de arquivo e capas (portados do ZeroMusic). */
object FileNames {
    private val RESERVED = setOf("CON", "PRN", "AUX", "NUL") + (1..9).map { "COM$it" } + (1..9).map { "LPT$it" }

    /** Nome seguro para Windows e Unix. */
    fun sanitize(input: String): String {
        if (input.isBlank()) return "track"
        var name =
            input
                .trim()
                .replace(Regex("[<>:\"/\\\\|?*\\u0000-\\u001F\\u007F]"), "_")
                .replace(Regex("\\s+"), " ")
                .trim()
                .replace(Regex("[.\\s]+$"), "")
        if (name.isEmpty()) return "track"
        if (name.substringBefore('.').uppercase() in RESERVED) name = "_$name"
        return name.take(180)
    }

    /** URL pública da capa de um álbum do TIDAL a partir do UUID que a API informa. */
    fun tidalCoverUrl(
        coverUuid: String?,
        size: String = "640x640",
    ): String = if (coverUuid.isNullOrBlank()) "" else "https://resources.tidal.com/images/${coverUuid.replace('-', '/')}/$size.jpg"
}
