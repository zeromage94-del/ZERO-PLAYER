/*
 * Zero Player (2026) | Spotify -> TIDAL conversion via the official TIDAL API
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.tidal

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zeroplayer.tidalsync.ConversionProgress
import com.zeroplayer.tidalsync.LoginHelp
import com.zeroplayer.tidalsync.MatchStatus
import com.zeroplayer.tidalsync.OkHttpTransport
import com.zeroplayer.tidalsync.PlaylistConverter
import com.zeroplayer.tidalsync.SourceTrack
import com.zeroplayer.tidalsync.TidalAuth
import com.zeroplayer.tidalsync.TidalCatalog
import com.zeroplayer.tidalsync.TrackMatch
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.spotify.Spotify
import moe.rukamori.archivetune.spotify.SpotifyAuth
import moe.rukamori.archivetune.spotify.models.SpotifyExternalIds
import moe.rukamori.archivetune.spotify.models.SpotifySimpleAlbum
import moe.rukamori.archivetune.spotify.models.SpotifyTrack
import moe.rukamori.archivetune.spotify.transfer.SpotifyTransferEngine
import timber.log.Timber
import java.util.Locale
import javax.inject.Inject

enum class TidalSyncPhase { IDLE, LOADING_SOURCE, SOURCE_READY, MATCHING, MATCHED, CREATING, DONE }

data class TidalSyncUiState(
    val clientId: String = "",
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val link: String = "",
    val phase: TidalSyncPhase = TidalSyncPhase.IDLE,
    val sourceName: String = "",
    val sourceTracks: List<SpotifyTrack> = emptyList(),
    val isrcCount: Int = 0,
    val progress: ConversionProgress? = null,
    val matches: List<TrackMatch> = emptyList(),
    val selected: Set<Int> = emptySet(),
    val playlistName: String = "",
    val addedCount: Int = 0,
    val createdPlaylistUrl: String? = null,
    val error: String? = null,
    val log: List<String> = emptyList(),
) {
    val selectedCount: Int get() = selected.size
}

@HiltViewModel
class TidalSyncViewModel
    @Inject
    constructor(
        private val store: TidalSyncStore,
        private val transferEngine: SpotifyTransferEngine,
    ) : ViewModel() {
        private val transport = OkHttpTransport()
        private val tokenMutex = Mutex()
        private var job: Job? = null

        private val _state =
            MutableStateFlow(TidalSyncUiState(clientId = store.clientId, connected = store.tokens != null))
        val state: StateFlow<TidalSyncUiState> = _state.asStateFlow()

        init {
            viewModelScope.launch {
                TidalAuthCoordinator.events.collect { uri ->
                    TidalAuthCoordinator.consume()
                    finishLogin(uri)
                }
            }
        }

        fun onClientIdChange(value: String) {
            store.clientId = value
            _state.update { it.copy(clientId = value.trim()) }
        }

        fun onLinkChange(value: String) = _state.update { it.copy(link = value, error = null) }

        fun onPlaylistNameChange(value: String) = _state.update { it.copy(playlistName = value) }

        fun dismissError() = _state.update { it.copy(error = null) }

        /** Devolve a URL de login do TIDAL para abrir no navegador. */
        fun startLogin(): String? {
            val clientId = LoginHelp.normalizeClientId(store.clientId)
            if (clientId != store.clientId) onClientIdChange(clientId)
            if (clientId.isBlank()) {
                _state.update { it.copy(error = "Informe o Client ID do seu app TIDAL (developer.tidal.com).") }
                return null
            }
            val session = TidalAuth(clientId, TidalAuthCoordinator.REDIRECT_URI, transport).startLogin()
            store.pendingLogin = session
            _state.update { it.copy(connecting = true, error = null) }
            log("Abrindo o login oficial do TIDAL")
            return session.authorizeUrl
        }

        private fun finishLogin(uri: Uri) {
            val session = store.pendingLogin
            val code = uri.getQueryParameter("code")
            if (session == null || code == null) {
                val message =
                    LoginHelp.friendlyError(uri.getQueryParameter("error"), uri.getQueryParameter("error_description"))
                _state.update { it.copy(connecting = false, error = message) }
                log(message)
                return
            }
            viewModelScope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        TidalAuth(store.clientId, TidalAuthCoordinator.REDIRECT_URI, transport)
                            .finishLogin(session, code, uri.getQueryParameter("state"))
                    }
                }.onSuccess { tokens ->
                    store.tokens = tokens
                    store.pendingLogin = null
                    _state.update { it.copy(connected = true, connecting = false) }
                    log("TIDAL conectado")
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    store.pendingLogin = null
                    _state.update { it.copy(connecting = false, error = e.message) }
                }
            }
        }

        fun disconnect() {
            store.tokens = null
            _state.update { it.copy(connected = false, createdPlaylistUrl = null) }
            log("TIDAL desconectado")
        }

        /** Carrega uma playlist, álbum ou música do Spotify a partir do link. */
        fun loadSource() {
            val link = _state.value.link.trim()
            val ref = SpotifyLink.parse(link)
            if (ref == null) {
                _state.update { it.copy(error = "Link do Spotify inválido. Use um link de playlist, álbum ou música.") }
                return
            }
            job?.cancel()
            job =
                viewModelScope.launch {
                    _state.update {
                        it.copy(phase = TidalSyncPhase.LOADING_SOURCE, error = null, matches = emptyList(), selected = emptySet(), createdPlaylistUrl = null)
                    }
                    runCatching {
                        withContext(Dispatchers.IO) {
                            withSpotifyToken {
                                val (name, tracks) =
                                    when (ref.type) {
                                        SpotifyLink.Type.PLAYLIST -> transferEngine.loadSourceFromUrl(ref.id).let { it.name to it.tracks }
                                        SpotifyLink.Type.ALBUM -> loadAlbum(ref.id)
                                        SpotifyLink.Type.TRACK -> {
                                            val track =
                                                Spotify.tracksByIds(listOf(ref.id)).getOrThrow().firstOrNull()
                                                    ?: throw IllegalStateException("Música não encontrada no Spotify.")
                                            track.name to listOf(track)
                                        }
                                    }
                                name to withIsrcs(tracks)
                            }
                        }
                    }.onSuccess { (name, tracks) ->
                        val withIsrc = tracks.count { !it.externalIds?.isrc.isNullOrBlank() }
                        _state.update {
                            it.copy(
                                phase = TidalSyncPhase.SOURCE_READY,
                                sourceName = name,
                                sourceTracks = tracks,
                                isrcCount = withIsrc,
                                playlistName = if (it.playlistName.isBlank()) name else it.playlistName,
                            )
                        }
                        log("Spotify: ${tracks.size} faixas carregadas de \"$name\" ($withIsrc com ISRC)")
                    }.onFailure { e ->
                        if (e is CancellationException) throw e
                        Timber.w(e, "Falha ao carregar link do Spotify")
                        _state.update { it.copy(phase = TidalSyncPhase.IDLE, error = "Não foi possível carregar do Spotify: ${e.message}") }
                    }
                }
        }

        /** Procura as faixas no TIDAL (ISRC primeiro, depois busca por texto). */
        fun findOnTidal() {
            val tracks = _state.value.sourceTracks
            if (tracks.isEmpty()) return
            if (store.tokens == null) {
                _state.update { it.copy(error = "Conecte o TIDAL primeiro.") }
                return
            }
            job?.cancel()
            job =
                viewModelScope.launch {
                    _state.update { it.copy(phase = TidalSyncPhase.MATCHING, error = null, progress = null) }
                    runCatching {
                        withContext(Dispatchers.IO) {
                            PlaylistConverter(catalog()).match(tracks.mapIndexed { i, t -> t.toSource(i) }) { p ->
                                _state.update { it.copy(progress = p) }
                            }
                        }
                    }.onSuccess { matches ->
                        val preselected = matches.indices.filter { matches[it].status == MatchStatus.MATCHED }.toSet()
                        _state.update { it.copy(phase = TidalSyncPhase.MATCHED, matches = matches, selected = preselected) }
                        val p = _state.value.progress
                        log("TIDAL: ${p?.matched ?: 0} encontradas, ${p?.review ?: 0} para revisar, ${p?.notFound ?: 0} não encontradas")
                    }.onFailure { e ->
                        if (e is CancellationException) throw e
                        _state.update { it.copy(phase = TidalSyncPhase.SOURCE_READY, error = e.message) }
                    }
                }
        }

        fun toggle(index: Int) =
            _state.update { s ->
                if (s.matches.getOrNull(index)?.tidal == null) return@update s
                s.copy(selected = if (index in s.selected) s.selected - index else s.selected + index)
            }

        fun selectAll() =
            _state.update { s -> s.copy(selected = s.matches.indices.filter { s.matches[it].tidal != null }.toSet()) }

        fun selectNone() = _state.update { it.copy(selected = emptySet()) }

        fun cancel() {
            job?.cancel()
            _state.update {
                it.copy(
                    phase =
                        when {
                            it.matches.isNotEmpty() -> TidalSyncPhase.MATCHED
                            it.sourceTracks.isNotEmpty() -> TidalSyncPhase.SOURCE_READY
                            else -> TidalSyncPhase.IDLE
                        },
                )
            }
        }

        /** Cria a playlist na conta TIDAL do usuário com as faixas selecionadas. */
        fun createPlaylist() {
            val s = _state.value
            val chosen = s.selected.sorted().mapNotNull { s.matches.getOrNull(it) }.filter { it.tidal != null }
            if (chosen.isEmpty()) {
                _state.update { it.copy(error = "Selecione ao menos uma faixa.") }
                return
            }
            val name = s.playlistName.ifBlank { s.sourceName.ifBlank { "Zero Player" } }
            job?.cancel()
            job =
                viewModelScope.launch {
                    _state.update { it.copy(phase = TidalSyncPhase.CREATING, addedCount = 0, error = null) }
                    runCatching {
                        withContext(Dispatchers.IO) {
                            PlaylistConverter(catalog()).createTidalPlaylist(
                                name = name,
                                description = "Convertida do Spotify pelo Zero Player (correspondência por ISRC).",
                                selected = chosen,
                            ) { added, _ -> _state.update { it.copy(addedCount = added) } }
                        }
                    }.onSuccess { id ->
                        val url = "https://tidal.com/playlist/$id"
                        _state.update { it.copy(phase = TidalSyncPhase.DONE, createdPlaylistUrl = url) }
                        log("Playlist \"$name\" criada no TIDAL com ${chosen.size} faixas")
                    }.onFailure { e ->
                        if (e is CancellationException) throw e
                        _state.update { it.copy(phase = TidalSyncPhase.MATCHED, error = e.message) }
                    }
                }
        }

        /** Faixas do Spotify selecionadas, para tocar no Zero Player. */
        fun selectedSpotifyTracks(): List<SpotifyTrack> {
            val s = _state.value
            return if (s.matches.isEmpty()) {
                s.sourceTracks
            } else {
                s.selected.sorted().mapNotNull { s.sourceTracks.getOrNull(s.matches.getOrNull(it)?.source?.position ?: -1) }
            }
        }

        private fun catalog(): TidalCatalog =
            TidalCatalog(
                transport = transport,
                tokenProvider = { force -> validAccessToken(force) },
                countryCode = Locale.getDefault().country.takeIf { it.length == 2 } ?: "BR",
            )

        private suspend fun validAccessToken(forceRefresh: Boolean): String =
            tokenMutex.withLock {
                val tokens = store.tokens ?: throw IllegalStateException("Conecte o TIDAL primeiro.")
                if (!forceRefresh && !tokens.isExpired()) return@withLock tokens.accessToken
                val refreshed =
                    runCatching {
                        TidalAuth(store.clientId, TidalAuthCoordinator.REDIRECT_URI, transport).refresh(tokens)
                    }.getOrElse { e ->
                        store.tokens = null
                        _state.update { it.copy(connected = false) }
                        throw e
                    }
                store.tokens = refreshed
                refreshed.accessToken
            }

        /** Usa a sessão do Spotify do app; sem login, usa um token anônimo só durante a leitura. */
        private suspend fun <T> withSpotifyToken(block: suspend () -> T): T {
            if (!Spotify.accessToken.isNullOrBlank()) return block()
            Spotify.accessToken = SpotifyAuth.fetchAnonymousAccessToken().getOrThrow().accessToken
            return try {
                block()
            } finally {
                Spotify.accessToken = null
            }
        }

        private suspend fun loadAlbum(id: String): Pair<String, List<SpotifyTrack>> {
            val album = Spotify.album(id).getOrThrow()
            val tracks =
                album.tracks
                    ?.items
                    .orEmpty()
                    .map { t -> if (t.album == null) t.copy(album = SpotifySimpleAlbum(id = album.id, name = album.name, images = album.images)) else t }
            return album.name to tracks
        }

        private suspend fun withIsrcs(tracks: List<SpotifyTrack>): List<SpotifyTrack> {
            val missing = tracks.filter { it.externalIds?.isrc.isNullOrBlank() && it.id.isNotBlank() }.map { it.id }
            if (missing.isEmpty()) return tracks
            val isrcs = Spotify.trackIsrcs(missing).getOrElse { emptyMap() }
            return tracks.map { t -> if (t.externalIds?.isrc.isNullOrBlank()) t.withIsrc(isrcs[t.id]) else t }
        }

        private fun SpotifyTrack.withIsrc(isrc: String?): SpotifyTrack =
            if (isrc.isNullOrBlank()) this else copy(externalIds = SpotifyExternalIds(isrc = isrc))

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
            val time = java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(java.util.Date())
            _state.update { it.copy(log = (it.log + "$time  $line").takeLast(50)) }
        }
    }

/** Reconhece links e URIs do Spotify. */
object SpotifyLink {
    enum class Type { PLAYLIST, ALBUM, TRACK }

    data class Ref(
        val type: Type,
        val id: String,
    )

    private val URL = Regex("""open\.spotify\.com/(?:intl-[a-z]{2}(?:-[a-z]{2})?/)?(playlist|album|track)/([A-Za-z0-9]{10,})""")
    private val URI = Regex("""spotify:(playlist|album|track):([A-Za-z0-9]{10,})""")

    fun parse(input: String): Ref? {
        val m = URL.find(input) ?: URI.find(input) ?: return null
        val type =
            when (m.groupValues[1]) {
                "playlist" -> Type.PLAYLIST
                "album" -> Type.ALBUM
                else -> Type.TRACK
            }
        return Ref(type, m.groupValues[2])
    }
}
