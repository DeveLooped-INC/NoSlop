package com.noslop.app.util

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * scripts/device_checks.sh reads the app's log and screens by their exact text. If one of those
 * texts changed in the app, the script would quietly report the wrong result, so each one is held
 * against the source here.
 */
class DeviceChecksScriptTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private val script: String by lazy { File(root, "scripts/device_checks.sh").readText() }
    private val mainSources: String by lazy {
        File(root, "app/src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .joinToString("\n") { it.readText() }
    }

    private fun source(path: String) = File(root, "app/src/main/java/com/noslop/app/$path").readText()

    @Test
    fun theLogLinesItLooksFor_areStillWritten() {
        for (line in listOf("Tor is READY", "Re-issued canonical signature", "Main thread blocked", "NoSlop/JANK")) {
            assertTrue("the script no longer looks for '$line'", script.contains(line))
        }
        for (line in listOf("Tor is READY", "Re-issued canonical signature", "Main thread blocked")) {
            assertTrue("the app no longer logs '$line'", mainSources.contains(line))
        }
        assertTrue(source("debug/MainThreadStallMonitor.kt").contains("Logger.warn(\"JANK\""))
    }

    @Test
    fun theAvSyncTimingLines_keepTheirPrefix() {
        // The script tells the debug-only timing lines from the resync lines by " +<n>ms ".
        assertTrue(source("ui/components/AvSyncDiagnostics.kt").contains(" +\${SystemClock.elapsedRealtime() - startRealtimeMs}ms \$message"))
        assertTrue(script.contains("' \\+[0-9]+ms '"))
    }

    @Test
    fun thePackagesAndTheActivityItStarts_exist() {
        val gradle = File(root, "app/build.gradle.kts").readText()
        assertTrue(gradle.contains("applicationId = \"com.noslop.app\""))
        assertTrue(gradle.contains("applicationId = \"com.noslop.me.app\""))
        assertTrue(gradle.contains("applicationIdSuffix = \".debug\""))
        for (p in listOf("com.noslop.app", "com.noslop.app.debug", "com.noslop.me.app", "com.noslop.me.app.debug")) {
            assertTrue(p, script.contains(p))
        }
        assertTrue(File(root, "app/src/main/java/com/noslop/app/MainActivity.kt").isFile)
        assertTrue(script.contains("ACTIVITY=\"com.noslop.app.MainActivity\""))
    }

    @Test
    fun theScreenTextsItReads_areStillShown() {
        val feedTab = source("ui/UnifiedFeedTab.kt")
        assertTrue(feedTab.contains("Text(\"HUBs\".tr"))
        assertTrue(feedTab.contains("Text(\"Alerts\".tr"))
        assertTrue(source("ui/tabs/SettingsTab.kt").contains("Text(\"Notifications\".tr"))
        assertTrue(source("ui/tabs/DMsTab.kt").contains("SecureWhileShown()"))
        for (label in listOf("text=\"Notifications\"", "\"HUBs\"", "\"Alerts\"")) assertTrue(label, script.contains(label))
    }

    /** NOSLOP_DEVICE_CHECKS_HIDING_V1: a stopped UI check leaves the setting off, which failed check 65 (2026-12-26). */
    @Test
    fun itReadsTheHidingSwitch_andTurnsItOnOnlyOnAnEmulator() {
        val setting = source("ui/components/ScreenSecurity.kt")
        assertTrue(setting.contains("Text(\"Hide messages from screenshots\".tr"))
        assertTrue(setting.contains("\"Messages can't be captured in screenshots"))
        assertTrue(script.contains("== \"Hide messages from screenshots\""))
        assertTrue(script.contains("startswith(\"Messages can't be captured in screenshots\")"))
        assertTrue(script.contains("[[ \"\$HIDING\" == off && \"\$SERIAL\" == emulator-* ]] || return 0"))
        assertTrue("read before the DMs tab is judged", script.indexOf("check_hiding \"\$TOP\"") < script.indexOf("grep -q 'SECURE'"))
    }

    @Test
    fun theLabelsItTapsAndWaitsFor_areStillShown() {
        // The script drives the app itself: closes pop-ups, swipes through the feed tutorial, opens
        // Settings > General down to the notification switches, and the DMs tab.
        for (label in listOf("Remind Me Later", "Later", "Continue Browsing", "Tutorial", "Feed", "Settings", "General", "DMs")) {
            assertTrue("the script no longer uses '$label'", script.contains("\"$label\""))
            assertTrue("the app no longer shows '$label'", mainSources.contains("\"$label\".tr"))
        }
        assertTrue(source("ui/tabs/SettingsTab.kt").contains("Text(\"Comments & Replies\".tr"))
        assertTrue(script.contains("Comments &amp; Replies"))
    }
}
