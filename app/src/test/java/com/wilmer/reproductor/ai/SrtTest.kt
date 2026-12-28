package com.wilmer.reproductor.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SrtTest {
    @Test
    fun writeAndParseRoundTrip() {
        val cues = listOf(Cue(61_234, 63_000, "Hola mundo"), Cue(1_000, 2_500, "Primera\nlínea"))
        val text = Srt.write(cues)
        assertTrue(text.startsWith("1\n00:00:01,000 --> 00:00:02,500\nPrimera\nlínea\n\n2\n00:01:01,234"))
        val back = Srt.parse(text)
        assertEquals(listOf(Cue(1_000, 2_500, "Primera\nlínea"), Cue(61_234, 63_000, "Hola mundo")), back)
    }

    @Test
    fun parseToleratesWindowsLineEndsAndDots() {
        val cues = Srt.parse("1\r\n01:00:00.5 --> 01:00:01.25\r\nHi\r\n\r\nbasura\r\n")
        assertEquals(listOf(Cue(3_600_500, 3_601_250, "Hi")), cues)
    }

    @Test
    fun findsCueAtPosition() {
        val cues = listOf(Cue(0, 1_000, "a"), Cue(2_000, 3_000, "b"), Cue(5_000, 9_000, "c"))
        assertEquals("a", cues.at(500)?.text)
        assertNull(cues.at(1_500))
        assertEquals("b", cues.at(2_000)?.text)
        assertEquals("c", cues.at(8_999)?.text)
        assertNull(cues.at(9_000))
        assertNull(emptyList<Cue>().at(10))
    }

    @Test
    fun dropsWhisperHallucinations() {
        assertNull(cleanTranscript("  Thank you. "))
        assertNull(cleanTranscript("Subtítulos realizados por la comunidad de Amara.org"))
        assertNull(cleanTranscript("♪ ♪"))
        assertNull(cleanTranscript("la la la la la la la"))
        assertEquals("Where are you going?", cleanTranscript(" Where  are you\ngoing? "))
    }

    @Test
    fun wrapsLongLines() {
        assertEquals("corto", wrapSubtitle("corto"))
        val wrapped = wrapSubtitle("Esta es una frase bastante larga que no cabe en una sola línea")
        assertEquals(2, wrapped.lines().size)
    }

    @Test
    fun resamplesStereo48kToMono16k() {
        val r = Resampler()
        val stereo = FloatArray(48_000 * 2) { if (it % 2 == 0) 0.5f else -0.5f + 1f } // L=0.5, R=0.5
        val out = r.process(stereo, stereo.size, 48_000, 2)
        assertEquals(16_000, out.size)
        assertEquals(0.5f, out[100], 1e-4f)
        val up = Resampler().process(FloatArray(8_000) { 0.25f }, 8_000, 8_000, 1)
        assertEquals(16_000, up.size)
    }

    @Test
    fun splitsLongCuesByTime() {
        val text = "Esta es la primera frase del diálogo. Y esta es la segunda, que también es algo larga. ¿Y la tercera?"
        val cues = splitCue(10_000, 20_000, text, "orig")
        assertTrue(cues.size >= 2)
        assertEquals(10_000L, cues.first().startMs)
        assertEquals(20_000L, cues.last().endMs)
        cues.zipWithNext().forEach { (a, b) -> assertEquals(a.endMs, b.startMs) }
        assertEquals(text.replace(" ", ""), cues.joinToString("") { it.text.replace("\n", "").replace(" ", "") })
        assertEquals(1, splitCue(0, 1_000, "corto", "short").size)
    }
}
