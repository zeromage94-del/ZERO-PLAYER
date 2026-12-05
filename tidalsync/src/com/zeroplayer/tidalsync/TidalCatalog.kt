package com.zeroplayer.tidalsync

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Cliente da API oficial do TIDAL (https://openapi.tidal.com/v2, formato JSON:API).
 * Só catálogo e playlists do usuário; não acessa áudio.
 */
class TidalCatalog(
    private val transport: HttpTransport,
    private val tokenProvider: suspend (forceRefresh: Boolean) -> String,
    private val countryCode: String = "BR",
    private val minIntervalMs: Long = 120,
    private val maxRetries: Int = 4,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val throttle = Mutex()
    private var lastRequestAt = 0L

    /** Até 20 ISRCs por chamada; a API devolve uma faixa por ISRC. */
    suspend fun tracksByIsrc(isrcs: List<String>): Map<String, List<TidalTrack>> {
        val clean = isrcs.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct()
        if (clean.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, MutableList<TidalTrack>>()
        for (chunk in clean.chunked(ISRC_BATCH)) {
            val query = chunk.joinToString("&") { "filter%5Bisrc%5D=${urlEncode(it)}" }
            val doc = get("$BASE/tracks?countryCode=$countryCode&include=artists,albums&$query")
            for (track in JsonApi.parseTracks(doc)) {
                val key = track.isrc?.uppercase() ?: continue
                result.getOrPut(key) { mutableListOf() } += track
            }
        }
        return result
    }

    /** Todas as faixas com um ISRC (relançamentos, edições diferentes). */
    suspend fun allTracksForIsrc(isrc: String): List<TidalTrack> {
        val doc = get("$BASE/tracks?countryCode=$countryCode&include=artists,albums&filter%5Bisrc%5D=${urlEncode(isrc.trim().uppercase())}")
        return JsonApi.parseTracks(doc)
    }

    suspend fun tracksById(ids: List<String>): List<TidalTrack> {
        if (ids.isEmpty()) return emptyList()
        val out = mutableListOf<TidalTrack>()
        for (chunk in ids.distinct().chunked(ISRC_BATCH)) {
            val query = chunk.joinToString("&") { "filter%5Bid%5D=${urlEncode(it)}" }
            out += JsonApi.parseTracks(get("$BASE/tracks?countryCode=$countryCode&include=artists,albums&$query"))
        }
        val order = ids.withIndex().associate { it.value to it.index }
        return out.sortedBy { order[it.id] ?: Int.MAX_VALUE }
    }

    /** Busca textual (usada quando não há ISRC ou ele não existe no TIDAL). */
    suspend fun searchTracks(
        query: String,
        limit: Int = 8,
    ): List<TidalTrack> {
        if (query.isBlank()) return emptyList()
        val doc = get("$BASE/searchResults/${urlEncode(query.trim())}/relationships/tracks?countryCode=$countryCode")
        val ids = JsonApi.relationshipIds(doc).take(limit)
        return tracksById(ids)
    }

    /** Cria uma playlist na conta do usuário e devolve o id. */
    suspend fun createPlaylist(
        name: String,
        description: String,
        public: Boolean = false,
    ): String {
        val body =
            buildJsonObject {
                put(
                    "data",
                    buildJsonObject {
                        put("type", "playlists")
                        put(
                            "attributes",
                            buildJsonObject {
                                put("name", name.take(200))
                                put("description", description.take(500))
                                put("accessType", if (public) "PUBLIC" else "UNLISTED")
                            },
                        )
                    },
                )
            }
        val doc = send("POST", "$BASE/playlists?countryCode=$countryCode", body.toString())
        return doc.jsonObject["data"]?.jsonObject?.get("id")?.jsonPrimitive?.content
            ?: throw TidalApiException(500, "O TIDAL não devolveu o id da playlist criada.")
    }

    /** Adiciona faixas em ordem, em lotes de 20 (limite da API). */
    suspend fun addTracksToPlaylist(
        playlistId: String,
        trackIds: List<String>,
        onProgress: (added: Int) -> Unit = {},
    ) {
        var added = 0
        for (chunk in trackIds.chunked(ITEMS_BATCH)) {
            val body =
                buildJsonObject {
                    put(
                        "data",
                        buildJsonArray {
                            chunk.forEach { id ->
                                add(
                                    buildJsonObject {
                                        put("type", "tracks")
                                        put("id", id)
                                    },
                                )
                            }
                        },
                    )
                }
            send("POST", "$BASE/playlists/${urlEncode(playlistId)}/relationships/items?countryCode=$countryCode", body.toString())
            added += chunk.size
            onProgress(added)
        }
    }

    private suspend fun get(url: String): JsonElement = send("GET", url, null)

    private suspend fun send(
        method: String,
        url: String,
        body: String?,
    ): JsonElement {
        var attempt = 0
        var forceRefresh = false
        while (true) {
            pace()
            val token = tokenProvider(forceRefresh)
            val response =
                transport.execute(
                    HttpRequest(
                        method = method,
                        url = url,
                        headers =
                            mapOf(
                                "Authorization" to "Bearer $token",
                                "Accept" to JSON_API,
                            ),
                        body = body,
                        contentType = if (body != null) JSON_API else null,
                    ),
                )
            when {
                response.isSuccessful -> {
                    return if (response.body.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(response.body)
                }
                response.code == 401 && !forceRefresh -> {
                    forceRefresh = true
                }
                (response.code == 429 || response.code >= 500) && attempt < maxRetries -> {
                    val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                    sleep(retryAfter?.times(1_000) ?: (1_000L shl attempt))
                    attempt++
                }
                else -> throw TidalApiException(response.code, errorMessage(response))
            }
        }
    }

    private suspend fun pace() {
        throttle.withLock {
            val wait = lastRequestAt + minIntervalMs - clock()
            if (wait > 0) sleep(wait)
            lastRequestAt = clock()
        }
    }

    private fun errorMessage(response: HttpResponse): String {
        val detail =
            runCatching {
                Json
                    .parseToJsonElement(response.body)
                    .jsonObject["errors"]
                    ?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.let { it["detail"]?.jsonPrimitive?.content ?: it["title"]?.jsonPrimitive?.content }
            }.getOrNull()
        return when (response.code) {
            401 -> "Sessão do TIDAL expirada. Conecte de novo."
            403 -> "O TIDAL recusou a operação (permissão ausente). ${detail.orEmpty()}".trim()
            404 -> "Não encontrado no TIDAL. ${detail.orEmpty()}".trim()
            429 -> "Muitas requisições ao TIDAL. Tente de novo em alguns minutos."
            else -> "Erro do TIDAL (HTTP ${response.code}). ${detail.orEmpty()}".trim()
        }
    }

    companion object {
        const val BASE = "https://openapi.tidal.com/v2"
        const val JSON_API = "application/vnd.api+json"
        const val ISRC_BATCH = 20
        const val ITEMS_BATCH = 20
    }
}

/** Leitura dos documentos JSON:API do TIDAL. */
object JsonApi {
    fun parseTracks(doc: JsonElement): List<TidalTrack> {
        val root = doc as? JsonObject ?: return emptyList()
        val included = indexIncluded(root)
        val data =
            when (val d = root["data"]) {
                is JsonArray -> d.mapNotNull { it as? JsonObject }
                is JsonObject -> listOf(d)
                else -> emptyList()
            }
        val tracks = data.filter { it.str("type") == "tracks" }
        // Em respostas de relacionamento as faixas podem vir em "included".
        val source = tracks.ifEmpty { included.values.filter { it.str("type") == "tracks" } }
        return source.mapNotNull { toTrack(it, included) }
    }

    fun relationshipIds(doc: JsonElement): List<String> {
        val data = (doc as? JsonObject)?.get("data") as? JsonArray ?: return emptyList()
        return data.mapNotNull { (it as? JsonObject)?.str("id") }
    }

    private fun indexIncluded(root: JsonObject): Map<String, JsonObject> =
        (root["included"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.associateBy { "${it.str("type")}:${it.str("id")}" }
            .orEmpty()

    private fun toTrack(
        obj: JsonObject,
        included: Map<String, JsonObject>,
    ): TidalTrack? {
        val id = obj.str("id") ?: return null
        val attrs = obj["attributes"] as? JsonObject ?: return null
        val rel = obj["relationships"] as? JsonObject
        val artists =
            relIds(rel, "artists").mapNotNull { included["artists:$it"]?.attr("name") }
        val album = relIds(rel, "albums").firstNotNullOfOrNull { included["albums:$it"]?.attr("title") }
        return TidalTrack(
            id = id,
            title = attrs.str("title") ?: return null,
            version = attrs.str("version")?.takeIf { it.isNotBlank() },
            artists = artists,
            album = album,
            durationMs = IsoDuration.toMillis(attrs.str("duration")),
            isrc = attrs.str("isrc"),
            explicit = (attrs["explicit"] as? JsonPrimitive)?.booleanOrNull ?: false,
            mediaTags = (attrs["mediaTags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
            popularity = (attrs["popularity"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
        )
    }

    private fun relIds(
        rel: JsonObject?,
        name: String,
    ): List<String> {
        val data = (rel?.get(name) as? JsonObject)?.get("data") as? JsonArray ?: return emptyList()
        return data.mapNotNull { (it as? JsonObject)?.str("id") }
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content

    private fun JsonObject.attr(key: String): String? = (this["attributes"] as? JsonObject)?.str(key)
}
