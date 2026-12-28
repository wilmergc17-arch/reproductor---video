package com.wilmer.reproductor.ai

/**
 * Pasa audio de cualquier frecuencia y número de canales a mono 16 kHz (lo que pide Whisper).
 * Promedia los canales y luego las muestras que caen en cada intervalo de salida, lo que además
 * filtra los agudos que causarían distorsión al bajar la frecuencia.
 */
class Resampler(private val outRate: Int = 16_000) {
    private var inRate = 0
    private var ratio = 1.0
    private var phase = 0.0
    private var sum = 0.0
    private var count = 0

    /** [interleaved]: muestras en -1..1, canales intercalados. Devuelve las nuevas muestras de salida. */
    fun process(interleaved: FloatArray, length: Int, sampleRate: Int, channels: Int): FloatArray {
        if (sampleRate != inRate) {
            inRate = sampleRate
            ratio = sampleRate.toDouble() / outRate
            phase = 0.0
            sum = 0.0
            count = 0
        }
        val ch = channels.coerceAtLeast(1)
        val frames = length / ch
        val out = FloatArray((frames / ratio).toInt() + 2)
        var n = 0
        var i = 0
        for (f in 0 until frames) {
            var mono = 0f
            for (c in 0 until ch) mono += interleaved[i++]
            mono /= ch
            if (ratio <= 1.0) {
                // Frecuencia igual o menor que 16 kHz: se repite la muestra las veces necesarias
                phase += 1.0 / ratio
                while (phase >= 1.0) {
                    if (n == out.size) break
                    out[n++] = mono
                    phase -= 1.0
                }
            } else {
                sum += mono
                count++
                phase += 1.0
                if (phase >= ratio) {
                    if (n < out.size) out[n++] = (sum / count).toFloat()
                    sum = 0.0
                    count = 0
                    phase -= ratio
                }
            }
        }
        return if (n == out.size) out else out.copyOf(n)
    }
}
