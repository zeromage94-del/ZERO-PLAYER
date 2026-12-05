/*
 * Zero Player (2026) | ISRC lookup for Spotify -> TIDAL conversion
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.spotify.api

import io.ktor.client.request.parameter
import kotlinx.serialization.Serializable
import moe.rukamori.archivetune.spotify.SpotifyGraphqlClient
import moe.rukamori.archivetune.spotify.models.SpotifyTrack

@Serializable
internal data class SpotifySeveralTracksResponse(
    val tracks: List<SpotifyTrack?> = emptyList(),
)

/**
 * As faixas vindas do GraphQL de playlist normalmente não trazem ISRC.
 * Este endpoint (GET /v1/tracks?ids=, até 50 por vez) traz external_ids.isrc.
 */
object SpotifyTrackIsrcApi {
    private const val BATCH = 50

    /** Faixas completas (com external_ids) por id. */
    suspend fun tracks(trackIds: List<String>): Result<List<SpotifyTrack>> =
        runCatching {
            val out = mutableListOf<SpotifyTrack>()
            trackIds
                .filter { it.isNotBlank() }
                .distinct()
                .chunked(BATCH)
                .forEach { chunk ->
                    val response: SpotifySeveralTracksResponse =
                        SpotifyGraphqlClient.authenticatedGet("tracks") {
                            parameter("ids", chunk.joinToString(","))
                        }
                    out += response.tracks.filterNotNull()
                }
            out
        }

    suspend fun isrcs(trackIds: List<String>): Result<Map<String, String>> =
        tracks(trackIds).map { list ->
            list
                .mapNotNull { t -> t.externalIds?.isrc?.takeIf { it.isNotBlank() && t.id.isNotBlank() }?.let { t.id to it } }
                .toMap()
        }
}
