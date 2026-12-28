package com.wilmer.reproductor.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Modelos de Whisper (OpenAI, licencia MIT) convertidos para sherpa-onnx y comprimidos (int8).
 * Todos entienden unos 99 idiomas. Más grande = entiende mejor, pero tarda más y pesa más.
 */
enum class WhisperModel(val id: String, val label: String, val detail: String, val approxMb: Int) {
    TINY("tiny", "Rápido", "El más liviano. Bien para voces claras.", 105),
    BASE("base", "Equilibrado", "Entiende mejor; recomendado para la mayoría de teléfonos.", 160),
    SMALL("small", "Preciso", "El que mejor entiende, pero es lento en teléfonos sencillos.", 375);

    val files: List<String> get() = listOf("$id-encoder.int8.onnx", "$id-decoder.int8.onnx", "$id-tokens.txt")

    fun url(file: String) = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-$id/resolve/main/$file"

    fun dir(context: Context) = File(context.filesDir, "ia/whisper-$id")

    fun file(context: Context, name: String) = File(dir(context), name)

    fun isDownloaded(context: Context) = files.all { file(context, it).let { f -> f.exists() && f.length() > 0 } }

    companion object {
        fun byId(id: String?) = entries.firstOrNull { it.id == id } ?: BASE

        /** Espacio que ocupan todos los modelos descargados, en bytes. */
        fun usedBytes(context: Context): Long =
            File(context.filesDir, "ia").walkBottomUp().filter { it.isFile }.sumOf { it.length() }

        fun deleteAll(context: Context) {
            File(context.filesDir, "ia").deleteRecursively()
        }
    }
}

/** Baja los archivos que falten de [model]. [onProgress] recibe bytes bajados y el total estimado. */
suspend fun downloadModel(context: Context, model: WhisperModel, onProgress: (done: Long, total: Long) -> Unit) =
    withContext(Dispatchers.IO) {
        val dir = model.dir(context).apply { mkdirs() }
        val pending = model.files.filterNot { model.file(context, it).let { f -> f.exists() && f.length() > 0 } }
        // Tamaños reales (si el servidor los dice) para que la barra sea exacta
        val sizes = pending.associateWith { name ->
            runCatching {
                val c = open(model.url(name), method = "HEAD")
                try { c.contentLengthLong } finally { c.disconnect() }
            }.getOrDefault(-1L)
        }
        val known = sizes.values.filter { it > 0 }.sum()
        val total = if (sizes.values.all { it > 0 }) known else model.approxMb * 1_000_000L
        var done = 0L
        for (name in pending) {
            val target = File(dir, name)
            val part = File(dir, "$name.part")
            val conn = open(model.url(name))
            try {
                if (conn.responseCode !in 200..299) error("El servidor de modelos respondió ${conn.responseCode}")
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var lastReport = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (done - lastReport > 512 * 1024) {
                                lastReport = done
                                onProgress(done, maxOf(total, done))
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            if (!part.renameTo(target)) error("No se pudo guardar $name")
        }
        onProgress(total, total)
    }

private fun open(url: String, method: String = "GET"): HttpURLConnection {
    var current = url
    // Hugging Face redirige a su red de descargas: se siguen las redirecciones a mano
    repeat(6) {
        val c = URL(current).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.instanceFollowRedirects = false
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "Repropower")
        val code = c.responseCode
        if (code in 300..399) {
            val next = c.getHeaderField("Location") ?: error("Redirección sin destino")
            c.disconnect()
            current = URL(URL(current), next).toString()
        } else {
            return c
        }
    }
    error("Demasiadas redirecciones al bajar el modelo")
}
