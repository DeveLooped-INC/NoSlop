package com.noslop.app.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_RECORDING_SOUND_V1 */
class RecordingSoundTest {
    private val app: File = listOf(File("."), File("app")).first { File(it, "src/main/java").isDirectory }
    private fun read(p: String) = File(app, "src/main/java/com/noslop/app/$p").readText()

    @Test
    fun theRecordingSoundSettingDecides() {
        assertNull("low: what the phone does", RecordingSound.atLeast("low"))
        assertEquals(192_000, RecordingSound.atLeast("medium"))
        assertEquals(256_000, RecordingSound.atLeast("high"))
        assertEquals("unknown counts as medium", 192_000, RecordingSound.atLeast(""))
    }

    @Test
    fun itHasItsOwnSwitch_highUnlessChosenOtherwise() {
        val settings = com.noslop.app.data.MediaSettings
        assertEquals("high", settings.fromJson(null).recordingSoundQuality)
        assertEquals("settings saved before it existed", "high", settings.fromJson("""{"audioQuality":"low"}""").recordingSoundQuality)
        assertEquals("low", settings.fromJson("""{"recordingSoundQuality":"low"}""").recordingSoundQuality)
        assertTrue(read("ui/tabs/SettingsTab.kt").contains("mediaSettings.copy(recordingSoundQuality = it)"))
    }

    /** If a CameraX update changes this, it fails here before recordings silently go back to the phone's bitrate. */
    @Test
    fun cameraXStillHasTheSettings() {
        val spec = androidx.camera.video.MediaSpec.Builder::class.java
        assertEquals(1, androidx.camera.video.Recorder.Builder::class.java.declaredFields.count { it.type == spec })
        assertTrue(File(app, "proguard-rules.pro").readText().contains("androidx.camera.video.MediaSpec\$Builder *;"))
    }

    @Test
    fun everyRecordingUsesIt() {
        val capture = read("mesh/MediaCaptureManager.kt")
        assertTrue(capture.contains("RecordingSound.apply(recorderBuilder, mediaSettings.recordingSoundQuality)"))
        assertTrue("before the recorder is made", capture.indexOf("RecordingSound.apply(") < capture.indexOf("recorderBuilder.build()"))
        val others = File(app, "src/main/java").walkTopDown().filter { it.extension == "kt" && it.readText().contains("Recorder.Builder()") }.map { it.name }.toList()
        assertEquals("the only place that makes a recorder", listOf("MediaCaptureManager.kt"), others)
    }
}
