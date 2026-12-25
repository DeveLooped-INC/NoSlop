package com.noslop.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What the check scripts must do when an emulator is slow (sixth run, 2026-12-24). */
class TestScriptsOnSlowEmulatorTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }

    /** NOSLOP_UI_LONG_WAITS_V1 */
    @Test
    fun theOneDeviceFlowsWaitTwoMinutes() {
        val short = mutableListOf<String>()
        for (f in File(root, "scripts/maestro/single").listFiles { f -> f.extension == "yaml" }!!) {
            val lines = f.readLines()
            lines.forEachIndexed { i, line ->
                val ms = Regex("""^\s+timeout: (\d+)$""").find(line)?.groupValues?.get(1)?.toInt() ?: return@forEachIndexed
                val optional = lines.getOrNull(i + 1)?.trim() == "optional: true"
                if (!optional && ms < 120000 && !lines[i - 1].contains("waitForAnimationToEnd")) short += "${f.name}:${i + 1}"
            }
        }
        assertEquals("waits too short for a slow emulator", emptyList<String>(), short)
    }

    /** NOSLOP_CHECKLIST_STALE_FAIL_V1: 65 and 113 have no pass in the UI checks, so a good run says so. */
    @Test
    fun aGoodRunReplacesAnOldFailureOf65And113() {
        val ui = File(root, "scripts/ui_checks.sh").readText()
        for (n in listOf("65", "113")) {
            assertEquals(n, Regex("record \"$n\" FAIL").findAll(ui).count(), Regex("record \"$n\" INFO").findAll(ui).count())
        }
    }

    /** NOSLOP_START_STALLS_V1 */
    @Test
    fun onlyShortStallsAtTheStart_onAnEmulator_areExcused() {
        val script = File(root, "scripts/device_checks.sh").readText()
        assertTrue(script.contains("IS_EMULATOR && DRAW_STALLS + START_STALLS == STALLS"))
        assertTrue(script.contains("start[$3] < 10000"))
        assertTrue(script.contains("\$NF + 0 < 2000"))
        val main = File(root, "app/src/main/java")
        for (line in listOf("Logging initialised", "Main thread free again after")) {
            assertTrue(line, main.walkTopDown().any { it.extension == "kt" && it.readText().contains(line) })
        }
    }
}
