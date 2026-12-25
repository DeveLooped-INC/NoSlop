package com.noslop.app.util

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * scripts/maestro/ drives the app by the text on its screens. If a label the flows tap or wait for
 * were renamed, a two-hour UI run would fail; this test fails at once instead. It also checks that
 * every flow a flow runs exists, and that ui_checks.sh runs only flows that exist (single/, pair/,
 * trio/ and common/).
 */
class UiChecksFlowsTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private val flowsDir = File(root, "scripts/maestro")
    private val flows: List<File> by lazy {
        flowsDir.walkTopDown().filter { it.isFile && it.extension == "yaml" }.toList()
    }
    private val mainSources: String by lazy {
        File(root, "app/src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .joinToString("\n") { it.readText() }
    }

    // Keys whose quoted value is a label that must be on screen. notVisible / assertNotVisible are
    // left out: they name what must NOT be there (the removed Mentions switch, say).
    private val labelLine = Regex("""^\s*-?\s*(tapOn|visible|assertVisible|element|text|below|rightOf|longPressOn):\s*"(.*)"\s*$""")

    // Android's own "isn't responding" dialog, answered by common/ready_screen.yaml (NOSLOP_UI_ANR_V1).
    private val androidLabels = setOf("common/ready_screen.yaml: isn.t responding", "common/ready_screen.yaml: Wait")

    /** The plain texts a label stands for: alternatives split, regex escapes undone, wildcards cut. */
    private fun textsOf(yamlValue: String): List<String> {
        val value = yamlValue.replace("\\\\", "\\")              // YAML's escaped backslash
        if (value.contains("\${")) return emptyList()           // filled in by ui_checks.sh
        return value.split("|").mapNotNull { part ->
            val core = part.replace(".*", "\u0000").replace("\\.", ".").replace("\\?", "?")
                .split("\u0000").maxByOrNull { it.length }!!.trim()
            core.takeIf { it.length >= 2 && !Regex("""[\[\]+*^$()]""").containsMatchIn(it) }
        }
    }

    @Test
    fun everyLabelTheFlowsUse_isInTheApp() {
        assertTrue("no flows found in $flowsDir", flows.isNotEmpty())
        val missing = mutableListOf<String>()
        for (flow in flows) {
            for (line in flow.readLines()) {
                val m = labelLine.find(line) ?: continue
                for (text in textsOf(m.groupValues[2])) {
                    if ("${flow.relativeTo(flowsDir).invariantSeparatorsPath}: $text" in androidLabels) continue
                    val wildcard = m.groupValues[2].contains(".*")
                    val found = if (wildcard) mainSources.contains(text) else mainSources.contains("\"$text\"")
                    if (!found) missing += "${flow.relativeTo(flowsDir)}: \"$text\""
                }
            }
        }
        assertTrue("labels the UI flows use but the app no longer shows:\n" + missing.joinToString("\n"), missing.isEmpty())
    }

    @Test
    fun everyFlowAFlowRuns_exists() {
        val ref = Regex("""^\s*-?\s*(runFlow|file):\s*([^\s"]+\.yaml)\s*$""")
        val missing = flows.flatMap { flow ->
            flow.readLines().mapNotNull { ref.find(it)?.groupValues?.get(2) }
                .filterNot { File(flow.parentFile, it).isFile }
                .map { "${flow.relativeTo(flowsDir)} runs $it" }
        }
        assertTrue("flows that run a missing flow:\n" + missing.joinToString("\n"), missing.isEmpty())
    }

    @Test
    fun theScriptOnlyRunsFlowsThatExist() {
        val script = File(root, "scripts/ui_checks.sh").readText()
        val used = Regex("""\b((?:single|pair|trio|common)/[a-z_]+\.yaml)""").findAll(script).map { it.groupValues[1] }.toSet()
        assertTrue(used.isNotEmpty())
        for (f in used) assertTrue("ui_checks.sh runs $f, which doesn't exist", File(flowsDir, f).isFile)
    }
}
