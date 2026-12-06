package moe.rukamori.archivetune.download

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.nio.ByteOrder

/**
 * Decodifica um trecho (do meio da faixa, ~12 s, mono) para a análise espectral.
 * Usa o decodificador do próprio Android; nada é gravado.
 */
object PcmSampler {
    data class Sample(val samples: FloatArray, val sampleRate: Int)

    fun decode(context: Context, file: File?, uri: Uri?, seconds: Int = 12): Sample? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            when {
                file != null -> extractor.setDataSource(file.absolutePath)
                uri != null -> extractor.setDataSource(context, uri, null)
                else -> return null
            }
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val sr = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            if (format.containsKey(MediaFormat.KEY_DURATION)) {
                val durUs = format.getLong(MediaFormat.KEY_DURATION)
                extractor.seekTo((durUs / 2 - seconds * 500_000L).coerceAtLeast(0), MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            val target = sr * seconds
            val out = FloatArray(target)
            var filled = 0
            var inputDone = false
            val info = MediaCodec.BufferInfo()
            var outEncoding = AudioFormat.ENCODING_PCM_16BIT
            var idle = 0
            while (filled < target && idle < 200) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) outEncoding = f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                    outIdx >= 0 -> {
                        idle = 0
                        val buf = codec.getOutputBuffer(outIdx)!!.order(ByteOrder.nativeOrder())
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        if (outEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                            val fb = buf.asFloatBuffer()
                            while (fb.remaining() >= channels && filled < target) {
                                var sum = 0f
                                repeat(channels) { sum += fb.get() }
                                out[filled++] = sum / channels
                            }
                        } else {
                            val sb = buf.asShortBuffer()
                            while (sb.remaining() >= channels && filled < target) {
                                var sum = 0f
                                repeat(channels) { sum += sb.get() / 32768f }
                                out[filled++] = sum / channels
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                    else -> idle++
                }
            }
            Sample(out.copyOf(filled), sr)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }
}
