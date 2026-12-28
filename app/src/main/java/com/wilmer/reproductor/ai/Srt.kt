package com.wilmer.reproductor.ai

/** Una línea de subtítulo: de [startMs] a [endMs], con el texto ya traducido y el original. */
data class Cue(val startMs: Long, val endMs: Long, val text: String, val original: String = text)

object Srt {
    /** Convierte las líneas a formato .srt (el que entiende cualquier reproductor). */
    fun write(cues: List<Cue>): String = buildString {
        cues.sortedBy { it.startMs }.forEachIndexed { i, c ->
            append(i + 1).append('\n')
            append(time(c.startMs)).append(" --> ").append(time(c.endMs)).append('\n')
            append(c.text.trim()).append("\n\n")
        }
    }

    /** Lee un .srt. Las líneas mal formadas se saltan. */
    fun parse(text: String): List<Cue> {
        val cues = mutableListOf<Cue>()
        val blocks = text.replace("\r\n", "\n").replace('\r', '\n').split(Regex("\n\\s*\n"))
        for (block in blocks) {
            val lines = block.trim().lines()
            val timeLine = lines.indexOfFirst { it.contains("-->") }
            if (timeLine < 0) continue
            val parts = lines[timeLine].split("-->")
            if (parts.size != 2) continue
            val start = parseTime(parts[0]) ?: continue
            val end = parseTime(parts[1]) ?: continue
            val body = lines.drop(timeLine + 1).joinToString("\n").trim()
            if (body.isNotEmpty()) cues += Cue(start, end, body)
        }
        return cues.sortedBy { it.startMs }
    }

    fun time(ms: Long): String {
        val t = ms.coerceAtLeast(0)
        val h = t / 3_600_000
        val m = t / 60_000 % 60
        val s = t / 1_000 % 60
        val milli = t % 1_000
        return "%02d:%02d:%02d,%03d".format(h, m, s, milli)
    }

    private fun parseTime(raw: String): Long? {
        val m = TIME.find(raw.trim()) ?: return null
        val (h, min, s, ms) = m.destructured
        return h.toLong() * 3_600_000 + min.toLong() * 60_000 + s.toLong() * 1_000 + ms.padEnd(3, '0').take(3).toLong()
    }

    private val TIME = Regex("(\\d+):(\\d{2}):(\\d{2})[,.](\\d{1,3})")
}

/** Busca la línea que toca mostrar en [positionMs] (las líneas vienen ordenadas por inicio). */
fun List<Cue>.at(positionMs: Long): Cue? {
    var lo = 0
    var hi = size - 1
    var found = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (this[mid].startMs <= positionMs) {
            found = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    if (found < 0) return null
    val c = this[found]
    return if (positionMs < c.endMs) c else null
}

/**
 * Frases que Whisper suele "inventar" en silencios o música (aprendidas de subtítulos de internet).
 * Si una línea es solo eso, se descarta.
 */
private val HALLUCINATIONS = listOf(
    "thank you", "thanks for watching", "thank you for watching", "please subscribe",
    "subtítulos realizados por la comunidad de amara.org", "subtitulos realizados por la comunidad de amara.org",
    "subtítulos por la comunidad de amara.org", "gracias por ver", "gracias por ver el video",
    "suscríbete", "ご視聴ありがとうございました", "you",
)

/** Limpia el texto de Whisper: quita espacios, etiquetas y frases fantasma. Devuelve null si no queda nada útil. */
fun cleanTranscript(raw: String): String? {
    val text = raw.replace(Regex("\\s+"), " ").trim()
    if (text.isEmpty()) return null
    val bare = text.lowercase().trim(' ', '.', '!', '¡', '?', '¿', ',', '…', '-', '♪', '*', '(', ')', '[', ']')
    if (bare.isEmpty()) return null
    if (HALLUCINATIONS.any { bare == it }) return null
    // Una misma palabra repetida muchas veces es otro síntoma de alucinación
    val words = bare.split(' ').filter { it.isNotBlank() }
    if (words.size >= 6 && words.toSet().size == 1) return null
    return text
}

/** Parte un texto largo en dos líneas cerca de la mitad, para que se lea mejor. */
fun wrapSubtitle(text: String, maxLine: Int = 42): String {
    if (text.length <= maxLine || text.contains('\n')) return text
    val mid = text.length / 2
    val left = text.lastIndexOf(' ', mid)
    val right = text.indexOf(' ', mid)
    val cut = listOf(left, right).filter { it > 0 }.minByOrNull { kotlin.math.abs(it - mid) } ?: return text
    return text.substring(0, cut).trim() + "\n" + text.substring(cut + 1).trim()
}

/**
 * Whisper devuelve trozos de hasta ~15 s. Si el texto es largo, se parte en frases y el tiempo se
 * reparte según el largo de cada una, para no tener un bloque enorme en pantalla.
 */
fun splitCue(startMs: Long, endMs: Long, text: String, original: String, maxChars: Int = 84): List<Cue> {
    if (text.length <= maxChars) return listOf(Cue(startMs, endMs, wrapSubtitle(text), original))
    val pieces = mutableListOf<String>()
    val sentences = Regex("[^.!?。！？…]+[.!?。！？…]*").findAll(text).map { it.value.trim() }.filter { it.isNotEmpty() }
    var current = StringBuilder()
    fun flush() {
        if (current.isNotBlank()) pieces += current.toString().trim()
        current = StringBuilder()
    }
    for (sentence in sentences) {
        val words = if (sentence.length > maxChars) sentence.split(' ') else listOf(sentence)
        for (w in words) {
            if (current.isNotEmpty() && current.length + 1 + w.length > maxChars) flush()
            if (current.isNotEmpty()) current.append(' ')
            current.append(w)
        }
        if (words.size == 1 && current.length > maxChars / 2) flush()
    }
    flush()
    if (pieces.size <= 1) return listOf(Cue(startMs, endMs, wrapSubtitle(text), original))
    val totalChars = pieces.sumOf { it.length }.coerceAtLeast(1)
    val span = (endMs - startMs).coerceAtLeast(1)
    var t = startMs
    return pieces.mapIndexed { i, p ->
        val end = if (i == pieces.lastIndex) endMs else t + span * p.length / totalChars
        Cue(t, end, wrapSubtitle(p), original).also { t = end }
    }
}
