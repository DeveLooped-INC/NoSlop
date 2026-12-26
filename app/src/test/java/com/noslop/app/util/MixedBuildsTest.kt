package com.noslop.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * NOSLOP_UI_MIXED_BUILDS_V1: the UI checks with a different build on each emulator. Each result names its
 * device, build and suite, and scripts/checklist.py counts it for that build: a failure in one round is not
 * hidden by the other, and a newer run of that build alone settles it.
 */
class MixedBuildsTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private val ui = File(root, "scripts/ui_checks.sh").readText()

    private fun run(vararg cmd: String): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        assertTrue("took too long", p.waitFor(60, TimeUnit.SECONDS))
        return text
    }

    @Test
    fun aResultNamesItsDeviceBuildAndSuite_onlyWithABuildPerDevice() {
        val bash = listOf("/bin/bash", "/usr/bin/bash").map(::File).firstOrNull { it.canExecute() }
        assumeTrue("no bash here", bash != null)
        val fn = ui.substring(ui.indexOf("build_tag() {"), ui.indexOf("bg_note() { :; }"))
        val out = run(
            bash!!.path, "-c",
            """
            set -u; DEV_A=e1; DEV_B=e2; DEV_C=e3; BUILD_A='mesh only'; BUILD_B=HUB; BUILD_C='HUB + Clearnet'
            $fn
            MIXED=0; REC_DEV=e2; REC_SUITE=pair; echo "0${'$'}(build_tag)"
            MIXED=1; echo "1${'$'}(build_tag)"; REC_DEV=e3; REC_SUITE=; echo "2${'$'}(build_tag)"; REC_DEV=; echo "3${'$'}(build_tag)"
            """.trimIndent()
        )
        assertEquals(listOf("0", "1 [B: HUB, pair]", "2 [C: HUB + Clearnet]", "3"), out.trim().lines())
    }

    @Test
    fun theLastPart_putsAInTheMiddle_andOnlyWithABuildPerDevice() {
        val part = ui.substring(ui.indexOf("if [[ \$RUN_RELAY -eq 1 ]]; then"))
        val order = listOf("trio/remove_contact.yaml", "trio/wait_contact_gone.yaml", "connect \"\$DEV_A\" A \"\$HANDLE_A_NOW\" \"\$DEV_C\" C", "step \"\$DEV_B\" relay-post-B",
            "bg step \"\$DEV_C\" relay-post-through-A-on-C").map { part.indexOf(it) }
        assertTrue("$order", order.all { it >= 0 } && order == order.sorted())
    }

    @Test
    fun theWaitForTor_scrollsUpToTheStatus_beforeItWaits() {
        val flow = File(root, "scripts/maestro/common/wait_tor.yaml").readText()
        val order = listOf("tapOn: \"Network\"", "element: \"TOR ROUTING STATUS\"\n    direction: UP", "visible: \"Active Tor Proxy\"").map { flow.indexOf(it) }
        assertTrue("$order", order.all { it >= 0 } && order == order.sorted())
    }

    @Test
    fun everyFlowClosesTheKeyboardThroughTheSharedStep_whichCannotFail() {
        val flows = File(root, "scripts/maestro").walk().filter { it.extension == "yaml" }.toList()
        assertEquals(listOf("hide_keyboard.yaml"), flows.filter { Regex("(?m)^\\s*- hideKeyboard").containsMatchIn(it.readText()) }.map { it.name })
        assertTrue(File(root, "scripts/maestro/common/hide_keyboard.yaml").readText().contains("- hideKeyboard:\n    optional: true"))
        // NOSLOP_UI_SEND_NO_BACK_V1: the scanner closes itself after Send Request; a Back then leaves the DMs tab.
        val send = File(root, "scripts/maestro/pair/send_request.yaml").readText()
        assertFalse(Regex("(?m)^\\s*- back").containsMatchIn(send))
        assertTrue(send.contains("notVisible: \"Scan Mesh Peer\""))
    }

    private fun report(dir: File, folder: String, stamp: String, builds: String, vararg lines: String) {
        val f = File(dir, "docs/testing/reports/$folder/ui-checks/$stamp/report.txt")
        f.parentFile.mkdirs()
        f.writeText("NoSlop UI checks $stamp  suite all, app com.noslop.app 9.9.9, A e1, B e2, C e3, clearnet x$builds\n\n${lines.joinToString("\n")}\n")
    }

    /** The result of check 57 (UI, in full) after the check list read the reports. */
    private fun check57(dir: File): String {
        run("python3", File(root, "scripts/checklist.py").path, "--root", dir.path, "auto", "9.9.9")
        return File(dir, "docs/testing/runs/9.9.9.md").readLines().first { it.startsWith("| 57 ") }.split("|")[4].trim()
    }

    /** NOSLOP_CHECKLIST_FAIL_FIRST_V1: the summary showed only what passed (check 65, 2026-12-26). */
    @Test
    fun theFailureComesFirstInTheNotes_withItsRun() {
        assumeTrue("no python3 here", runCatching { run("python3", "--version") }.getOrDefault("").startsWith("Python 3"))
        val dir = kotlin.io.path.createTempDirectory("failfirst").toFile()
        try {
            File(root, "docs/testing/CHECKLIST.md").copyTo(File(dir, "docs/testing/CHECKLIST.md"))
            report(dir, "9.9.9-Clearnet", "20260101-000002", "", "PASS [57] dm", "INFO [57] a note")
            report(dir, "9.9.9-HUB", "20260101-000001", "", "FAIL [57] never arrived")
            assertEquals("Fail", check57(dir))
            val notes = File(dir, "docs/testing/runs/9.9.9.md").readLines().first { it.startsWith("| 57 ") }.split("|")[6].trim()
            assertTrue(notes, notes.startsWith("UI checks [HUB] 20260101-000001: FAIL never arrived"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun eachLineCountsForItsBuild_andTheNewerRunOfThatBuildDecides() {
        assumeTrue("no python3 here", runCatching { run("python3", "--version") }.getOrDefault("").startsWith("Python 3"))
        val dir = kotlin.io.path.createTempDirectory("mixed").toFile()
        try {
            File(root, "docs/testing/CHECKLIST.md").copyTo(File(dir, "docs/testing/CHECKLIST.md"))
            val r1 = ", round 1, builds A mesh only / B HUB / C Clearnet"
            val r2 = ", round 2, builds A HUB + Clearnet / B Clearnet / C HUB + Clearnet"
            report(dir, "9.9.9-HUB-Clearnet", "20260101-000001", "", "FAIL [57] dm")
            assertEquals("Fail", check57(dir))
            report(dir, "9.9.9-mixed", "20260101-000002", r1, "PASS [57] dm [A: mesh only, pair]", "FAIL [57] dm [C: Clearnet, trio]")
            report(dir, "9.9.9-mixed", "20260101-000003", r2, "PASS [57] dm [A: HUB + Clearnet, pair]", "PASS [57] dm [B: Clearnet, pair]")
            assertEquals("round 1's failure is hidden by round 2", "Fail", check57(dir))
            report(dir, "9.9.9-Clearnet", "20260101-000004", "", "SKIP [57] dm")
            assertEquals("a skipped step settled a failure", "Fail", check57(dir))
            report(dir, "9.9.9-Clearnet", "20260101-000005", "", "PASS [57] dm")
            assertEquals("the older failures still count", "Pass", check57(dir))
            report(dir, "9.9.9-mixed", "20260101-000006", r2, "FAIL [57] dm [B: Clearnet, pair]")
            assertEquals("Fail", check57(dir))
        } finally {
            dir.deleteRecursively()
        }
    }
}
