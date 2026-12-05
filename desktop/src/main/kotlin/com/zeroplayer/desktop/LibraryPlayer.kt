package com.zeroplayer.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.zeroplayer.tidalsync.LibraryDedup
import com.zeroplayer.tidalsync.LocalFile
import java.io.File
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

data class LocalTrack(
    val file: File,
    val title: String,
    val folder: String,
    val format: String,
)

/** Biblioteca local: varre uma pasta (FLAC, WAV, MP3) e toca em qualidade original, sem reamostrar. */
class LibraryPlayer(
    private val store: DesktopStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var playJob: Job? = null

    @Volatile private var line: SourceDataLine? = null

    @Volatile private var paused = false

    var folder by mutableStateOf(store.libraryDir)
    var tracks by mutableStateOf<List<LocalTrack>>(emptyList())
    var filter by mutableStateOf("")
    var current by mutableStateOf<LocalTrack?>(null)
    var playing by mutableStateOf(false)
    var info by mutableStateOf("")
    var message by mutableStateOf<String?>(null)
    var scanning by mutableStateOf(false)

    init {
        if (folder.isNotBlank()) scan(folder)
    }

    /** Fila de reprodução; vazia = segue a ordem da biblioteca. */
    var queue by mutableStateOf<List<LocalTrack>>(emptyList())

    /** Últimas músicas tocadas (mais recente primeiro), guardadas entre execuções. */
    var history by mutableStateOf(store.history())

    fun localFiles(): List<LocalFile> =
        tracks.map { t ->
            val (artist, title) = LibraryDedup.splitFileName(t.title)
            LocalFile(t.file.absolutePath, artist.ifBlank { t.folder }, title, t.file.extension)
        }

    fun playQueue(files: List<LocalFile>) {
        val byPath = tracks.associateBy { it.file.absolutePath }
        queue = files.mapNotNull { byPath[it.path] }
        queue.firstOrNull()?.let(::play)
    }

    fun clearQueue() {
        queue = emptyList()
    }

    var duplicates by mutableStateOf<List<LibraryDedup.Group>>(emptyList())

    /** Procura cópias da mesma música (por "Artista - Título" no nome ou pasta do artista) e escolhe a melhor. */
    fun findDuplicates() {
        val items =
            tracks.map { t ->
                val (artist, title) = LibraryDedup.splitFileName(t.title)
                LibraryDedup.Item(t.file.absolutePath, artist.ifBlank { t.folder }, title, t.file.extension, t.file.length())
            }
        duplicates = LibraryDedup.plan(items)
        message = if (duplicates.isEmpty()) "Nenhuma duplicata encontrada." else null
    }

    /** Move (nunca apaga) as cópias inferiores para a pasta _duplicatas dentro da biblioteca. */
    fun moveDuplicates() {
        val target = File(folder, "_duplicatas").apply { mkdirs() }
        var moved = 0
        duplicates.flatMap { it.remove }.forEach { item ->
            val src = File(item.id)
            var dest = File(target, src.name)
            var n = 1
            while (dest.exists()) dest = File(target, "${src.nameWithoutExtension} ($n).${src.extension}").also { n++ }
            if (src.renameTo(dest)) moved++
        }
        duplicates = emptyList()
        message = "$moved arquivos movidos para ${target.name}. Nada foi apagado."
        scan(folder)
    }

    fun visible(): List<LocalTrack> =
        if (filter.isBlank()) tracks else tracks.filter { it.title.contains(filter, true) || it.folder.contains(filter, true) }

    fun scan(path: String) {
        folder = path
        store.libraryDir = path
        scope.launch {
            scanning = true
            message = null
            val found =
                withContext(Dispatchers.IO) {
                    File(path)
                        .walkTopDown()
                        .onEnter { it.isDirectory }
                        .filter { it.isFile && it.extension.lowercase() in EXTENSIONS }
                        .map { LocalTrack(it, it.nameWithoutExtension, it.parentFile?.name.orEmpty(), it.extension.uppercase()) }
                        .sortedWith(compareBy({ it.folder.lowercase() }, { it.title.lowercase() }))
                        .toList()
                }
            tracks = found
            scanning = false
            if (found.isEmpty()) message = "Nenhum arquivo FLAC, WAV ou MP3 encontrado nessa pasta."
        }
    }

    fun play(track: LocalTrack) {
        stopInternal()
        current = track
        message = null
        history = (listOf(track.file.absolutePath) + history.filter { it != track.file.absolutePath }).take(200)
        store.saveHistory(history)
        playJob =
            scope.launch(Dispatchers.IO) {
                runCatching {
                    AudioSystem.getAudioInputStream(track.file).use { source ->
                        val pcm = toPcm(source)
                        pcm.use { stream ->
                            val format = stream.format
                            val sdl = AudioSystem.getSourceDataLine(format)
                            sdl.open(format)
                            sdl.start()
                            line = sdl
                            info = describe(format)
                            playing = true
                            paused = false
                            val buffer = ByteArray(32 * 1024)
                            while (isActive) {
                                if (paused) {
                                    Thread.sleep(50)
                                    continue
                                }
                                val n = stream.read(buffer)
                                if (n < 0) break
                                sdl.write(buffer, 0, n)
                            }
                            if (isActive) sdl.drain()
                            sdl.stop()
                            sdl.close()
                        }
                    }
                }.onFailure { e ->
                    if (e !is kotlinx.coroutines.CancellationException) message = "Não foi possível tocar ${track.title}: ${e.message}"
                }
                line = null
                playing = false
                if (isActive) next()
            }
    }

    fun togglePause() {
        if (current == null) return
        paused = !paused
        playing = !paused
        line?.let { if (paused) it.stop() else it.start() }
    }

    fun stop() {
        stopInternal()
        current = null
        info = ""
    }

    fun next() {
        val list = queue.ifEmpty { visible() }
        val index = list.indexOfFirst { it == current }
        list.getOrNull(index + 1)?.let(::play)
    }

    fun previous() {
        val list = queue.ifEmpty { visible() }
        val index = list.indexOfFirst { it == current }
        list.getOrNull(index - 1)?.let(::play)
    }

    private fun stopInternal() {
        playJob?.cancel()
        line?.let {
            runCatching {
                it.stop()
                it.flush()
                it.close()
            }
        }
        line = null
        playing = false
    }

    /** Converte para PCM mantendo taxa e profundidade originais (FLAC 24-bit/96 kHz continua 24-bit/96 kHz). */
    private fun toPcm(source: AudioInputStream): AudioInputStream {
        val f = source.format
        if (f.encoding == AudioFormat.Encoding.PCM_SIGNED) return source
        val bits = if (f.sampleSizeInBits > 0) f.sampleSizeInBits else 16
        val target =
            AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                f.sampleRate,
                bits,
                f.channels,
                f.channels * bits / 8,
                f.sampleRate,
                false,
            )
        return AudioSystem.getAudioInputStream(target, source)
    }

    private fun describe(f: AudioFormat): String = "${f.sampleSizeInBits}-bit / ${"%.1f".format(f.sampleRate / 1000)} kHz · ${f.channels} canais"

    companion object {
        val EXTENSIONS = setOf("flac", "wav", "mp3")
    }
}
