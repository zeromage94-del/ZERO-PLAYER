package com.zeroplayer.tidalsync

/** Faixa de origem (por exemplo, de uma playlist do Spotify). */
data class SourceTrack(
    val position: Int,
    val title: String,
    val artists: List<String>,
    val album: String? = null,
    val durationMs: Long? = null,
    val isrc: String? = null,
    val coverUrl: String? = null,
    val sourceId: String? = null,
)

/** Faixa do catálogo do TIDAL, como devolvida pela API oficial. */
data class TidalTrack(
    val id: String,
    val title: String,
    val version: String? = null,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val durationMs: Long? = null,
    val isrc: String? = null,
    val explicit: Boolean = false,
    /** Ex.: LOSSLESS, HIRES_LOSSLESS, DOLBY_ATMOS — qualidade que o TIDAL oferece no app oficial. */
    val mediaTags: List<String> = emptyList(),
    val popularity: Double = 0.0,
) {
    val fullTitle: String
        get() = if (version.isNullOrBlank()) title else "$title ($version)"

    val bestQuality: String
        get() =
            when {
                mediaTags.any { it.equals("HIRES_LOSSLESS", true) } -> "Hi-Res FLAC"
                mediaTags.any { it.equals("LOSSLESS", true) } -> "FLAC 16-bit"
                mediaTags.any { it.equals("DOLBY_ATMOS", true) } -> "Dolby Atmos"
                else -> "AAC"
            }
}

enum class MatchStatus {
    /** Correspondência confiável (normalmente por ISRC). */
    MATCHED,

    /** Encontrada, mas com diferenças que merecem revisão (versão, duração...). */
    REVIEW,

    /** Nenhuma correspondência aceitável no TIDAL. */
    NOT_FOUND,
}

enum class MatchMethod { ISRC, SEARCH, NONE }

data class TrackMatch(
    val source: SourceTrack,
    val status: MatchStatus,
    val method: MatchMethod,
    /** 0.0 a 1.0 */
    val confidence: Double,
    val tidal: TidalTrack? = null,
    /** Motivos legíveis (em português) para a decisão. */
    val notes: List<String> = emptyList(),
    val alternatives: List<TidalTrack> = emptyList(),
)

data class ConversionProgress(
    val processed: Int,
    val total: Int,
    val matched: Int,
    val review: Int,
    val notFound: Int,
    val current: String? = null,
) {
    val fraction: Float get() = if (total == 0) 1f else processed.toFloat() / total
}
