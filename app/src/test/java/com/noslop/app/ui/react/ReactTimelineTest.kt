package com.noslop.app.ui.react

import com.noslop.app.ui.react.ReactTimeline.Change
import com.noslop.app.ui.react.ReactTimeline.Part
import com.noslop.app.ui.react.ReactTimeline.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** NOSLOP_REACT_VIDEO_V1 */
class ReactTimelineTest {

    @Test
    fun aPauseBecomesAStillPicture() {
        val parts = ReactTimeline.parts(
            listOf(Change(0, false, 0, 0), Change(1000, true, 0, 0), Change(5000, false, 4000, 1), Change(9000, true, 4000, 1)),
            totalMs = 12_000, originalMs = 60_000
        )
        assertEquals(listOf(Part(1000, null, 0), Part(4000, 0, 0), Part(4000, null, 1), Part(3000, 4000, 1)), parts)
    }

    @Test
    fun theOriginalCanStartInTheMiddle_andEndBeforeTheRecording() {
        val parts = ReactTimeline.parts(listOf(Change(0, true, 50_000, 0)), totalMs = 15_000, originalMs = 60_000)
        assertEquals(listOf(Part(10_000, 50_000, 0), Part(5000, null, 0)), parts)
    }

    @Test
    fun theFewFramesBeforeItStartsAreNotAPartOfTheirOwn() {
        assertEquals(listOf(Part(10_000, 0, 0)), ReactTimeline.parts(listOf(Change(0, false, 0, 0), Change(80, true, 0, 0)), 10_000, 60_000))
        assertEquals(
            "it starts that much earlier, so it stays in step",
            listOf(Part(10_000, 19_920, 0)), ReactTimeline.parts(listOf(Change(0, false, 20_000, 0), Change(80, true, 20_000, 0)), 10_000, 60_000)
        )
    }

    @Test
    fun aRecordingWithoutTheOriginalPlaying_isOneStillPicture() {
        assertEquals(listOf(Part(4000, null, 0)), ReactTimeline.parts(listOf(Change(0, false, 0, 0)), 4000, 60_000))
        assertEquals(listOf(Part(4000, null, 0)), ReactTimeline.parts(emptyList(), 4000, 0))
        assertEquals(emptyList<Part>(), ReactTimeline.parts(emptyList(), 0, 0))
    }

    /** Whatever is tapped, and however the stream stutters: as long as the recording, and nothing beyond the original. */
    @Test
    fun thePartsAreAlwaysExactlyAsLongAsTheRecording() {
        val random = Random(42)
        repeat(20_000) { round ->
            val total = random.nextLong(1, 60_000)
            val original = if (random.nextInt(4) == 0) 0L else random.nextLong(1, 40_000)
            var position = if (original > 0) random.nextLong(0, original) else 0L
            var at = random.nextLong(-300, 300)
            var playing = random.nextBoolean()
            val changes = mutableListOf<Change>()
            repeat(random.nextInt(0, 12)) { i ->
                changes += Change(at, playing, position, i)
                val step = if (random.nextBoolean()) random.nextLong(0, 300) else random.nextLong(0, 9000)
                if (playing) position = if (original > 0) minOf(original, position + step) else position + step
                at += step
                playing = !playing
            }
            val parts = ReactTimeline.parts(changes, total, original)
            assertEquals("round $round: $changes", total, parts.sumOf { it.durationMs })
            for (part in parts) {
                assertTrue("round $round: $part", part.durationMs > 0 && (part.fromMs ?: 0) >= 0)
                if (part.fromMs != null && original > 0) assertTrue("round $round: $part of $original", part.fromMs!! + part.durationMs <= original)
            }
        }
    }

    @Test
    fun theCameraIsWhereItWasLastPut() {
        val places = listOf(Place(-200, 1f, 1f), Place(3000, 0f, 1f), Place(8000, 0f, 0f))
        assertEquals(1f, ReactTimeline.placeAt(places, 0).x, 0f)
        assertEquals(0f, ReactTimeline.placeAt(places, 3000).x, 0f)
        assertEquals(0f, ReactTimeline.placeAt(places, 60_000).y, 0f)
        assertEquals("before the first note", 1f, ReactTimeline.placeAt(listOf(Place(500, 1f, 0f)), 0).x, 0f)
    }

    @Test
    fun theCanvasFitsTheOriginal_andTheCameraStaysOnIt() {
        assertEquals(1280 to 720, ReactCanvas.forOriginal(1920, 1080).let { it.width to it.height })
        assertEquals(720 to 1280, ReactCanvas.forOriginal(1080, 1920).let { it.width to it.height })
        assertEquals("sound alone", 1280 to 720, ReactCanvas.forOriginal(0, 0).let { it.width to it.height })
        for ((w, h) in listOf(1920 to 1080, 1080 to 1920, 1000 to 1000, 640 to 480, 5000 to 100, 100 to 5000, 0 to 0)) {
            val canvas = ReactCanvas.forOriginal(w, h)
            for (n in listOf(canvas.width, canvas.height, canvas.cameraWidth, canvas.cameraHeight)) assertTrue("$w x $h: video sizes are even", n > 0 && n % 2 == 0)
            for (x in listOf(0f, 0.5f, 1f)) for (y in listOf(0f, 1f)) {
                assertTrue(canvas.leftOf(x) >= 0 && canvas.leftOf(x) + canvas.cameraWidth <= canvas.width)
                assertTrue(canvas.topOf(y) >= 0 && canvas.topOf(y) + canvas.cameraHeight <= canvas.height)
                val (mx, my) = canvas.middleOf(Place(0, x, y))
                assertTrue(mx > -1 && mx < 1 && my > -1 && my < 1)
            }
            assertTrue("0 is left", canvas.middleOf(Place(0, 0f, 0f)).first < 0)
            assertTrue("0 is the top, which Media3 counts upwards", canvas.middleOf(Place(0, 0f, 0f)).second > 0)
        }
    }
}
