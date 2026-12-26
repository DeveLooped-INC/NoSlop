package com.noslop.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_VIDEO_POPOUT_V1 */
class VideoPopoutTest {
    private val app: File = listOf(File("src/main"), File("app/src/main")).first { File(it, "java").isDirectory }
    private fun read(p: String) = File(app, "java/com/noslop/app/$p").readText()

    @Test
    fun onlyAVideoPlayingInTheFeedPopsOut() {
        assertTrue(VideoPopout.wanted(enabled = true, feedOnScreen = true, hasVideo = true, paused = false))
        assertFalse("switched off", VideoPopout.wanted(enabled = false, feedOnScreen = true, hasVideo = true, paused = false))
        assertFalse("another tab", VideoPopout.wanted(enabled = true, feedOnScreen = false, hasVideo = true, paused = false))
        assertFalse("no video", VideoPopout.wanted(enabled = true, feedOnScreen = true, hasVideo = false, paused = false))
        assertFalse("paused by the user", VideoPopout.wanted(enabled = true, feedOnScreen = true, hasVideo = true, paused = true))
    }

    @Test
    fun theWindowHasTheVideosShape_withinWhatAndroidAccepts() {
        assertEquals(1920 to 1080, VideoPopout.shape(1920, 1080))
        assertEquals(1080 to 1920, VideoPopout.shape(1080, 1920))
        assertEquals("not known yet", 16 to 9, VideoPopout.shape(0, 0))
        for ((w, h) in listOf(3000 to 1000, 1000 to 3000, 239 to 100, 2391 to 1000)) {
            val (a, b) = VideoPopout.shape(w, h)
            assertTrue("$w x $h", a * 100L <= b * 239L && b * 100L <= a * 239L)
        }
    }

    @Test
    fun underTheSmallWindowTheAppKeepsItsSize() {
        val size = VideoPopout.KeptSize()
        assertEquals(1080 to 2340, size.of(1080, 2340, inWindow = false))
        assertEquals("turned", 2340 to 1080, size.of(2340, 1080, inWindow = false))
        assertEquals("split screen", 1080 to 1170, size.of(1080, 1170, inWindow = false))
        assertEquals(1080 to 2340, size.of(1080, 2340, inWindow = false))
        assertEquals(1080 to 2340, size.of(560, 315, inWindow = true))
        assertEquals("made larger by the user", 1080 to 2340, size.of(900, 506, inWindow = true))
        assertEquals("leaving it, not grown yet", 1080 to 2340, size.of(900, 506, inWindow = false))
        assertEquals("back, held sideways", 2340 to 1080, size.of(2340, 1080, inWindow = false))
        assertEquals("a small split screen later is real", 540 to 500, size.of(540, 500, inWindow = false))
    }

    @Test
    fun aFirstLayoutInTheSmallWindowIsNotTakenForTheFullSize() {
        val size = VideoPopout.KeptSize()
        assertEquals(560 to 315, size.of(560, 315, inWindow = true))
        assertEquals(1080 to 2340, size.of(1080, 2340, inWindow = false))
        assertEquals(1080 to 2340, size.of(560, 315, inWindow = true))
    }

    @Test
    fun theWholeAppIsInsideIt() {
        assertTrue(
            Regex("""VideoPopout\.KeepsItsSize\(this@MainActivity\) \{\s+MainScreen\(""").containsMatchIn(read("MainActivity.kt"))
        )
    }

    @Test
    fun theAppIsReadyForIt() {
        val manifest = File(app, "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:supportsPictureInPicture=\"true\""))
        for (c in listOf("screenSize", "smallestScreenSize", "screenLayout", "orientation")) {
            assertTrue("the resize must not restart the activity: $c", manifest.substringAfter("android:configChanges=").substringBefore("\n").contains(c))
        }
        assertTrue(read("data/MediaSettings.kt").contains("val popoutVideo: Boolean = true"))
        assertTrue("closing the window stops the video", read("ui/VideoPopout.kt").contains("if (!inWindow && !appVisible) playing?.setPaused?.invoke(true)"))
        assertTrue(read("ui/components/VideoPlayer.kt").contains("VideoPopout.holds(exoPlayer)) null else exoPlayer"))
        assertTrue("it covers the app, so it comes last", read("MainActivity.kt").substringAfter("MainScreen(viewModel").contains("VideoPopout.Host(this@MainActivity)"))
    }
}
