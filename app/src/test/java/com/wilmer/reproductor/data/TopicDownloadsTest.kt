package com.wilmer.reproductor.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TopicDownloadsTest {
    @Test
    fun eligeElArchivoMasLivianoQueSeVeBien() {
        val sizes = listOf(360 to 640, 1080 to 1920, 540 to 960, 2160 to 3840)
        assertEquals(2, pickPexelsFile(sizes))
        assertEquals(1, pickPexelsFile(listOf(240 to 426, 360 to 640)))
        assertEquals(null, pickPexelsFile(emptyList()))
    }

    @Test
    fun carpetaDeTemaSegura() {
        assertEquals("Gym - Pesas", topicFolder("Gym / Pesas"))
        assertEquals("Varios", topicFolder("  ///  "))
        assertEquals("Cocina fácil", topicFolder("Cocina   fácil"))
    }

    @Test
    fun mezclaFuentes() {
        assertEquals(listOf(1, 10, 2, 20, 3), interleave(listOf(listOf(1, 2, 3), listOf(10, 20))))
    }
}
