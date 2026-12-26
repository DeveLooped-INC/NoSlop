package com.noslop.app.mesh

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import androidx.camera.video.Recorder
import com.noslop.app.debug.Logger

/**
 * NOSLOP_BLUETOOTH_MIC_V1: records a video's sound with a connected Bluetooth headset (Settings > Content >
 * Use Bluetooth Microphone, on by default). Its microphone works only over the headset's call channel, which
 * takes a second or two to open: the recording screens' countdown covers that. It is closed right after the
 * recording, so music returns to full quality. Without a headset, or if anything here fails, the phone's own
 * microphone records as before.
 */
class BluetoothMic(context: Context) {
    private val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var open = false

    /** A headset with a microphone is connected. Asking needs no permission. */
    fun isConnected(): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audio.availableCommunicationDevices.any { isBluetoothMic(it.type) }
        else audio.getDevices(AudioManager.GET_DEVICES_INPUTS).any { isBluetoothMic(it.type) }
    } catch (e: Exception) {
        Logger.warn(TAG, "Bluetooth microphones could not be listed: ${e.message}")
        false
    }

    fun start() {
        if (open) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val devices = audio.availableCommunicationDevices
                val headset = devices.firstOrNull { it.type == bestOf(devices.map { d -> d.type }) } ?: return
                open = audio.setCommunicationDevice(headset)
                Logger.info(TAG, if (headset.type == AudioDeviceInfo.TYPE_BLE_HEADSET) "Connection: LE Audio" else "Connection: call channel (SCO)")
            } else {
                @Suppress("DEPRECATION")
                audio.startBluetoothSco()
                @Suppress("DEPRECATION")
                audio.isBluetoothScoOn = true
                open = true
            }
            Logger.info(TAG, if (open) "Recording with the Bluetooth microphone" else "The Bluetooth microphone refused; using the phone's")
        } catch (e: Exception) {
            Logger.warn(TAG, "The Bluetooth microphone could not be opened: ${e.message}")
        }
    }

    fun stop() {
        if (!open) return
        open = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audio.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audio.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                audio.stopBluetoothSco()
            }
        } catch (e: Exception) {
            Logger.warn(TAG, "The Bluetooth microphone could not be closed: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "BLUETOOTH_MIC"

        /** Call-quality (SCO) and LE Audio headsets. A speaker or music-only (A2DP) device has no microphone. */
        internal fun isBluetoothMic(type: Int): Boolean =
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || type == AudioDeviceInfo.TYPE_BLE_HEADSET

        /**
         * The connection to record over. A headset can offer both: LE Audio sounds clearly better than the call
         * channel, which carries speech only (8 or 16 kHz, whatever the recording's own quality).
         */
        internal fun bestOf(types: List<Int>): Int? =
            types.firstOrNull { it == AudioDeviceInfo.TYPE_BLE_HEADSET } ?: types.firstOrNull { isBluetoothMic(it) }

        /**
         * CameraX records with Android's camcorder source, which always means the phone's own microphone. The
         * plain microphone source follows the chosen headset. CameraX 1.5 has that choice, but not as public
         * API, so it is looked up by name (kept in proguard-rules.pro). False when it isn't there: the
         * recording then stays on the phone's microphone.
         */
        fun recordFromChosenMic(builder: Recorder.Builder): Boolean = try {
            val method = Recorder.Builder::class.java.declaredMethods.first {
                it.name.startsWith("setAudioSource") && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
            }
            method.isAccessible = true
            method.invoke(builder, MediaRecorder.AudioSource.MIC)
            true
        } catch (e: Exception) {
            Logger.warn(TAG, "This CameraX has no choice of microphone; using the phone's: ${e.message}")
            false
        }
    }
}
