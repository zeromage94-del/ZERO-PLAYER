package com.zeroplayer.tidalsync

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Decide qual faixa do TIDAL corresponde a uma faixa de origem.
 *
 * O ISRC é o identificador principal. Mesmo com ISRC igual, a duração e as marcas de versão
 * (ao vivo, remix, acústica...) são conferidas, porque o mesmo ISRC às vezes aparece em
 * relançamentos diferentes. Sem ISRC, usa título, artista e duração.
 */
object TrackMatcher {
    const val MATCHED_THRESHOLD = 0.85
    const val REVIEW_THRESHOLD = 0.60

    enum class VersionTag(val label: String) {
        LIVE("ao vivo"),
        REMIX("remix"),
        ACOUSTIC("acústica"),
        INSTRUMENTAL("instrumental"),
        KARAOKE("karaokê"),
        EDIT("edit"),
        EXTENDED("versão estendida"),
        SPEED("sped up/slowed"),
        DEMO("demo"),
        ACAPELLA("a cappella"),
        COVER("cover"),
        ORCHESTRAL("orquestral"),
    }

    private val TAG_PATTERNS: List<Pair<VersionTag, Regex>> =
        listOf(
            VersionTag.LIVE to Regex("""\b(live|ao vivo|en vivo|en directo|unplugged)\b"""),
            VersionTag.REMIX to Regex("""\b(remix|rmx|bootleg|vip mix|club mix|dub mix)\b"""),
            VersionTag.ACOUSTIC to Regex("""\b(acoustic|acustic[oa]|acustica|acustico)\b"""),
            VersionTag.INSTRUMENTAL to Regex("""\binstrumental\b"""),
            VersionTag.KARAOKE to Regex("""\b(karaoke|backing track)\b"""),
            VersionTag.EDIT to Regex("""\b(radio edit|single edit|edit)\b"""),
            VersionTag.EXTENDED to Regex("""\b(extended|extended mix|versao estendida)\b"""),
            VersionTag.SPEED to Regex("""\b(sped up|speed up|slowed|nightcore)\b"""),
            VersionTag.DEMO to Regex("""\bdemo\b"""),
            VersionTag.ACAPELLA to Regex("""\b(a ?cappella|acapella)\b"""),
            VersionTag.COVER to Regex("""\bcover\b"""),
            VersionTag.ORCHESTRAL to Regex("""\b(orchestral|symphonic|orquestral)\b"""),
        )

    private val FEAT = Regex("""\s*[\(\[]?\s*(feat\.?|ft\.?|featuring|com participacao de)\s+[^\)\]]*[\)\]]?""")
    private val BRACKETS = Regex("""[\(\[][^\)\]]*[\)\]]""")
    private val DASH_SUFFIX = Regex("""\s+-\s+.*$""")
    private val NON_WORD = Regex("""[^\p{L}\p{N}\s]+""")
    private val SPACES = Regex("""\s+""")
    private val ARTIST_SPLIT = Regex("""\s*(?:,|;|&|/| x | e | and | feat\.? | ft\.? | with )\s*""")

    fun normalize(text: String): String {
        val noAccents =
            Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("""\p{Mn}+"""), "")
        return noAccents.lowercase().replace(NON_WORD, " ").replace(SPACES, " ").trim()
    }

    /** Título sem participações, parênteses e sufixos " - Remastered 2011". */
    fun coreTitle(title: String): String =
        normalize(
            title
                .replace(FEAT, " ")
                .replace(BRACKETS, " ")
                .replace(DASH_SUFFIX, " "),
        )

    fun versionTags(vararg parts: String?): Set<VersionTag> {
        val text = normalize(parts.filterNotNull().joinToString(" "))
        if (text.isEmpty()) return emptySet()
        return TAG_PATTERNS.filter { (_, re) -> re.containsMatchIn(text) }.map { it.first }.toSet()
    }

    fun splitArtists(artists: List<String>): Set<String> =
        artists
            .flatMap { normalize(it).split(ARTIST_SPLIT) }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun titleSimilarity(
        a: String,
        b: String,
    ): Double {
        val ca = coreTitle(a)
        val cb = coreTitle(b)
        if (ca.isEmpty() || cb.isEmpty()) return 0.0
        if (ca == cb) return 1.0
        val ta = ca.split(' ').toSet()
        val tb = cb.split(' ').toSet()
        val jaccard = ta.intersect(tb).size.toDouble() / ta.union(tb).size
        return max(jaccard, jaroWinkler(ca, cb))
    }

    fun artistSimilarity(
        a: List<String>,
        b: List<String>,
    ): Double {
        val sa = splitArtists(a)
        val sb = splitArtists(b)
        if (sa.isEmpty() || sb.isEmpty()) return 0.0
        if (sa.intersect(sb).isNotEmpty()) return 1.0
        var best = 0.0
        for (x in sa) for (y in sb) best = max(best, jaroWinkler(x, y))
        return if (best >= 0.92) best else best * 0.6
    }

    fun durationScore(
        a: Long?,
        b: Long?,
    ): Double {
        if (a == null || b == null || a <= 0 || b <= 0) return 0.7
        val diff = abs(a - b)
        return when {
            diff <= 2_000 -> 1.0
            diff <= 5_000 -> 0.9
            diff <= 10_000 -> 0.7
            diff <= 20_000 -> 0.4
            else -> 0.0
        }
    }

    /** Pontua um candidato (0.0 a 1.0) e explica as diferenças. */
    fun score(
        source: SourceTrack,
        candidate: TidalTrack,
    ): Pair<Double, List<String>> {
        val notes = mutableListOf<String>()
        val sourceTags = versionTags(source.title, source.album)
        val candidateTags = versionTags(candidate.title, candidate.version)
        val missing = sourceTags - candidateTags
        val extra = candidateTags - sourceTags
        val versionPenalty = if (missing.isEmpty() && extra.isEmpty()) 0.0 else 0.35
        if (extra.isNotEmpty()) notes += "Versão diferente no TIDAL: ${extra.joinToString { it.label }}"
        if (missing.isNotEmpty()) notes += "Falta a versão: ${missing.joinToString { it.label }}"

        val dScore = durationScore(source.durationMs, candidate.durationMs)
        if (dScore < 0.7 && source.durationMs != null && candidate.durationMs != null) {
            notes += "Duração diferente (${formatMs(source.durationMs)} × ${formatMs(candidate.durationMs)})"
        }

        val sameIsrc =
            !source.isrc.isNullOrBlank() && source.isrc.equals(candidate.isrc, ignoreCase = true)
        val value =
            if (sameIsrc) {
                var s = 0.97 - versionPenalty * 0.7
                if (dScore < 0.7) s -= 0.2
                s
            } else {
                val t = titleSimilarity(source.title, candidate.title)
                val a = artistSimilarity(source.artists, candidate.artists)
                if (t < 0.8) notes += "Título diferente"
                if (a < 0.9) notes += "Artista diferente"
                0.45 * t + 0.30 * a + 0.25 * dScore - versionPenalty
            }
        return min(1.0, max(0.0, value)) to notes
    }

    /** Escolhe o melhor candidato. */
    fun pick(
        source: SourceTrack,
        candidates: List<TidalTrack>,
        method: MatchMethod,
    ): TrackMatch {
        if (candidates.isEmpty()) {
            return TrackMatch(source, MatchStatus.NOT_FOUND, MatchMethod.NONE, 0.0, notes = listOf("Não encontrada no TIDAL"))
        }
        val scored =
            candidates
                .distinctBy { it.id }
                .map { c -> score(source, c).let { (v, n) -> Triple(c, v, n) } }
                .sortedWith(compareByDescending<Triple<TidalTrack, Double, List<String>>> { it.second }.thenByDescending { it.first.popularity })
        val (best, value, notes) = scored.first()
        val status =
            when {
                value >= MATCHED_THRESHOLD -> MatchStatus.MATCHED
                value >= REVIEW_THRESHOLD -> MatchStatus.REVIEW
                else -> MatchStatus.NOT_FOUND
            }
        val alternatives = scored.drop(1).take(4).map { it.first }
        return if (status == MatchStatus.NOT_FOUND) {
            TrackMatch(source, status, method, value, null, notes + "Nenhum resultado confiável", listOf(best) + alternatives)
        } else {
            TrackMatch(source, status, method, value, best, notes, alternatives)
        }
    }

    private fun formatMs(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    /** Similaridade Jaro-Winkler (0.0 a 1.0). */
    fun jaroWinkler(
        s1: String,
        s2: String,
    ): Double {
        if (s1 == s2) return 1.0
        if (s1.isEmpty() || s2.isEmpty()) return 0.0
        val range = max(0, max(s1.length, s2.length) / 2 - 1)
        val m1 = BooleanArray(s1.length)
        val m2 = BooleanArray(s2.length)
        var matches = 0
        for (i in s1.indices) {
            val start = max(0, i - range)
            val end = min(i + range + 1, s2.length)
            for (j in start until end) {
                if (m2[j] || s1[i] != s2[j]) continue
                m1[i] = true
                m2[j] = true
                matches++
                break
            }
        }
        if (matches == 0) return 0.0
        var t = 0
        var k = 0
        for (i in s1.indices) {
            if (!m1[i]) continue
            while (!m2[k]) k++
            if (s1[i] != s2[k]) t++
            k++
        }
        val m = matches.toDouble()
        val jaro = (m / s1.length + m / s2.length + (m - t / 2.0) / m) / 3.0
        var prefix = 0
        while (prefix < min(4, min(s1.length, s2.length)) && s1[prefix] == s2[prefix]) prefix++
        return jaro + prefix * 0.1 * (1 - jaro)
    }
}
