package com.wilmer.reproductor.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReelMarksTest {
    private val marks = ReelMarks(folders = setOf("Download/RDownload/"), removed = setOf("quitado"))

    @Test
    fun carpetaConectadaYSusSubcarpetasVanAReels() {
        assertTrue(marks.inReels("a", autoReel = false, folderPath = "Download/RDownload/"))
        assertTrue(marks.inReels("b", autoReel = false, folderPath = "Download/RDownload/Gym/"))
        assertTrue(marks.inReelFolder("download/rdownload/Cocina/"))
    }

    @Test
    fun otrasCarpetasYQuitadosNo() {
        assertFalse(marks.inReels("c", autoReel = false, folderPath = "Movies/"))
        assertFalse(marks.inReels("quitado", autoReel = false, folderPath = "Download/RDownload/"))
        assertFalse(marks.inReelFolder(""))
    }
}
