package moe.rukamori.archivetune.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.constants.DownloadLocationUriKey
import moe.rukamori.archivetune.constants.FlacQuality
import moe.rukamori.archivetune.constants.FlacDownloadQualityKey
import moe.rukamori.archivetune.db.entities.ArtistEntity
import moe.rukamori.archivetune.db.entities.Song
import moe.rukamori.archivetune.db.entities.SongEntity
import moe.rukamori.archivetune.extensions.toEnum
import moe.rukamori.archivetune.utils.dataStore
import moe.rukamori.archivetune.utils.getAsync
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime

class FlacDownloadWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    private val safDirectoryManager = SafDirectoryManager(context)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val songId = inputData.getString("songId") ?: return@withContext Result.failure()
        val title = inputData.getString("title") ?: return@withContext Result.failure()
        val artist = inputData.getString("artist") ?: return@withContext Result.failure()
        val album = inputData.getString("album") ?: return@withContext Result.failure()

        createNotificationChannel()
        setForeground(createForegroundInfo(title))

        val treeUriString = context.dataStore.getAsync(DownloadLocationUriKey, "")

        val entryPoint =
            EntryPointAccessors.fromApplication(context.applicationContext, FlacDownloaderEntryPoint::class.java)

        val song =
            entryPoint.database().song(songId).first()
                ?: Song(
                    song = SongEntity(id = songId, title = title, albumName = album),
                    artists = listOf(ArtistEntity(id = artist, name = artist)),
                )

        val quality =
            context.dataStore.getAsync(FlacDownloadQualityKey, FlacQuality.HI_RES.name).toEnum(FlacQuality.HI_RES)

        val requestedBits = if (quality == FlacQuality.CD) 16 else 24

        val baseName = sanitizeFileName(title)
        val fileName = "$baseName.flac"

        // 1) Já existe a mesma faixa (mesmo com outro nome/acento/feat.), íntegra e com qualidade suficiente?
        val treeUri = treeUriString.takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
        val safAlbumDir =
            if (treeUri != null) {
                safDirectoryManager.getOrCreateAlbumDirectory(treeUri, artist, album) ?: return@withContext Result.failure()
            } else {
                null
            }
        val localAlbumDir =
            if (treeUri == null) {
                val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                File(File(File(musicDir, "YumaPlayer"), sanitizeFileName(artist)), sanitizeFileName(album)).also {
                    if (!it.exists()) it.mkdirs()
                }
            } else {
                null
            }
        if (safAlbumDir != null) {
            val names = safAlbumDir.listFiles().mapNotNull { it.name }
            val match = LibraryCheck.findExisting(title, names)?.let { safAlbumDir.findFile(it) }
            if (match != null && match.exists()) {
                val header = readHeader { context.contentResolver.openInputStream(match.uri) }
                val info = LibraryCheck.parseStreamInfo(header)
                if (LibraryCheck.isHealthy(match.length(), header) &&
                    LibraryCheck.existingIsAdequate(info, requestedBits, 44100)
                ) {
                    entryPoint.database().update(song.song.copy(dateDownload = LocalDateTime.now()))
                    return@withContext Result.success()
                }
            }
        } else if (localAlbumDir != null) {
            val names = localAlbumDir.list()?.toList().orEmpty()
            val match = LibraryCheck.findExisting(title, names)?.let { File(localAlbumDir, it) }
            if (match != null && match.exists()) {
                val header = readHeader { match.inputStream() }
                val info = LibraryCheck.parseStreamInfo(header)
                if (LibraryCheck.isHealthy(match.length(), header) &&
                    LibraryCheck.existingIsAdequate(info, requestedBits, 44100)
                ) {
                    entryPoint.database().update(song.song.copy(dateDownload = LocalDateTime.now()))
                    return@withContext Result.success()
                }
            }
        }

        // 2) Só agora consulta a fonte: evita ir à rede quando a faixa já está na biblioteca.
        val streamUrl = entryPoint.losslessStreamResolver().resolve(song, quality)
        if (streamUrl == null) {
            showDownloadError(title)
            return@withContext Result.failure()
        }

        // 3) Baixa para um arquivo temporário privado: um download interrompido nunca aparece na biblioteca.
        val tmpDir = File(context.cacheDir, "flac_download").apply { mkdirs() }
        val tmp = File(tmpDir, "${id}.part")
        if (tmp.exists()) tmp.delete() // começa limpo; a retomada por Range acontece dentro de downloadResilient
        try {
            // 3b) Baixa com retomada por Range e novas tentativas internas contra a MESMA URL já
            // resolvida: quedas de conexão e status transitórios (429/5xx) não recomeçam do zero,
            // e um arquivo menor que o tamanho anunciado nunca é dado por concluído.
            when (downloadResilient(streamUrl.url, tmp)) {
                DlResult.OK -> Unit
                DlResult.RETRY ->
                    return@withContext if (runAttemptCount < MAX_NETWORK_ATTEMPTS) {
                        Result.retry()
                    } else {
                        showDownloadError(title)
                        Result.failure()
                    }
                DlResult.FAIL -> {
                    showDownloadError(title)
                    return@withContext Result.failure()
                }
            }

            // 4) Confere o que chegou: FLAC nativo íntegro recebe tags + capa; outro formato não é chamado de FLAC.
            val header = readHeader { tmp.inputStream() }
            val container = FlacMetadataWriter.sniffContainer(header)
            if (container == "flac" && !LibraryCheck.isHealthy(tmp.length(), header)) {
                showDownloadError(title)
                return@withContext Result.failure()
            }
            if (container == "desconhecido") {
                showDownloadError(title)
                return@withContext Result.failure()
            }
            val ext = if (container == "flac") "flac" else container
            val mime = when (ext) {
                "flac" -> "audio/flac"
                "m4a" -> "audio/mp4"
                "ogg" -> "audio/ogg"
                else -> "audio/mpeg"
            }
            val cover = fetchCover(streamUrl.coverArtUrl ?: song.song.thumbnailUrl)
            val tags = FlacMetadataWriter.Tags(
                title = song.song.title.ifBlank { title },
                artists = song.artists.map { it.name }.filter { it.isNotBlank() }.ifEmpty { listOf(artist) },
                album = song.song.albumName ?: album.takeIf { it.isNotBlank() },
                date = song.song.year?.toString(),
                isrc = song.song.isrc,
            )

            // Só substitui um arquivo existente (quebrado ou de qualidade menor) depois que o novo está pronto.
            var savedPath = ""
            if (safAlbumDir != null) {
                safAlbumDir.listFiles().mapNotNull { it.name }
                    .let { LibraryCheck.findExisting(title, it) }
                    ?.let { safAlbumDir.findFile(it) }?.delete()
                val file = safAlbumDir.createFile(mime, "$baseName.$ext") ?: return@withContext Result.failure()
                try {
                    val out = context.contentResolver.openOutputStream(file.uri) ?: error("Sem acesso à pasta")
                    out.use { o -> writeFinal(tmp, o, container, tags, cover) }
                } catch (e: Exception) {
                    file.delete()
                    throw e
                }
                savedPath = file.uri.path ?: fileName
            } else if (localAlbumDir != null) {
                localAlbumDir.list()?.toList().orEmpty()
                    .let { LibraryCheck.findExisting(title, it) }
                    ?.let { File(localAlbumDir, it) }?.delete()
                val file = File(localAlbumDir, "$baseName.$ext")
                try {
                    FileOutputStream(file).use { o -> writeFinal(tmp, o, container, tags, cover) }
                } catch (e: Exception) {
                    file.delete()
                    throw e
                }
                savedPath = file.absolutePath
            }
            entryPoint.database().update(song.song.copy(dateDownload = LocalDateTime.now()))
            withContext(Dispatchers.Main) {
                val msg = context.getString(R.string.flac_download_saved, savedPath) +
                    if (container != "flac") " (${ext.uppercase()})" else ""
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
            Result.success()
        } catch (e: IOException) {
            // Queda de conexão / timeout: retenta (com backoff do WorkManager) até um limite,
            // em vez de falhar o download de vez no primeiro tropeço de rede.
            if (runAttemptCount < MAX_NETWORK_ATTEMPTS) {
                Result.retry()
            } else {
                showDownloadError(title)
                Result.failure()
            }
        } catch (e: Exception) {
            showDownloadError(title)
            return@withContext Result.failure()
        } finally {
            tmp.delete()
            safDirectoryManager.clearCache()
        }
    }

    private enum class DlResult { OK, RETRY, FAIL }

    /**
     * Baixa [streamUrl] para [tmp] de forma resiliente, SEM recomeçar do zero a cada tropeço:
     * retoma por HTTP Range contra a mesma URL já resolvida, repete em quedas de conexão e em
     * status transitórios (429/5xx), e nunca dá por concluído um arquivo menor que o tamanho
     * anunciado. Esgotadas as tentativas internas, devolve RETRY para o WorkManager reagendar
     * (aí a URL é resolvida de novo, do começo).
     */
    private suspend fun downloadResilient(streamUrl: String, tmp: File): DlResult {
        var attempt = 0
        while (true) {
            val existing = if (tmp.exists()) tmp.length() else 0L
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", DOWNLOAD_USER_AGENT)
                    setRequestProperty("Referer", "https://music.youtube.com/")
                    if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
                    connectTimeout = 10_000
                    readTimeout = 30_000
                }
                conn.connect()
                val code = conn.responseCode
                if (code in RETRYABLE_STATUS) {
                    if (++attempt > MAX_INTERNAL_RETRIES) return DlResult.RETRY
                    backoff(attempt)
                    continue
                }
                val append: Boolean
                val total: Long
                when (code) {
                    HttpURLConnection.HTTP_PARTIAL -> {
                        append = true
                        total = parseTotal(conn, existing)
                    }
                    HttpURLConnection.HTTP_OK -> {
                        append = false
                        total = conn.contentLengthLong
                        if (existing > 0L) tmp.delete() // servidor ignorou o Range: recomeça o arquivo
                    }
                    416 -> { // Range inválido/fora de faixa: descarta o parcial e recomeça limpo
                        tmp.delete()
                        if (++attempt > MAX_INTERNAL_RETRIES) return DlResult.RETRY
                        backoff(attempt)
                        continue
                    }
                    else -> return DlResult.FAIL
                }
                FileOutputStream(tmp, append).use { out ->
                    conn.inputStream.use { it.copyTo(out) }
                }
                val got = tmp.length()
                if (total > 0L && got < total) {
                    // Caiu no meio: retoma de onde parou na próxima volta.
                    if (++attempt > MAX_INTERNAL_RETRIES) return DlResult.RETRY
                    backoff(attempt)
                    continue
                }
                return DlResult.OK
            } catch (e: IOException) {
                // Mantém o .part para retomar por Range na próxima volta.
                if (++attempt > MAX_INTERNAL_RETRIES) return DlResult.RETRY
                backoff(attempt)
            } finally {
                conn?.disconnect()
            }
        }
    }

    /** Tamanho total do recurso: do cabeçalho Content-Range (resposta 206) ou, na falta, do Content-Length. */
    private fun parseTotal(conn: HttpURLConnection, existing: Long): Long {
        val fromRange =
            conn.getHeaderField("Content-Range")?.substringAfterLast('/', "")?.trim()?.toLongOrNull()
        if (fromRange != null && fromRange > 0L) return fromRange
        val cl = conn.contentLengthLong
        return if (cl > 0L) existing + cl else -1L
    }

    /** Espera progressiva com pequena variação, entre tentativas internas de download. */
    private suspend fun backoff(attempt: Int) {
        val base = (400L shl (attempt - 1)).coerceAtMost(8_000L)
        delay(base + (0..250).random())
    }

    /** FLAC nativo: grava tags e capa sem mexer no áudio. Outros contêineres: copia como estão. */
    private fun writeFinal(
        tmp: File,
        out: OutputStream,
        container: String,
        tags: FlacMetadataWriter.Tags,
        cover: ByteArray?,
    ) {
        tmp.inputStream().buffered().use { input ->
            if (container == "flac") {
                FlacMetadataWriter.rewrite(input, out, tags, cover)
            } else {
                input.copyTo(out)
            }
        }
    }

    /** Capa em boa resolução (o YouTube Music aceita pedir o tamanho na URL). Falha = sem capa. */
    private fun fetchCover(url: String?): ByteArray? {
        if (url.isNullOrBlank() || !url.startsWith("http")) return null
        val big = url.replace(Regex("=w\\d+-h\\d+[^/]*$"), "=w1200-h1200")
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(big).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 15_000
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            bytes.takeIf { it.size in 1..(8 * 1024 * 1024) && FlacMetadataWriter.imageMime(it) != null }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun readHeader(open: () -> InputStream?): ByteArray =
        try {
            open()?.use { input ->
                val buf = ByteArray(42)
                var read = 0
                while (read < buf.size) {
                    val n = input.read(buf, read, buf.size - read)
                    if (n <= 0) break
                    read += n
                }
                buf.copyOf(read)
            } ?: ByteArray(0)
        } catch (_: Exception) {
            ByteArray(0)
        }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(
                    "download",
                    context.getString(R.string.downloading),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        }
    }

    private fun showDownloadError(title: String) {
        createNotificationChannel()
        val notification =
            NotificationCompat.Builder(context, "download")
                .setContentTitle(context.getString(R.string.flac_download_failed))
                .setContentText(title)
                .setSmallIcon(R.drawable.error)
                .build()
        NotificationManagerCompat.from(context).notify(title.hashCode(), notification)
    }

    private fun createForegroundInfo(title: String): ForegroundInfo {
        val notification = NotificationCompat.Builder(context, "download")
            .setContentTitle(context.getString(R.string.downloading))
            .setContentText(title)
            .setSmallIcon(R.drawable.download)
            .setOngoing(true)
            .build()

        return if (Build.VERSION.SDK_INT >= 34) {
            ForegroundInfo(
                title.hashCode(),
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                title.hashCode(),
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(title.hashCode(), notification)
        }
    }

    private companion object {
        // Máximo de reagendamentos do worker (WorkManager) em erro de rede antes de desistir.
        const val MAX_NETWORK_ATTEMPTS = 5
        // Máximo de tentativas internas (com retomada por Range) dentro de um único download.
        const val MAX_INTERNAL_RETRIES = 4
        const val DOWNLOAD_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        // Status HTTP transitórios que merecem nova tentativa (rede/limite), não falha imediata.
        val RETRYABLE_STATUS = setOf(408, 425, 429, 500, 502, 503, 504)
    }
}
