package com.noslop.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_RUBBISH_DUMP_NOT_AT_START_V1: when the presence loop purges content from non-contacts. */
class RubbishDumpScheduleTest {

    private val halfHour = MeshSocialRepository.RUBBISH_DUMP_PERIOD_MS
    private val base = 1_765_000_000_000L - (1_765_000_000_000L % (30 * 60 * 1000L)) // a half-hour boundary

    @Test
    fun window_isTheFirst65SecondsOfEachHalfHour() {
        assertEquals(30 * 60 * 1000L, halfHour)
        assertTrue(MeshSocialRepository.rubbishDumpDue(base, firstPass = false))
        assertTrue(MeshSocialRepository.rubbishDumpDue(base + 64_999, firstPass = false))
        assertFalse(MeshSocialRepository.rubbishDumpDue(base + 65_000, firstPass = false))
        assertFalse(MeshSocialRepository.rubbishDumpDue(base + halfHour - 1, firstPass = false))
        assertTrue(MeshSocialRepository.rubbishDumpDue(base + halfHour, firstPass = false))
    }

    @Test
    fun theLoopsFirstPass_neverPurges_evenInsideTheWindow() {
        for (offset in longArrayOf(0, 1_000, 30_000, 64_999)) {
            assertFalse(MeshSocialRepository.rubbishDumpDue(base + offset, firstPass = true))
        }
    }

    @Test
    fun aStartInTheFirstFiveSeconds_stillPurgesOnTheNextPass() {
        // The loop runs every 60 s, so a start at window second 0-4 reaches its second pass inside the window.
        assertTrue(MeshSocialRepository.rubbishDumpDue(base + 4_000 + 60_000, firstPass = false))
    }

    @Test
    fun thePresenceLoop_usesTheRule() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/noslop/app/data/MeshSocialRepository.kt").readText()
        assertTrue(src.contains("if (rubbishDumpDue(System.currentTimeMillis(), firstPass))"))
        assertTrue(src.contains("firstPass = false\n                kotlinx.coroutines.delay(60_000)"))
        assertFalse("no other wall-clock purge check", src.contains("% (30 * 60 * 1000L) < 65_000L"))
    }
}
