package com.noslop.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * scripts/ui_checks.sh runs steps on different devices at the same time (bg / bg_wait). This test runs
 * that very code (the lines of its "side by side" section) in bash, with stub steps that sleep, and
 * checks what the UI runs rely on: results come in the order the steps were started, not the order
 * they finished; --as sets its variable; a failed step makes bg_wait fail; a background step can tell
 * the main run that screenshots are allowed on its device; and two steps at once on one device are
 * refused. Skipped where there is no bash.
 */
class UiChecksSideBySideTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private fun section(): String {
        val lines = File(root, "scripts/ui_checks.sh").readLines()
        val start = lines.indexOfFirst { it.startsWith("# ---") && it.contains("side by side") }
        val end = lines.indexOfFirst { it.startsWith("# (end of side by side") }
        assertTrue("ui_checks.sh has no side by side section", start >= 0 && end > start)
        return lines.subList(start, end).joinToString("\n")
    }

    // A stub "step <device> <name> <what> <ids> <seconds>": sleeps, then reports; "fail" fails, and
    // "screens" tells the main run that screenshots are allowed on its device (as hiding_off does).
    private val stubs = """
        set -uo pipefail
        D=''; N=''; CLR=''; HIDING_OFF=()
        die() { echo "DIE ${'$'}*"; exit 2; }
        RES=(); record() { RES+=("${'$'}1|${'$'}2|${'$'}3"); }
        step() {
          sleep "${'$'}5"
          if [[ ${'$'}3 == fail ]]; then record 9 FAIL "${'$'}3 on ${'$'}1"; return 1; fi
          if [[ ${'$'}3 == screens ]]; then HIDING_OFF+=("${'$'}1"); bg_note H "${'$'}1"; fi
          record 9 PASS "${'$'}3 on ${'$'}1"
        }
    """.trimIndent()

    private fun bash(body: String): Pair<Int, String> {
        val bash = listOf("/bin/bash", "/usr/bin/bash").map(::File).firstOrNull { it.canExecute() }
        assumeTrue("no bash here", bash != null)
        val script = File.createTempFile("side-by-side", ".sh")
        val dir = kotlin.io.path.createTempDirectory("side-by-side").toFile()
        try {
            script.writeText("OUT='${dir.absolutePath}'\n$stubs\n${section()}\n$body\n")
            val p = ProcessBuilder(bash!!.path, script.path).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            assertTrue("bash took too long", p.waitFor(60, TimeUnit.SECONDS))
            return p.exitValue() to text
        } finally {
            script.delete(); dir.deleteRecursively()
        }
    }

    private val results = """printf 'R=%s\n' "${'$'}{RES[@]}"; echo "hiding=${'$'}{HIDING_OFF[*]}""""

    @Test
    fun resultsComeInTheOrderTheStepsStarted_andTheStepsRunTogether() {
        val (code, text) = bash(
            """
            t0=${'$'}SECONDS
            bg step dev1 x slow 0 2
            bg --as V step dev2 x quick 0 0.2
            bg step dev3 x screens 0 0.2
            bg_wait; echo "rc=${'$'}? V=${'$'}V took=${'$'}(( SECONDS - t0 ))"
            $results
            """.trimIndent()
        )
        assertEquals(text, 0, code)
        assertTrue(text, Regex("""rc=0 V=1 took=\d+""").containsMatchIn(text))
        val took = Regex("""took=(\d+)""").find(text)!!.groupValues[1].toInt()
        assertTrue("the three ran one after another ($took s)", took <= 3)
        assertEquals(
            listOf("R=9|PASS|slow on dev1", "R=9|PASS|quick on dev2", "R=9|PASS|screens on dev3"),
            text.lines().filter { it.startsWith("R=") }
        )
        assertTrue(text, text.lines().contains("hiding=dev3"))
    }

    @Test
    fun aFailedStepMakesTheWaitFail_andSetsItsVariableToZero() {
        val (code, text) = bash(
            """
            bg --as W step dev1 x fail 0 0.1
            bg step dev2 x fine 0 0.1
            bg_wait; echo "rc=${'$'}? W=${'$'}W"
            $results
            """.trimIndent()
        )
        assertEquals(text, 0, code)
        assertTrue(text, text.contains("rc=1 W=0"))
        assertTrue(text, text.contains("R=9|FAIL|fail on dev1") && text.contains("R=9|PASS|fine on dev2"))
    }

    @Test
    fun twoStepsAtOnceOnOneDevice_areRefused() {
        val (code, text) = bash("bg step dev1 x one 0 0.1\nbg step dev1 x two 0 0.1\nbg_wait")
        assertEquals(text, 2, code)
        assertTrue(text, text.contains("DIE two steps at once on dev1"))
    }

    @Test
    fun afterTheWait_theDeviceIsFreeAgain() {
        val (code, text) = bash("bg step dev1 x one 0 0.1; bg_wait\nbg step dev1 x two 0 0.1; bg_wait\n$results")
        assertEquals(text, 0, code)
        assertTrue(text, text.contains("R=9|PASS|one on dev1") && text.contains("R=9|PASS|two on dev1"))
    }
}
