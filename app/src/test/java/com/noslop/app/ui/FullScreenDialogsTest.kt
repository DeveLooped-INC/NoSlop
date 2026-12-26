package com.noslop.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_FULL_SCREEN_DIALOGS_V1: a Compose Dialog as wide as the screen is also measured as tall as the display, while
 * Android puts its window between the system bars, so it loses its bottom unless decorFitsSystemWindows is off (then
 * safeDrawingPadding keeps it clear of the bars). A new full-screen dialog has to do both, or be added here with why not.
 */
class FullScreenDialogsTest {
    private val src: File = listOf(File("src/main/java/com/noslop/app"), File("app/src/main/java/com/noslop/app")).first { it.isDirectory }

    /** Nothing is at their bottom edge: the scanner's buttons are under its frame, a picture is centred. */
    private val withoutABottom = mapOf("QRScanScreen.kt" to 1, "MediaComponents.kt" to 1)

    @Test
    fun everyFullScreenDialogShowsItsBottomEdge() {
        val cut = mutableMapOf<String, Int>()
        var fitting = 0
        for (file in src.walkTopDown().filter { it.isFile && it.extension == "kt" }) {
            val text = file.readText()
            for (m in Regex("""usePlatformDefaultWidth = false""").findAll(text)) {
                val properties = text.substring(text.lastIndexOf("DialogProperties(", m.range.first), text.indexOf(')', m.range.last) + 1)
                if (properties.contains("decorFitsSystemWindows = false")) {
                    fitting++
                    val opening = text.substring(m.range.last, minOf(text.length, m.range.last + 1500))
                    assertTrue("${file.name}: safeDrawingPadding() keeps it clear of the bars", opening.contains(".safeDrawingPadding()"))
                } else cut.merge(file.name, 1, Int::plus)
            }
        }
        assertEquals(withoutABottom, cut)
        assertEquals("video react, creator profile, article, and the videos of both kinds of chat", 5, fitting)
    }
}
