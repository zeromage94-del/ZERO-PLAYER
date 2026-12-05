package com.zeroplayer.tidalsync

/** Converte durações ISO 8601 usadas pela API do TIDAL (ex.: "PT3M5S", "PT1H2M3.5S") em milissegundos. */
object IsoDuration {
    private val PATTERN =
        Regex("""^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?)?$""", RegexOption.IGNORE_CASE)

    fun toMillis(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        val m = PATTERN.matchEntire(value.trim()) ?: return null
        val days = m.groupValues[1].toLongOrNull() ?: 0L
        val hours = m.groupValues[2].toLongOrNull() ?: 0L
        val minutes = m.groupValues[3].toLongOrNull() ?: 0L
        val seconds = m.groupValues[4].toDoubleOrNull() ?: 0.0
        if (m.groupValues.drop(1).all { it.isEmpty() }) return null
        return ((days * 86_400 + hours * 3_600 + minutes * 60) * 1_000) + Math.round(seconds * 1_000)
    }
}
