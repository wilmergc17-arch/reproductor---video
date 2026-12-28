package com.wilmer.reproductor.ai

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Idiomas que se ofrecen. [code] es el código de dos letras que usan Whisper y ML Kit. */
data class SubtitleLanguage(val code: String, val label: String)

val TARGET_LANGUAGES = listOf(
    SubtitleLanguage("es", "Español"),
    SubtitleLanguage("en", "Inglés"),
    SubtitleLanguage("pt", "Portugués"),
    SubtitleLanguage("fr", "Francés"),
    SubtitleLanguage("it", "Italiano"),
    SubtitleLanguage("de", "Alemán"),
)

/** "" = que la IA lo detecte sola. */
val SOURCE_LANGUAGES = listOf(
    SubtitleLanguage("", "Detectar solo"),
    SubtitleLanguage("en", "Inglés"),
    SubtitleLanguage("es", "Español"),
    SubtitleLanguage("ja", "Japonés"),
    SubtitleLanguage("ko", "Coreano"),
    SubtitleLanguage("zh", "Chino"),
    SubtitleLanguage("pt", "Portugués"),
    SubtitleLanguage("fr", "Francés"),
    SubtitleLanguage("it", "Italiano"),
    SubtitleLanguage("de", "Alemán"),
    SubtitleLanguage("ru", "Ruso"),
    SubtitleLanguage("hi", "Hindi"),
)

data class AiOptions(val model: WhisperModel, val source: String, val target: String)

sealed interface AiStatus {
    data object Idle : AiStatus
    data class Downloading(val what: String, val fraction: Float) : AiStatus
    data class Preparing(val what: String) : AiStatus
    /** [fraction]: parte del video ya escuchada. */
    data class Working(val fraction: Float, val language: String?) : AiStatus
    data object Done : AiStatus
    data class Failed(val message: String) : AiStatus
}

data class AiState(
    val videoId: String? = null,
    val cues: List<Cue> = emptyList(),
    val status: AiStatus = AiStatus.Idle,
    /** Mostrar u ocultar los subtítulos de IA en pantalla. */
    val visible: Boolean = true,
    /** Ya había subtítulos guardados de una vez anterior (completos o a medias). */
    val fromCache: Boolean = false,
)

/**
 * Subtítulos traducidos con IA, todo dentro del teléfono:
 * 1. se saca el audio del video (MediaCodec),
 * 2. un detector de voz (Silero VAD) corta los pedazos donde alguien habla,
 * 3. Whisper (con sherpa-onnx) los pasa a texto en su idioma,
 * 4. el traductor de ML Kit de Google, que funciona sin internet, lo traduce,
 * 5. se guarda como .srt para que la próxima vez salga al instante.
 * Lo único que pide internet es bajar los modelos la primera vez.
 */
object AiSubtitles {
    private const val TAG = "AiSubtitles"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val _state = MutableStateFlow(AiState())
    val state: StateFlow<AiState> = _state.asStateFlow()

    // ---------- Preferencias ----------

    fun options(context: Context): AiOptions {
        val p = prefs(context)
        return AiOptions(
            model = WhisperModel.byId(p.getString("modelo", null)),
            source = p.getString("idioma_video", "") ?: "",
            target = p.getString("traducir_a", "es") ?: "es",
        )
    }

    fun saveOptions(context: Context, o: AiOptions) {
        prefs(context).edit()
            .putString("modelo", o.model.id)
            .putString("idioma_video", o.source)
            .putString("traducir_a", o.target)
            .apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("subtitulos_ia", Context.MODE_PRIVATE)

    // ---------- Video actual ----------

    /** Al abrir o cambiar de video: carga los subtítulos guardados, si hay. */
    fun open(context: Context, videoId: String) {
        if (_state.value.videoId == videoId) return
        cancel()
        val target = options(context).target
        val saved = cacheFile(context, videoId, target).takeIf { it.exists() }
            ?.let { runCatching { Srt.parse(it.readText()) }.getOrNull() }
            .orEmpty()
        _state.value = AiState(
            videoId = videoId,
            cues = saved,
            status = if (saved.isNotEmpty()) AiStatus.Done else AiStatus.Idle,
            visible = true,
            fromCache = saved.isNotEmpty(),
        )
    }

    fun setVisible(visible: Boolean) = _state.update { it.copy(visible = visible) }

    val isRunning: Boolean get() = job?.isActive == true

    fun cancel() {
        job?.cancel()
        job = null
        _state.update { s -> if (s.status is AiStatus.Done || s.status is AiStatus.Failed) s else s.copy(status = AiStatus.Idle) }
    }

    /** Al cerrar el reproductor. */
    fun close() {
        cancel()
        _state.value = AiState()
    }

    /**
     * Empieza a generar los subtítulos de [uri] desde [fromMs] (donde va el video, para que salgan
     * cuanto antes) hasta el final, y luego desde el inicio hasta [fromMs].
     */
    fun start(context: Context, videoId: String, uri: Uri, fromMs: Long, durationMs: Long, options: AiOptions) {
        val app = context.applicationContext
        saveOptions(app, options)
        job?.cancel()
        _state.value = AiState(videoId = videoId, status = AiStatus.Preparing("Preparando…"), visible = true)
        job = scope.launch {
            try {
                run(app, videoId, uri, fromMs.coerceAtLeast(0), durationMs, options)
            } catch (e: CancellationException) {
                saveCache(app, videoId, options.target)
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "Fallo al generar subtítulos", e)
                saveCache(app, videoId, options.target)
                setStatus(videoId, AiStatus.Failed(friendly(e)))
            }
        }
    }

    private suspend fun run(context: Context, videoId: String, uri: Uri, fromMs: Long, knownDurationMs: Long, o: AiOptions) {
        // 1. Modelos
        if (!o.model.isDownloaded(context)) {
            setStatus(videoId, AiStatus.Downloading("modelo de voz ${o.model.label.lowercase()}", 0f))
            downloadModel(context, o.model) { done, total ->
                setStatus(videoId, AiStatus.Downloading("modelo de voz ${o.model.label.lowercase()}", done.toFloat() / total))
            }
        }
        setStatus(videoId, AiStatus.Preparing("Cargando la IA…"))
        val translators = Translators(o.target)
        var recognizer = withContext(Dispatchers.Default) { createRecognizer(context, o.model, o.source) }
        val vad = Vad(context.assets, vadConfig())
        val votes = mutableMapOf<String, Int>()
        var fixedLanguage: String? = o.source.ifEmpty { null }
        try {
            val decoder = AudioDecoder(context, uri)
            val ranges = buildList {
                add(fromMs to null)
                if (fromMs > 1_000) add(0L to fromMs)
            }
            var heardMs = 0L
            for ((rangeStart, rangeEnd) in ranges) {
                vad.reset()
                var baseMs = -1L
                var fed = 0L
                val window = FloatArray(VAD_WINDOW)
                var filled = 0

                suspend fun drain() {
                    while (!vad.empty()) {
                        val seg = vad.front()
                        vad.pop()
                        val startMs = baseMs + seg.start * 1_000 / AudioDecoder.SAMPLE_RATE
                        val endMs = startMs + seg.samples.size * 1_000L / AudioDecoder.SAMPLE_RATE
                        val stream = recognizer.createStream()
                        val result = try {
                            stream.acceptWaveform(seg.samples, AudioDecoder.SAMPLE_RATE)
                            recognizer.decode(stream)
                            recognizer.getResult(stream)
                        } finally {
                            stream.release()
                        }
                        val text = cleanTranscript(result.text) ?: continue
                        // Idioma: el que dijo el usuario, o el que Whisper detectó (por mayoría de votos)
                        val detected = fixedLanguage ?: normalizeLanguage(result.lang) ?: translators.identify(text)
                        if (detected != null && fixedLanguage == null) votes[detected] = (votes[detected] ?: 0) + 1
                        val language = fixedLanguage ?: votes.maxByOrNull { it.value }?.key ?: detected
                        val translated = if (language != null) translators.translate(text, language) else text
                        addCues(videoId, splitCue(startMs, endMs + LINGER_MS, translated, text))
                        // Con 5 votos claros se fija el idioma: Whisper se equivoca menos así
                        if (fixedLanguage == null) {
                            val total = votes.values.sum()
                            val best = votes.maxByOrNull { it.value }
                            if (total >= 5 && best != null && best.value * 10 >= total * 7) {
                                fixedLanguage = best.key
                                val old = recognizer
                                recognizer = createRecognizer(context, o.model, best.key)
                                old.release()
                            }
                        }
                    }
                }

                decoder.decode(rangeStart, rangeEnd) { chunkStartMs, samples ->
                    if (baseMs < 0) baseMs = chunkStartMs
                    var i = 0
                    while (i < samples.size) {
                        val n = minOf(VAD_WINDOW - filled, samples.size - i)
                        System.arraycopy(samples, i, window, filled, n)
                        filled += n
                        i += n
                        if (filled == VAD_WINDOW) {
                            vad.acceptWaveform(window.copyOf())
                            filled = 0
                            drain()
                        }
                    }
                    fed += samples.size
                    val duration = knownDurationMs.takeIf { it > 0 } ?: decoder.durationMs
                    if (duration > 0) {
                        val f = ((heardMs + fed * 1_000 / AudioDecoder.SAMPLE_RATE).toFloat() / duration).coerceIn(0f, 1f)
                        setStatus(videoId, AiStatus.Working(f, fixedLanguage ?: votes.maxByOrNull { it.value }?.key))
                    }
                }
                if (baseMs >= 0) {
                    vad.flush()
                    drain()
                }
                heardMs += fed * 1_000 / AudioDecoder.SAMPLE_RATE
            }
            saveCache(context, videoId, o.target)
            setStatus(videoId, AiStatus.Done)
        } finally {
            recognizer.release()
            vad.release()
            translators.close()
        }
    }

    private fun createRecognizer(context: Context, model: WhisperModel, language: String): OfflineRecognizer {
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = AudioDecoder.SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = model.file(context, model.files[0]).absolutePath,
                    decoder = model.file(context, model.files[1]).absolutePath,
                    language = language,
                    task = "transcribe",
                ),
                tokens = model.file(context, model.files[2]).absolutePath,
                modelType = "whisper",
                numThreads = threads,
            ),
        )
        return OfflineRecognizer(config = config)
    }

    private fun vadConfig() = VadModelConfig(
        sileroVadModelConfig = SileroVadModelConfig(
            model = "silero_vad.onnx",
            threshold = 0.45f,
            minSilenceDuration = 0.35f,
            minSpeechDuration = 0.25f,
            windowSize = VAD_WINDOW,
            maxSpeechDuration = 12f,
        ),
        sampleRate = AudioDecoder.SAMPLE_RATE,
        numThreads = 1,
    )

    // ---------- Estado y archivo guardado ----------

    private fun setStatus(videoId: String, status: AiStatus) =
        _state.update { if (it.videoId == videoId) it.copy(status = status) else it }

    private fun addCues(videoId: String, new: List<Cue>) = _state.update {
        if (it.videoId != videoId) it else it.copy(cues = (it.cues + new).sortedBy { c -> c.startMs })
    }

    private fun saveCache(context: Context, videoId: String, target: String) {
        val s = _state.value
        if (s.videoId != videoId || s.cues.isEmpty()) return
        runCatching {
            val f = cacheFile(context, videoId, target)
            f.parentFile?.mkdirs()
            f.writeText(Srt.write(s.cues))
        }
    }

    /** Archivo .srt de los subtítulos ya hechos para un video (para compartirlo, por ejemplo). */
    fun cacheFile(context: Context, videoId: String, target: String): File {
        val hash = MessageDigest.getInstance("SHA-1").digest(videoId.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(20)
        return File(context.filesDir, "subtitulos-ia/$hash-$target.srt")
    }

    fun deleteCache(context: Context, videoId: String, target: String) {
        cacheFile(context, videoId, target).delete()
        _state.update { if (it.videoId == videoId) it.copy(cues = emptyList(), status = AiStatus.Idle, fromCache = false) else it }
    }

    private fun friendly(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
            e is java.net.UnknownHostException || e is java.net.SocketTimeoutException ->
                "Sin conexión. La primera vez hace falta internet para bajar los modelos."
            msg.contains("no tiene audio") -> msg
            e is OutOfMemoryError -> "El teléfono se quedó sin memoria. Prueba con el modelo Rápido."
            else -> "No se pudo terminar: ${msg.ifEmpty { e.javaClass.simpleName }}"
        }
    }

    private const val VAD_WINDOW = 512
    /** Los subtítulos se quedan un poco más en pantalla después de que termina la voz. */
    private const val LINGER_MS = 400L
}

/** Whisper devuelve el idioma como "<|en|>" o "en": se deja solo el código. */
internal fun normalizeLanguage(raw: String?): String? {
    val code = raw?.lowercase()?.filter { it in 'a'..'z' }.orEmpty()
    return code.takeIf { it.length in 2..3 }
}

/** Un traductor de ML Kit por cada idioma de origen que aparezca. */
private class Translators(private val target: String) {
    private val clients = mutableMapOf<String, Translator?>()
    private val identifier = LanguageIdentification.getClient()

    suspend fun translate(text: String, source: String): String {
        if (source == target) return text
        val client = clients.getOrPut(source) {
            val src = TranslateLanguage.fromLanguageTag(source)
            val tgt = TranslateLanguage.fromLanguageTag(target)
            if (src == null || tgt == null) {
                null
            } else {
                Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(tgt).build())
                    .also { it.downloadModelIfNeeded(DownloadConditions.Builder().build()).await() }
            }
        } ?: return text
        return runCatching { client.translate(text).await() }.getOrDefault(text)
    }

    /** Respaldo por si Whisper no dice el idioma: lo adivina ML Kit por el texto. */
    suspend fun identify(text: String): String? = runCatching {
        identifier.identifyLanguage(text).await().takeIf { it != "und" }
    }.getOrNull()

    fun close() {
        clients.values.forEach { it?.close() }
        identifier.close()
    }
}

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}
