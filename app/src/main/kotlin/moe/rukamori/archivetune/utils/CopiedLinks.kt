package moe.rukamori.archivetune.utils

import java.net.URI
import java.util.Locale

/**
 * Finds, in copied text, a link this app can open itself (the same YouTube / YouTube Music
 * link shapes that [IntentParser] routes: watch, youtu.be, playlist, browse, channel).
 * Pure Kotlin so it can be unit tested without Android.
 */
object CopiedLinks {
    enum class Kind { SONG, PLAYLIST, ALBUM, ARTIST }

    data class Found(val url: String, val kind: Kind)

    private val URL_RE = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val YT_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be")
    private const val MAX_TEXT = 4000

    fun find(text: String?): Found? {
        if (text.isNullOrBlank() || text.length > MAX_TEXT) return null
        for (match in URL_RE.findAll(text)) {
            val url = match.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}')
            val uri = runCatching { URI(url) }.getOrNull() ?: continue
            val host = uri.host?.lowercase(Locale.US) ?: continue
            if (host !in YT_HOSTS) continue
            val path = uri.path.orEmpty()
            val query = parseQuery(uri.rawQuery)
            val kind = when {
                host == "youtu.be" -> if (path.trim('/').isNotEmpty()) Kind.SONG else null
                path == "/watch" || path == "/watch/" ->
                    when {
                        !query["v"].isNullOrBlank() -> Kind.SONG
                        !query["list"].isNullOrBlank() -> Kind.PLAYLIST
                        else -> null
                    }
                path == "/playlist" || path == "/playlist/" -> if (!query["list"].isNullOrBlank()) Kind.PLAYLIST else null
                path.startsWith("/browse/") -> if (lastSegment(path) != null) Kind.ALBUM else null
                path.startsWith("/channel/") || path.startsWith("/c/") -> if (lastSegment(path) != null) Kind.ARTIST else null
                else -> null
            }
            if (kind != null) return Found(url, kind)
        }
        return null
    }

    private fun lastSegment(path: String): String? =
        path.split('/').filter { it.isNotEmpty() }.takeIf { it.size >= 2 }?.last()

    private fun parseQuery(raw: String?): Map<String, String> =
        raw.orEmpty().split('&').mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else part.substring(0, i) to part.substring(i + 1)
        }.toMap()
}
