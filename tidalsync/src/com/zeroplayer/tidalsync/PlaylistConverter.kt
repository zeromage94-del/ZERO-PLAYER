package com.zeroplayer.tidalsync

/**
 * Encontra no TIDAL as faixas de uma playlist de origem.
 *
 * 1. Busca em lote por ISRC (20 por chamada).
 * 2. Se o ISRC não bate com segurança, consulta todas as edições com aquele ISRC.
 * 3. Sem ISRC (ou sem resultado), busca por "título artista" e pontua.
 */
class PlaylistConverter(
    private val catalog: TidalCatalog,
) {
    private val isrcCache = mutableMapOf<String, List<TidalTrack>>()

    suspend fun match(
        tracks: List<SourceTrack>,
        onProgress: (ConversionProgress) -> Unit = {},
    ): List<TrackMatch> {
        val total = tracks.size
        val results = arrayOfNulls<TrackMatch>(total)
        var matched = 0
        var review = 0
        var notFound = 0
        var processed = 0

        fun record(
            index: Int,
            match: TrackMatch,
        ) {
            results[index] = match
            processed++
            when (match.status) {
                MatchStatus.MATCHED -> matched++
                MatchStatus.REVIEW -> review++
                MatchStatus.NOT_FOUND -> notFound++
            }
            onProgress(ConversionProgress(processed, total, matched, review, notFound, match.source.title))
        }

        // 1) ISRC em lote
        val withIsrc = tracks.withIndex().filter { !it.value.isrc.isNullOrBlank() }
        val missing = withIsrc.map { it.value.isrc!!.trim().uppercase() }.filter { it !in isrcCache }.distinct()
        if (missing.isNotEmpty()) {
            val found = catalog.tracksByIsrc(missing)
            missing.forEach { isrc -> isrcCache[isrc] = found[isrc].orEmpty() }
        }

        val pending = mutableListOf<IndexedValue<SourceTrack>>()
        for ((index, source) in withIsrc) {
            val isrc = source.isrc!!.trim().uppercase()
            var candidates = isrcCache[isrc].orEmpty()
            if (candidates.isEmpty()) {
                pending += IndexedValue(index, source)
                continue
            }
            var result = TrackMatcher.pick(source, candidates, MatchMethod.ISRC)
            if (result.status != MatchStatus.MATCHED) {
                // Pode haver outra edição com o mesmo ISRC que combine melhor.
                candidates = runCatching { catalog.allTracksForIsrc(isrc) }.getOrDefault(emptyList()) + candidates
                isrcCache[isrc] = candidates.distinctBy { it.id }
                result = TrackMatcher.pick(source, candidates, MatchMethod.ISRC)
            }
            if (result.status == MatchStatus.NOT_FOUND) pending += IndexedValue(index, source) else record(index, result)
        }

        // 2) Sem ISRC ou sem resultado por ISRC: busca textual
        pending += tracks.withIndex().filter { it.value.isrc.isNullOrBlank() }
        for ((index, source) in pending.sortedBy { it.index }) {
            val query = listOf(source.title, source.artists.firstOrNull().orEmpty()).joinToString(" ").trim()
            val candidates = runCatching { catalog.searchTracks(query) }.getOrDefault(emptyList())
            val result = TrackMatcher.pick(source, candidates, MatchMethod.SEARCH)
            record(
                index,
                if (!source.isrc.isNullOrBlank() && result.status != MatchStatus.NOT_FOUND) {
                    // ISRC da origem não existe no TIDAL: nunca aceitar automaticamente.
                    result.copy(status = MatchStatus.REVIEW, notes = result.notes + "ISRC da origem não está no TIDAL")
                } else {
                    result
                },
            )
        }

        return results.map { it!! }
    }

    /** Cria a playlist no TIDAL com as faixas escolhidas, na ordem original, sem repetir. */
    suspend fun createTidalPlaylist(
        name: String,
        description: String,
        selected: List<TrackMatch>,
        onProgress: (added: Int, total: Int) -> Unit = { _, _ -> },
    ): String {
        val ids =
            selected
                .sortedBy { it.source.position }
                .mapNotNull { it.tidal?.id }
                .distinct()
        require(ids.isNotEmpty()) { "Nenhuma faixa selecionada." }
        val playlistId = catalog.createPlaylist(name, description)
        catalog.addTracksToPlaylist(playlistId, ids) { added -> onProgress(added, ids.size) }
        return playlistId
    }
}
