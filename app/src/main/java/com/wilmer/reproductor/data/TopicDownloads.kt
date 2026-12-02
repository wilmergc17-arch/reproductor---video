package com.wilmer.reproductor.data

import android.app.DownloadManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Descarga de videos cortos por tema desde Pexels y Pixabay, dos bancos de videos gratis
 * cuyas licencias permiten bajarlos y usarlos. Cada uno pide una llave (API key) gratuita.
 * Lo descargado va a Movies/Repropower/<Tema>/, carpeta que queda conectada a Reels.
 */
data class DownloadSettings(
    val pexelsKey: String = "",
    val pixabayKey: String = "",
    val topics: List<String> = DEFAULT_TOPICS,
    /** "Pexels:123", "Pixabay:456"… ya descargados. */
    val downloaded: Set<String> = emptySet(),
) {
    val hasAnyKey: Boolean get() = pexelsKey.isNotBlank() || pixabayKey.isNotBlank()
}

val DEFAULT_TOPICS = listOf("Naturaleza", "Gym", "Cocina", "Autos", "Ciudad", "Animales")

/** Carpeta (relativa al almacenamiento) donde quedan las descargas, conectada a Reels. */
const val DOWNLOADS_RELATIVE = "Movies/Repropower/"

class DownloadPrefs private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("descargas", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<DownloadSettings> = _state.asStateFlow()

    fun update(f: (DownloadSettings) -> DownloadSettings) {
        val next = f(_state.value)
        _state.value = next
        prefs.edit()
            .putString("pexels", next.pexelsKey.trim())
            .putString("pixabay", next.pixabayKey.trim())
            .putString("temas", next.topics.joinToString("\n"))
            .putStringSet("bajados", next.downloaded)
            .apply()
    }

    private fun read() = DownloadSettings(
        pexelsKey = prefs.getString("pexels", "").orEmpty(),
        pixabayKey = prefs.getString("pixabay", "").orEmpty(),
        topics = prefs.getString("temas", null)?.split('\n')?.filter { it.isNotBlank() } ?: DEFAULT_TOPICS,
        downloaded = prefs.getStringSet("bajados", null)?.toSet().orEmpty(),
    )

    companion object {
        @Volatile private var instance: DownloadPrefs? = null

        fun get(context: Context): DownloadPrefs =
            instance ?: synchronized(this) {
                instance ?: DownloadPrefs(context.applicationContext).also { instance = it }
            }
    }
}

/** Un video corto encontrado en Pexels o Pixabay. */
data class StockClip(
    val source: String,
    val id: String,
    val author: String,
    val pageUrl: String,
    val thumbUrl: String,
    val videoUrl: String,
    val durationSec: Int,
) {
    val key: String get() = "$source:$id"
}

class SearchResult(val clips: List<StockClip>, val errors: List<String>)

object StockVideos {

    /** Solo videos cortos, como reels. */
    private const val MAX_DURATION_SEC = 90
    private const val PER_PAGE = 20

    /** Busca en las fuentes que tengan llave y mezcla los resultados. */
    suspend fun search(settings: DownloadSettings, topic: String, page: Int): SearchResult = coroutineScope {
        val pexels = if (settings.pexelsKey.isNotBlank()) {
            async { runCatching { pexels(settings.pexelsKey.trim(), topic, page) } }
        } else null
        val pixabay = if (settings.pixabayKey.isNotBlank()) {
            async { runCatching { pixabay(settings.pixabayKey.trim(), topic, page) } }
        } else null
        val results = listOfNotNull(pexels?.await()?.let { "Pexels" to it }, pixabay?.await()?.let { "Pixabay" to it })
        val lists = results.mapNotNull { it.second.getOrNull() }
        val errors = results.mapNotNull { (name, r) -> r.exceptionOrNull()?.let { "$name: ${describe(it)}" } }
        SearchResult(interleave(lists), errors)
    }

    private suspend fun pexels(key: String, topic: String, page: Int): List<StockClip> {
        val url = "https://api.pexels.com/videos/search?query=${enc(topic)}&orientation=portrait" +
            "&size=medium&locale=es-ES&per_page=$PER_PAGE&page=$page"
        val json = JSONObject(get(url, mapOf("Authorization" to key)))
        val videos = json.optJSONArray("videos") ?: return emptyList()
        return (0 until videos.length()).mapNotNull { i ->
            val v = videos.getJSONObject(i)
            val duration = v.optInt("duration")
            if (duration <= 0 || duration > MAX_DURATION_SEC) return@mapNotNull null
            val files = v.optJSONArray("video_files") ?: return@mapNotNull null
            val candidates = (0 until files.length()).map { files.getJSONObject(it) }
                .filter { it.optString("file_type") == "video/mp4" && it.optString("link").isNotEmpty() }
            val file = pickPexelsFile(candidates.map { it.optInt("width") to it.optInt("height") })
                ?.let { candidates[it] } ?: return@mapNotNull null
            StockClip(
                source = "Pexels",
                id = v.optLong("id").toString(),
                author = v.optJSONObject("user")?.optString("name").orEmpty(),
                pageUrl = v.optString("url"),
                thumbUrl = v.optString("image"),
                videoUrl = file.optString("link"),
                durationSec = duration,
            )
        }
    }

    private suspend fun pixabay(key: String, topic: String, page: Int): List<StockClip> {
        val url = "https://pixabay.com/api/videos/?key=${enc(key)}&q=${enc(topic)}&lang=es" +
            "&safesearch=true&per_page=$PER_PAGE&page=$page"
        val json = JSONObject(get(url, emptyMap()))
        val hits = json.optJSONArray("hits") ?: return emptyList()
        return (0 until hits.length()).mapNotNull { i ->
            val h = hits.getJSONObject(i)
            val duration = h.optInt("duration")
            if (duration <= 0 || duration > MAX_DURATION_SEC) return@mapNotNull null
            val videos = h.optJSONObject("videos") ?: return@mapNotNull null
            val file = listOf("medium", "small", "large", "tiny")
                .mapNotNull { videos.optJSONObject(it) }
                .firstOrNull { it.optString("url").isNotEmpty() } ?: return@mapNotNull null
            val thumb = listOf("medium", "small", "tiny")
                .mapNotNull { videos.optJSONObject(it)?.optString("thumbnail") }
                .firstOrNull { it.isNotEmpty() }.orEmpty()
            StockClip(
                source = "Pixabay",
                id = h.optLong("id").toString(),
                author = h.optString("user"),
                pageUrl = h.optString("pageURL"),
                thumbUrl = thumb,
                videoUrl = file.optString("url"),
                durationSec = duration,
            )
        }
    }

    /** Baja el video con el gestor de descargas de Android (sigue aunque cierres la app). */
    fun download(context: Context, clip: StockClip, topic: String) {
        val name = "${clip.source}_${clip.id}.mp4"
        val request = DownloadManager.Request(Uri.parse(clip.videoUrl))
            .setTitle("$topic · ${clip.source}")
            .setDescription("Repropower: video de ${clip.author} en ${clip.source}")
            .setMimeType("video/mp4")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(
                Environment.DIRECTORY_MOVIES,
                "Repropower/${topicFolder(topic)}/$name",
            )
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        manager.enqueue(request)
    }

    private suspend fun get(url: String, headers: Map<String, String>): String = withContext(Dispatchers.IO) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            val code = conn.responseCode
            if (code !in 200..299) throw HttpError(code)
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private class HttpError(val code: Int) : Exception("HTTP $code")

    private fun describe(e: Throwable): String = when {
        e is HttpError && (e.code == 401 || e.code == 403 || e.code == 400) -> "la llave no es válida"
        e is HttpError && e.code == 429 -> "demasiadas búsquedas, espera un rato"
        e is java.io.IOException -> "sin conexión"
        else -> e.message ?: "error"
    }

    private fun enc(s: String) = URLEncoder.encode(s.trim(), "UTF-8")
}

/**
 * Elige el archivo de Pexels más liviano que se vea bien en el teléfono: el de menor
 * ancho que tenga al menos 540 px; si ninguno llega, el más grande. Devuelve su posición.
 */
fun pickPexelsFile(sizes: List<Pair<Int, Int>>): Int? {
    if (sizes.isEmpty()) return null
    val good = sizes.withIndex().filter { minOf(it.value.first, it.value.second) >= 540 }
    return (good.minByOrNull { it.value.first * it.value.second }
        ?: sizes.withIndex().maxBy { it.value.first * it.value.second }).index
}

/** Nombre de carpeta seguro para un tema ("Gym / Pesas" → "Gym - Pesas"). */
fun topicFolder(topic: String): String =
    topic.trim().replace(Regex("[\\\\/:*?\"<>|]+"), " - ").replace(Regex("\\s+"), " ")
        .trim(' ', '-', '.').ifEmpty { "Varios" }.take(60)

/** Alterna elementos de varias listas: a1, b1, a2, b2… */
fun <T> interleave(lists: List<List<T>>): List<T> {
    val out = ArrayList<T>(lists.sumOf { it.size })
    val max = lists.maxOfOrNull { it.size } ?: 0
    for (i in 0 until max) lists.forEach { l -> if (i < l.size) out += l[i] }
    return out
}

/** Miniaturas de internet, guardadas en memoria mientras la app está abierta. */
object RemoteImages {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    fun cached(url: String): Bitmap? = cache.get(url)

    suspend fun load(url: String): Bitmap? {
        if (url.isEmpty()) return null
        cache.get(url)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val conn = URL(url).openConnection() as HttpURLConnection
                val bytes = try {
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 20_000
                    conn.inputStream.use { it.readBytes() }
                } finally {
                    conn.disconnect()
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 360) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()?.also { cache.put(url, it) }
        }
    }
}
