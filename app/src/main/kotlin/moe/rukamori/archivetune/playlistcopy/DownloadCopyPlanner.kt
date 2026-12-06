package moe.rukamori.archivetune.playlistcopy

/**
 * Regras puras da função "Copiar playlist para Downloads" (sem Android, testáveis na JVM).
 *
 * Um registro de "baixada" no banco não basta: [RecordState.COMPLETED_BROKEN] é quando o gerenciador
 * de downloads diz "concluída" mas os bytes no cache não cobrem o arquivo inteiro (apagado, incompleto
 * ou corrompido). Essas faixas são baixadas de novo; as íntegras nunca são baixadas outra vez.
 */
object DownloadCopyPlanner {
    data class Item(
        val songId: String,
        val title: String,
        val artist: String = "",
        val isLocalFile: Boolean = false,
    )

    enum class RecordState { NONE, IN_PROGRESS, PAUSED_OR_FAILED, COMPLETED_INTACT, COMPLETED_BROKEN }

    enum class Action {
        /** Nova entrada na fila de downloads. */
        QUEUE,

        /** Registro "concluído" com arquivo ausente/incompleto: remove o registro e baixa de novo. */
        REDOWNLOAD,

        /** Pausada ou com erro antes: retoma. */
        RESUME,

        /** Já está baixando ou na fila: só acompanha. */
        TRACK,

        /** Já baixada e íntegra: ignorada. */
        SKIP_STORED,

        /** Arquivo local do aparelho: já está offline, ignorada. */
        SKIP_LOCAL,
    }

    data class Step(val item: Item, val action: Action)

    data class Plan(
        val steps: List<Step>,
        val duplicatesRemoved: Int,
    ) {
        val toTransfer: List<Step> get() = steps.filter { it.action in TRANSFER }
        val skippedStored: Int get() = steps.count { it.action == Action.SKIP_STORED }
        val skippedLocal: Int get() = steps.count { it.action == Action.SKIP_LOCAL }
        val redownloads: Int get() = steps.count { it.action == Action.REDOWNLOAD }

        /** Faixas que o lote acompanha até o fim (as que vão ou já estão indo para a fila). */
        val trackedIds: List<String> get() = steps.filter { it.action in TRANSFER || it.action == Action.TRACK }.map { it.item.songId }
    }

    private val TRANSFER = setOf(Action.QUEUE, Action.REDOWNLOAD, Action.RESUME)

    fun plan(
        items: List<Item>,
        selectedIds: Set<String>?,
        recordState: (String) -> RecordState,
    ): Plan {
        val seen = HashSet<String>()
        var duplicates = 0
        val steps = ArrayList<Step>(items.size)
        for (item in items) {
            if (selectedIds != null && item.songId !in selectedIds) continue
            if (!seen.add(item.songId)) {
                duplicates++
                continue
            }
            val action =
                if (item.isLocalFile) {
                    Action.SKIP_LOCAL
                } else {
                    when (recordState(item.songId)) {
                        RecordState.NONE -> Action.QUEUE
                        RecordState.IN_PROGRESS -> Action.TRACK
                        RecordState.PAUSED_OR_FAILED -> Action.RESUME
                        RecordState.COMPLETED_INTACT -> Action.SKIP_STORED
                        RecordState.COMPLETED_BROKEN -> Action.REDOWNLOAD
                    }
                }
            steps += Step(item, action)
        }
        return Plan(steps, duplicates)
    }

    /**
     * Estado de um registro do gerenciador de downloads.
     * @param state constante de [androidx.media3.exoplayer.offline.Download] (null = sem registro)
     * @param bytesCachedContiguous bytes contínuos no cache a partir do início
     * @param contentLength tamanho total conhecido (<= 0 = desconhecido)
     */
    fun classify(state: Int?, bytesCachedContiguous: Long, contentLength: Long): RecordState =
        when (state) {
            null, STATE_REMOVING -> RecordState.NONE
            STATE_QUEUED, STATE_DOWNLOADING, STATE_RESTARTING -> RecordState.IN_PROGRESS
            STATE_STOPPED, STATE_FAILED -> RecordState.PAUSED_OR_FAILED
            STATE_COMPLETED ->
                if (contentLength > 0L && bytesCachedContiguous >= contentLength) {
                    RecordState.COMPLETED_INTACT
                } else {
                    RecordState.COMPLETED_BROKEN
                }
            else -> RecordState.NONE
        }

    data class Progress(
        val total: Int,
        val completed: Int,
        val downloading: Int,
        val queued: Int,
        val paused: Int,
        val failed: Int,
        val unavailable: Int,
    ) {
        val finished: Boolean get() = total > 0 && completed + failed + unavailable >= total
        val fraction: Float get() = if (total == 0) 1f else (completed + failed + unavailable).toFloat() / total
    }

    /** Resume o lote. [unavailableIds] = faixas sem correspondência na fonte (falha de busca/match). */
    fun progress(
        trackedIds: List<String>,
        states: (String) -> Int?,
        unavailableIds: Set<String> = emptySet(),
    ): Progress {
        var completed = 0
        var downloading = 0
        var queued = 0
        var paused = 0
        var failed = 0
        var unavailable = 0
        for (id in trackedIds) {
            when (states(id)) {
                STATE_COMPLETED -> completed++
                STATE_DOWNLOADING, STATE_RESTARTING -> downloading++
                STATE_QUEUED, null -> queued++
                STATE_STOPPED -> paused++
                STATE_FAILED -> if (id in unavailableIds) unavailable++ else failed++
                else -> queued++
            }
        }
        return Progress(trackedIds.size, completed, downloading, queued, paused, failed, unavailable)
    }

    // Mesmos valores de androidx.media3.exoplayer.offline.Download (repetidos para ficar puro/testável).
    const val STATE_QUEUED = 0
    const val STATE_STOPPED = 1
    const val STATE_DOWNLOADING = 2
    const val STATE_COMPLETED = 3
    const val STATE_FAILED = 4
    const val STATE_REMOVING = 5
    const val STATE_RESTARTING = 7
}
