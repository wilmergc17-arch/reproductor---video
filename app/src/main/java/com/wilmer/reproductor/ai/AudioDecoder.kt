package com.wilmer.reproductor.ai

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteOrder

/**
 * Saca el audio de un video y lo entrega en trozos mono de 16 kHz, sin reproducirlo.
 * Usa el decodificador del propio teléfono (MediaCodec), así que sirve para los mismos
 * formatos que el teléfono ya sabe abrir (AAC, MP3, Opus, AC3 en muchos equipos…).
 */
class AudioDecoder(private val context: Context, private val uri: Uri) {

    /** Duración del audio en milisegundos, o 0 si el archivo no la dice. */
    var durationMs: Long = 0
        private set

    /**
     * Decodifica desde [fromMs] hasta [toMs] (o el final). [onSamples] recibe la posición en ms
     * del primer valor del trozo y las muestras.
     */
    suspend fun decode(fromMs: Long, toMs: Long?, onSamples: suspend (startMs: Long, samples: FloatArray) -> Unit) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("Este video no tiene audio")
            val format = extractor.getTrackFormat(track)
            if (format.containsKey(MediaFormat.KEY_DURATION)) durationMs = format.getLong(MediaFormat.KEY_DURATION) / 1_000
            extractor.selectTrack(track)
            if (fromMs > 0) extractor.seekTo(fromMs * 1_000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            val resampler = Resampler()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var scratch = FloatArray(0)
            // Posición (en muestras de 16 kHz) desde que empieza lo que se entrega
            var emittedStartMs = -1L
            var emitted = 0L

            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        val timeUs = extractor.sampleTime
                        if (size < 0 || (toMs != null && timeUs > toMs * 1_000)) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, timeUs, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    outIndex >= 0 -> {
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        val buffer = codec.getOutputBuffer(outIndex)
                        if (buffer != null && info.size > 0 && info.presentationTimeUs >= fromMs * 1_000 - 50_000) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            buffer.order(ByteOrder.nativeOrder())
                            val count: Int
                            if (floatPcm) {
                                val fb = buffer.asFloatBuffer()
                                count = fb.remaining()
                                if (scratch.size < count) scratch = FloatArray(count)
                                fb.get(scratch, 0, count)
                            } else {
                                val sb = buffer.asShortBuffer()
                                count = sb.remaining()
                                if (scratch.size < count) scratch = FloatArray(count)
                                for (k in 0 until count) scratch[k] = sb.get() / 32_768f
                            }
                            val out = resampler.process(scratch, count, sampleRate, channels)
                            if (emittedStartMs < 0) emittedStartMs = info.presentationTimeUs / 1_000
                            if (out.isNotEmpty()) {
                                onSamples(emittedStartMs + emitted * 1_000 / SAMPLE_RATE, out)
                                emitted += out.size
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
    }
}
