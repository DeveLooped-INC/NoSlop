package com.noslop.app.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_BLUETOOTH_MIC_V1 */
class BluetoothMicTest {
    private val app: File = listOf(File("."), File("app")).first { File(it, "src/main/java").isDirectory }
    private fun read(p: String) = File(app, "src/main/java/com/noslop/app/$p").readText()

    @Test
    fun onlyADeviceWithAMicrophoneCounts() {
        assertTrue("SCO headset", BluetoothMic.isBluetoothMic(7))
        assertTrue("LE Audio headset", BluetoothMic.isBluetoothMic(26))
        assertFalse("A2DP: music only", BluetoothMic.isBluetoothMic(8))
        assertFalse("the phone's own", BluetoothMic.isBluetoothMic(15))
        assertFalse("a wired headset", BluetoothMic.isBluetoothMic(3))
    }

    @Test
    fun leAudioIsPreferredToTheCallChannel() {
        assertEquals(26, BluetoothMic.bestOf(listOf(1, 2, 7, 26)))
        assertEquals(26, BluetoothMic.bestOf(listOf(26, 7)))
        assertEquals(7, BluetoothMic.bestOf(listOf(1, 2, 7)))
        assertEquals("no headset", null, BluetoothMic.bestOf(listOf(1, 2, 3, 8)))
    }

    /** If a CameraX update drops the method, this fails before a recording silently stays on the phone's microphone. */
    @Test
    fun cameraXStillHasTheChoiceOfMicrophone() {
        assertTrue(androidx.camera.video.Recorder.Builder::class.java.declaredMethods.any {
            it.name.startsWith("setAudioSource") && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
        })
        assertTrue("and R8 keeps its name", File(app, "proguard-rules.pro").readText().contains("*** setAudioSource*(int);"))
    }

    @Test
    fun everyRecordingScreenOpensItDuringTheCountdown_andItIsClosedAfterwards() {
        for (f in listOf("ui/UnifiedFeedTab.kt", "ui/components/ChatThreadScreen.kt", "ui/components/GroupChatThreadScreen.kt")) {
            assertTrue(f, read(f).contains("countdown = 3; captureManager.prepareMicrophone()"))
        }
        assertEquals("when the recording ends, and when the camera is closed", 2, Regex("bluetoothMic\\.stop\\(\\)").findAll(read("mesh/MediaCaptureManager.kt")).count())
        assertTrue(read("data/MediaSettings.kt").contains("val useBluetoothMic: Boolean = true"))
        assertTrue(File(app, "src/main/AndroidManifest.xml").readText().contains("android.permission.MODIFY_AUDIO_SETTINGS"))
    }
}
