package com.noslop.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * docs/testing/CHECKLIST.md is the Manual Test Check List. scripts/checklist.py turns it into a
 * release's run file and fills in what scripts/device_checks.sh and scripts/ui_checks.sh report, by
 * check number. This test keeps the three in step: the table parses, numbers are unique, the
 * Automated column says only what the scripts really report, and every check a script reports a
 * result for is marked as automated.
 */
class ChecklistTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private data class Check(val n: Int, val needs: String, val auto: String)

    private val checks: List<Check> by lazy {
        File(root, "docs/testing/CHECKLIST.md").readLines()
            .filter { Regex("""^\|\s*\d+\s*\|""").containsMatchIn(it) }
            .map { line ->
                val cells = line.trim().split(Regex("""(?<!\\)\|""")).drop(1).dropLast(1).map { it.trim() }
                assertEquals("6 cells (# | Area | Check | Needs | Automated | Changed): $line", 6, cells.size)
                Check(cells[0].toInt(), cells[3], cells[4])
            }
    }

    private fun numbers(spec: String): Set<Int> = spec.split(",").flatMap { part ->
        val p = part.trim()
        val range = Regex("""(\d+)-(\d+)""").matchEntire(p)
        when {
            range != null -> (range.groupValues[1].toInt()..range.groupValues[2].toInt()).toList()
            p.toIntOrNull() != null -> listOf(p.toInt())
            else -> emptyList()
        }
    }.toSet()

    private fun families(auto: String): Set<String> =
        setOf("Device", "UI").filter { Regex("""\b$it\b""").containsMatchIn(auto.substringBefore(";")) }.toSet()

    private fun marked(family: String) = checks.filter { family in families(it.auto) }.map { it.n }.toSet()

    /** Check numbers a script gives a result for: record "N" STATUS, and the UI driver's flow/step calls. */
    private fun reported(script: String, statuses: String): Set<Int> {
        val text = File(root, "scripts/$script").readText()
        val out = mutableSetOf<Int>()
        Regex("""record "([0-9,\-]+)" (?:$statuses)""").findAll(text).forEach { out += numbers(it.groupValues[1]) }
        if (script == "ui_checks.sh") {
            Regex("""(?:flow|step)\s+"\$[A-Za-z_]+"\s+"?[^"\s]+"?\s+"([0-9,\-]+)"""").findAll(text)
                .forEach { out += numbers(it.groupValues[1]) }
        }
        return out
    }

    @Test
    fun theTableParses_andNumbersAreUnique() {
        assertTrue("no checks found", checks.size >= 100)
        val dupes = checks.groupBy { it.n }.filter { it.value.size > 1 }.keys
        assertTrue("numbers listed twice: $dupes", dupes.isEmpty())
        val noNeeds = checks.filter { it.needs.isBlank() }.map { it.n }
        assertTrue("checks without Needs: $noNeeds", noNeeds.isEmpty())
    }

    @Test
    fun theAutomatedColumn_isWellFormed() {
        val form = Regex("""^((Device|UI|Device \+ UI)(; part: .+)?)?$""")
        val bad = checks.filterNot { form.matches(it.auto) }.map { "${it.n}: \"${it.auto}\"" }
        assertTrue("Automated must be empty, Device, UI or Device + UI, optionally \"; part: …\":\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun checksMarkedAutomated_areReportedByTheirScript() {
        val device = marked("Device") - reported("device_checks.sh", "PASS|FAIL|INFO")
        val ui = marked("UI") - reported("ui_checks.sh", "PASS|FAIL")
        assertTrue("marked Device but device_checks.sh reports nothing for: $device", device.isEmpty())
        assertTrue("marked UI but ui_checks.sh reports nothing for: $ui", ui.isEmpty())
    }

    @Test
    fun everyCheckAScriptPassesOrFails_isMarkedAutomated() {
        val device = reported("device_checks.sh", "PASS|FAIL") - marked("Device")
        // ui_checks.sh reports 65 only when it couldn't turn "Hide messages from screenshots" back on:
        // the setting the device checks test (65), left off by the UI run. It fails 113 when Android reported
        // the app not responding (NOSLOP_UI_ANR_V1), and never passes it.
        val ui = reported("ui_checks.sh", "PASS|FAIL") - marked("UI") - setOf(65, 113)
        assertTrue("device_checks.sh passes or fails checks not marked Device: $device", device.isEmpty())
        assertTrue("ui_checks.sh passes or fails checks not marked UI: $ui", ui.isEmpty())
    }
}
