package com.noslop.app.util

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_MESH_PREFS_CLEANUP_V1 — mesh_prefs.yaml failed after saving its choices; C kept a topic filter
 * and dropped A's relayed public post (73). ui_checks.sh now clears the preferences when that step
 * fails, and the step waits longer on a slow emulator.
 */
class MeshPrefsCleanupTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private fun read(p: String) = File(root, p).readText()

    @Test
    fun aFailedMeshPreferencesStepIsClearedAfter() {
        val ui = read("scripts/ui_checks.sh")
        assertTrue(ui.contains("if ! flow \"\$d\" mesh-preferences \"117\" single/mesh_prefs.yaml; then"))
        assertTrue(ui.contains("flow \"\$d\" mesh-preferences-cleared \"-\" single/mesh_prefs_clear.yaml"))
        val clear = read("scripts/maestro/single/mesh_prefs_clear.yaml")
        assertTrue(clear.contains("- tapOn: \"Clear Choices\"\n- tapOn: \"Save Preferences\""))
        assertTrue(clear.contains("Everything: no categories, genres or tags chosen"))
    }

    @Test
    fun theStepWaitsLongEnoughOnASlowEmulator() {
        val flow = read("scripts/maestro/single/mesh_prefs.yaml")
        assertTrue(Regex("""element: "\.\*\$\{TAG\}\.\*"\s+timeout: 120000""").containsMatchIn(flow))
    }
}
