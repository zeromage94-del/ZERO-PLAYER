package moe.rukamori.archivetune.playlistcopy

import android.content.Context
import androidx.core.net.toUri
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.db.MusicDatabase
import moe.rukamori.archivetune.download.DownloadFailureReason
import moe.rukamori.archivetune.download.DownloadUtil
import moe.rukamori.archivetune.playback.ExoDownloadService
import moe.rukamori.archivetune.spotify.SpotifyPlaceholders
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Copiar playlist para Downloads": cria uma cópia independente da playlist (nome, capa e ordem
 * preservados, pelo [PlaylistCopier] que já existe) e coloca na fila de downloads só o que falta.
 *
 * - Faixas já baixadas e íntegras não são baixadas de novo (confere os bytes no cache, não só o registro).
 * - Registro "concluído" com arquivo incompleto/ausente é baixado de novo.
 * - A playlist original não é tocada; a cópia continua existindo se a original for apagada.
 * - Pausar/retomar/cancelar usam o mesmo gerenciador de downloads do app.
 */
@Singleton
class PlaylistDownloadCopyManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val copier: PlaylistCopier,
        private val database: MusicDatabase,
        private val downloadUtil: DownloadUtil,
    ) {
        sealed interface State {
            data object Idle : State

            data class Copying(val progress: PlaylistCopyProgress) : State

            data class Downloading(
                val playlistId: String,
                val name: String,
                val plan: DownloadCopyPlanner.Plan,
                val progress: DownloadCopyPlanner.Progress,
                val copyFailures: List<CopyFailure>,
                val paused: Boolean,
                val finished: Boolean,
                val cancelled: Boolean = false,
            ) : State

            data class Failure(val failed: List<CopyFailure> = emptyList()) : State
        }

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val lock = Any()
        private var job: Job? = null
        private var generation = 0

        private val _state = MutableStateFlow<State>(State.Idle)
        val state: StateFlow<State> = _state.asStateFlow()

        fun start(
            source: PlaylistCopySource,
            name: String,
            selectedSongIds: Set<String>? = null,
        ) {
            synchronized(lock) {
                job?.cancel()
                val current = ++generation
                _state.value = State.Copying(PlaylistCopyProgress(PlaylistCopyStage.READING))
                job = scope.launch { run(current, source, name, selectedSongIds) }
            }
        }

        private suspend fun run(
            current: Int,
            source: PlaylistCopySource,
            name: String,
            selectedSongIds: Set<String>?,
        ) {
            try {
                val outcome =
                    copier.copy(
                        PlaylistCopyRequest(source, PlaylistCopyDestination.NewPersonal(name), selectedSongIds),
                    ) { publish(current, State.Copying(it)) }
                val result =
                    when (outcome) {
                        is PlaylistCopyState.Success -> outcome.result
                        is PlaylistCopyState.Failure -> return publish(current, State.Failure(outcome.failed))
                        else -> return publish(current, State.Failure())
                    }

                val songs = database.playlistSongs(result.playlistId).first().map { it.song }
                val items =
                    songs.map { song ->
                        DownloadCopyPlanner.Item(
                            songId = song.id,
                            title = song.song.title,
                            artist = song.artists.joinToString { it.name },
                            isLocalFile = song.song.isLocal,
                        )
                    }
                val plan = DownloadCopyPlanner.plan(items, null, ::recordStateOf)
                enqueue(plan)

                // Acompanha o lote até todas as faixas acompanhadas terminarem (ou o usuário cancelar).
                combine(downloadUtil.downloads, downloadUtil.failureReasons) { downloads, reasons ->
                    val unavailable =
                        reasons.filterValues { it == DownloadFailureReason.MATCH_FAILED }.keys
                    val progress =
                        DownloadCopyPlanner.progress(plan.trackedIds, { downloads[it]?.state }, unavailable)
                    State.Downloading(
                        playlistId = result.playlistId,
                        name = name,
                        plan = plan,
                        progress = progress,
                        copyFailures = result.failed,
                        paused = progress.paused > 0 && progress.downloading == 0 && progress.queued == 0,
                        finished = progress.finished || plan.trackedIds.isEmpty(),
                    )
                }.collect { st ->
                    val prev = _state.value
                    val cancelled = prev is State.Downloading && prev.cancelled
                    publish(current, if (cancelled) st.copy(cancelled = true, finished = true) else st)
                    if (st.finished || cancelled) throw FinishedSignal
                }
            } catch (_: FinishedSignal) {
                // lote concluído
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Copy to downloads failed")
                publish(current, State.Failure())
            }
        }

        private object FinishedSignal : RuntimeException() {
            private fun readResolve(): Any = FinishedSignal
        }

        /** Estado real do registro: "concluída" só conta se os bytes no cache cobrem o arquivo inteiro. */
        private fun recordStateOf(songId: String): DownloadCopyPlanner.RecordState {
            val download =
                runCatching { downloadUtil.downloadManager.downloadIndex.getDownload(songId) }.getOrNull()
                    ?: downloadUtil.downloads.value[songId]
            val state = download?.state
            val length = download?.contentLength ?: -1L
            val cached =
                if (state == Download.STATE_COMPLETED && length > 0L) {
                    runCatching { downloadUtil.downloadCache.getCachedBytes(songId, 0L, length) }.getOrDefault(0L)
                } else {
                    0L
                }
            return DownloadCopyPlanner.classify(state, cached, length)
        }

        private suspend fun enqueue(plan: DownloadCopyPlanner.Plan) {
            plan.toTransfer.chunked(30).forEachIndexed { index, batch ->
                if (index > 0) delay(40L)
                batch.forEach { step ->
                    val id = step.item.songId
                    when (step.action) {
                        DownloadCopyPlanner.Action.QUEUE -> add(id, step.item.title)
                        DownloadCopyPlanner.Action.REDOWNLOAD -> {
                            DownloadService.sendRemoveDownload(context, ExoDownloadService::class.java, id, false)
                            add(id, step.item.title)
                        }
                        DownloadCopyPlanner.Action.RESUME -> {
                            val existing = downloadUtil.downloads.value[id]
                            if (existing?.state == Download.STATE_FAILED) {
                                SpotifyPlaceholders.clearUnmatched(id)
                                DownloadService.sendAddDownload(context, ExoDownloadService::class.java, existing.request, false)
                            } else {
                                DownloadService.sendSetStopReason(context, ExoDownloadService::class.java, id, Download.STOP_REASON_NONE, false)
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }

        private fun add(id: String, title: String) {
            val request =
                DownloadRequest
                    .Builder(id, id.toUri())
                    .setCustomCacheKey(id)
                    .setData(title.toByteArray())
                    .build()
            DownloadService.sendAddDownload(context, ExoDownloadService::class.java, request, false)
        }

        private fun currentBatchIds(): List<String> =
            (_state.value as? State.Downloading)?.plan?.trackedIds.orEmpty()

        fun pause() {
            currentBatchIds().forEach { id ->
                DownloadService.sendSetStopReason(context, ExoDownloadService::class.java, id, PAUSED_STOP_REASON, false)
            }
        }

        fun resume() {
            val downloads = downloadUtil.downloads.value
            currentBatchIds().forEach { id ->
                val d = downloads[id]
                if (d?.state == Download.STATE_FAILED) {
                    SpotifyPlaceholders.clearUnmatched(id)
                    DownloadService.sendAddDownload(context, ExoDownloadService::class.java, d.request, false)
                } else if (d?.state == Download.STATE_STOPPED) {
                    DownloadService.sendSetStopReason(context, ExoDownloadService::class.java, id, Download.STOP_REASON_NONE, false)
                }
            }
        }

        /** Cancela só o que ainda não terminou; faixas já baixadas e a playlist copiada ficam. */
        fun cancel() {
            val downloads = downloadUtil.downloads.value
            currentBatchIds()
                .filter { downloads[it]?.state != Download.STATE_COMPLETED }
                .forEach { id -> DownloadService.sendRemoveDownload(context, ExoDownloadService::class.java, id, false) }
            val st = _state.value
            if (st is State.Downloading) _state.value = st.copy(cancelled = true, finished = true)
            synchronized(lock) { job?.cancel() }
        }

        fun dismiss() {
            synchronized(lock) {
                val st = _state.value
                // Fechar a janela não interrompe os downloads: eles seguem na tela Downloads.
                if (st !is State.Downloading || st.finished) {
                    job?.cancel()
                    job = null
                    generation++
                    _state.value = State.Idle
                }
            }
        }

        private fun publish(
            current: Int,
            state: State,
        ) {
            synchronized(lock) {
                if (current == generation) _state.value = state
            }
        }

        private companion object {
            const val TAG = "PlaylistDownloadCopy"
            const val PAUSED_STOP_REASON = 1
        }
    }
