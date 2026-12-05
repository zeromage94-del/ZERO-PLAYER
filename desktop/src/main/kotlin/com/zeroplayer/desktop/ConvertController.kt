package com.zeroplayer.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.zeroplayer.tidalsync.ConversionProgress
import com.zeroplayer.tidalsync.FileNames
import com.zeroplayer.tidalsync.LocalFile
import com.zeroplayer.tidalsync.LocalMatch
import com.zeroplayer.tidalsync.LocalMatcher
import com.zeroplayer.tidalsync.MatchStatus
import com.zeroplayer.tidalsync.OkHttpTransport
import com.zeroplayer.tidalsync.PlaylistConverter
import com.zeroplayer.tidalsync.SourceTrack
import com.zeroplayer.tidalsync.TidalAuth
import com.zeroplayer.tidalsync.TidalCatalog
import com.zeroplayer.tidalsync.TrackMatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.spotify.Spotify
import moe.rukamori.archivetune.spotify.SpotifyAuth
import moe.rukamori.archivetune.spotify.models.SpotifyTrack
import java.text.SimpleDateFormat
import java.util.Date

enum class Phase { IDLE, LOADING, SOURCE_READY, MATCHING, REVIEW, CREATING, DONE }

/** Conversão Spotify -> playlist na conta TIDAL do usuário (API oficial). Mesma lógica do app Android. */
class ConvertController(
    private val store: DesktopStore = DesktopStore(),
    private val localFiles: () -> List<LocalFile> = { emptyList() },
    private val libraryFolder: () -> String = { "" },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val transport = OkHttpTransport()
    private val tokenMutex = Mutex()
    private var job: Job? = null

    var clientId by mutableStateOf(store.clientId)
    var link by mutableStateOf("")
    var playlistName by mutableStateOf("")
    var connected by mutableStateOf(store.tokens != null)
    var phase by mutableStateOf(Phase.IDLE)
    var errorMessage by mutableStateOf<String?>(null)
    var sourceName by mutableStateOf("")
    var sourceTracks by mutableStateOf<List<SourceTrack>>(emptyList())
    var progress by mutableStateOf<ConversionProgress?>(null)
    var matches by mutableStateOf<List<TrackMatch>>(emptyList())
    var selected by mutableStateOf<Set<Int>>(emptySet())
    var createdUrl by mutableStateOf<String?>(null)
    var log by mutableStateOf<List<String>>(emptyList())

    val isrcCount: Int get() = sourceTracks.count { !it.isrc.isNullOrBlank() }

    fun saveClientId(value: String) {
        clientId = value.trim()
        store.clientId = clientId
    }

    fun connect() {
        if (clientId.isBlank()) {
            errorMessage = "Cole o Client ID do seu app em developer.tidal.com."
            return
        }
        store.clientId = clientId
        run {
            val auth = TidalAuth(clientId, LoopbackLogin.REDIRECT_URI, transport)
            val session = auth.startLogin()
            log("Abrindo o login oficial do TIDAL no navegador")
            val result = LoopbackLogin.open(session.authorizeUrl)
            store.tokens = auth.finishLogin(session, result.code, result.state)
            connected = true
            log("TIDAL conectado")
        }
    }

    fun disconnect() {
        store.tokens = null
        connected = false
        log("TIDAL desconectado")
    }

    fun loadSource() {
        val ref = parseSpotifyLink(link)
        if (ref == null) {
            errorMessage = "Link do Spotify inválido. Use um link de playlist, álbum ou música."
            return
        }
        run(Phase.LOADING) {
            matches = emptyList()
            selected = emptySet()
            createdUrl = null
            val (name, tracks) =
                withContext(Dispatchers.IO) {
                    withSpotifyToken {
                        val (n, t) =
                            when (ref.first) {
                                "playlist" -> loadPlaylist(ref.second)
                                "album" -> loadAlbum(ref.second)
                                else -> {
                                    val track =
                                        Spotify.tracksByIds(listOf(ref.second)).getOrThrow().firstOrNull()
                                            ?: error("Música não encontrada no Spotify.")
                                    track.name to listOf(track)
                                }
                            }
                        n to withIsrcs(t)
                    }
                }
            sourceName = name
            sourceTracks = tracks.mapIndexed { i, t -> t.toSource(i) }
            if (playlistName.isBlank()) playlistName = name
            phase = Phase.SOURCE_READY
            log("Spotify: ${tracks.size} faixas de \"$name\" ($isrcCount com ISRC)")
        }
    }

    fun findOnTidal() {
        val tracks = sourceTracks
        if (tracks.isEmpty()) return
        run(Phase.MATCHING) {
            val converter = PlaylistConverter(TidalCatalog(transport, ::validAccessToken))
            val result = converter.match(tracks) { progress = it }
            matches = result
            selected = result.filter { it.status == MatchStatus.MATCHED }.map { it.source.position }.toSet()
            phase = Phase.REVIEW
            log(
                "TIDAL: ${result.count { it.status == MatchStatus.MATCHED }} certas, " +
                    "${result.count { it.status == MatchStatus.REVIEW }} para revisar, " +
                    "${result.count { it.status == MatchStatus.NOT_FOUND }} não encontradas",
            )
        }
    }

    var localMatches by mutableStateOf<List<LocalMatch>>(emptyList())

    /** Confere quais faixas da playlist já existem como arquivos no computador. */
    fun checkLocal() {
        val files = localFiles()
        if (files.isEmpty()) {
            errorMessage = "Escolha primeiro a pasta da biblioteca na aba Biblioteca."
            return
        }
        localMatches = LocalMatcher.match(sourceTracks, files)
        log("Biblioteca local: ${localMatches.count { it.file != null }} de ${localMatches.size} já estão no computador")
    }

    /** Grava um .m3u8 com os arquivos encontrados, na pasta da biblioteca. Devolve o caminho. */
    fun exportM3u8(): String? {
        val found = localMatches.count { it.file != null }
        val dir = libraryFolder()
        if (found == 0 || dir.isBlank()) {
            errorMessage = "Nenhuma faixa local para exportar."
            return null
        }
        val target = java.io.File(dir, FileNames.sanitize(playlistName.ifBlank { sourceName }) + ".m3u8")
        target.writeText(LocalMatcher.m3u8(playlistName.ifBlank { sourceName }, localMatches), Charsets.UTF_8)
        log("Playlist salva em ${target.name} ($found faixas)")
        return target.absolutePath
    }

    fun toggle(position: Int) {
        selected = if (position in selected) selected - position else selected + position
    }

    fun selectAll() {
        selected = matches.filter { it.tidal != null }.map { it.source.position }.toSet()
    }

    fun selectNone() {
        selected = emptySet()
    }

    fun createPlaylist() {
        val chosen = matches.filter { it.source.position in selected && it.tidal != null }
        if (chosen.isEmpty()) {
            errorMessage = "Selecione ao menos uma faixa."
            return
        }
        run(Phase.CREATING) {
            val converter = PlaylistConverter(TidalCatalog(transport, ::validAccessToken))
            val id =
                converter.createTidalPlaylist(
                    name = playlistName.ifBlank { sourceName.ifBlank { "Zero Player" } },
                    description = "Criada pelo Zero Player a partir do Spotify",
                    selected = chosen,
                ) { added, total -> log("Adicionadas $added de $total") }
            createdUrl = "https://tidal.com/playlist/$id"
            phase = Phase.DONE
            log("Playlist criada no TIDAL")
        }
    }

    fun cancel() {
        job?.cancel()
        phase = if (matches.isNotEmpty()) Phase.REVIEW else if (sourceTracks.isNotEmpty()) Phase.SOURCE_READY else Phase.IDLE
    }

    private fun run(
        during: Phase? = null,
        block: suspend () -> Unit,
    ) {
        job?.cancel()
        job =
            scope.launch {
                errorMessage = null
                val before = phase
                if (during != null) phase = during
                runCatching { block() }.onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    errorMessage = e.message ?: e::class.simpleName
                    phase = if (before == Phase.LOADING || before == Phase.MATCHING || before == Phase.CREATING) Phase.IDLE else before
                    log("Erro: ${e.message}")
                }
            }
    }

    private suspend fun validAccessToken(forceRefresh: Boolean): String =
        tokenMutex.withLock {
            val tokens = store.tokens ?: error("Conecte o TIDAL primeiro.")
            if (!forceRefresh && !tokens.isExpired()) return@withLock tokens.accessToken
            val refreshed =
                runCatching { TidalAuth(clientId, LoopbackLogin.REDIRECT_URI, transport).refresh(tokens) }
                    .getOrElse { e ->
                        store.tokens = null
                        connected = false
                        throw e
                    }
            store.tokens = refreshed
            refreshed.accessToken
        }

    private suspend fun <T> withSpotifyToken(block: suspend () -> T): T {
        if (!Spotify.accessToken.isNullOrBlank()) return block()
        Spotify.accessToken = SpotifyAuth.fetchAnonymousAccessToken().getOrThrow().accessToken
        return try {
            block()
        } finally {
            Spotify.accessToken = null
        }
    }

    private suspend fun loadPlaylist(id: String): Pair<String, List<SpotifyTrack>> {
        val playlist = Spotify.playlist(id).getOrThrow()
        val tracks = mutableListOf<SpotifyTrack>()
        var offset = 0
        while (true) {
            val page = Spotify.playlistTracks(id, limit = 100, offset = offset).getOrThrow()
            if (page.items.isEmpty()) break
            page.items.forEach { item -> item.track?.takeIf { !it.isLocal }?.let(tracks::add) }
            offset += page.items.size
            if (offset >= page.total || page.items.size < 100) break
        }
        return playlist.name.ifBlank { id } to tracks
    }

    private suspend fun loadAlbum(id: String): Pair<String, List<SpotifyTrack>> {
        val album = Spotify.album(id).getOrThrow()
        return album.name to
            album.tracks
                ?.items
                .orEmpty()
                .map { t ->
                    if (t.album == null) {
                        t.copy(
                            album =
                                moe.rukamori.archivetune.spotify.models
                                    .SpotifySimpleAlbum(id = album.id, name = album.name, images = album.images),
                        )
                    } else {
                        t
                    }
                }
    }

    private suspend fun withIsrcs(tracks: List<SpotifyTrack>): List<SpotifyTrack> {
        val missing = tracks.filter { it.externalIds?.isrc.isNullOrBlank() && it.id.isNotBlank() }.map { it.id }
        if (missing.isEmpty()) return tracks
        val isrcs = Spotify.trackIsrcs(missing).getOrElse { emptyMap() }
        return tracks.map { t ->
            val isrc = isrcs[t.id]
            if (t.externalIds?.isrc.isNullOrBlank() && !isrc.isNullOrBlank()) {
                t.copy(externalIds = moe.rukamori.archivetune.spotify.models.SpotifyExternalIds(isrc = isrc))
            } else {
                t
            }
        }
    }

    private fun SpotifyTrack.toSource(position: Int) =
        SourceTrack(
            position = position,
            title = name,
            artists = artists.map { it.name }.filter { it.isNotBlank() },
            album = album?.name,
            durationMs = durationMs.toLong().takeIf { it > 0 },
            isrc = externalIds?.isrc,
            coverUrl = album?.images?.firstOrNull()?.url,
            sourceId = id,
        )

    private fun log(line: String) {
        val time = SimpleDateFormat("HH:mm:ss").format(Date())
        log = (log + "$time  $line").takeLast(60)
    }
}

private val SPOTIFY_URL = Regex("""open\.spotify\.com/(?:intl-[a-z]{2}(?:-[a-z]{2})?/)?(playlist|album|track)/([A-Za-z0-9]{10,})""")
private val SPOTIFY_URI = Regex("""spotify:(playlist|album|track):([A-Za-z0-9]{10,})""")

/** (tipo, id) de um link/URI do Spotify, ou null. */
fun parseSpotifyLink(input: String): Pair<String, String>? {
    val m = SPOTIFY_URL.find(input) ?: SPOTIFY_URI.find(input) ?: return null
    return m.groupValues[1] to m.groupValues[2]
}
