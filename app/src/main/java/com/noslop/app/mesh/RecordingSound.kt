package com.noslop.app.mesh

import android.annotation.SuppressLint
import android.util.Range
import androidx.camera.video.MediaSpec
import androidx.camera.video.Recorder
import com.noslop.app.data.AudioQuality
import com.noslop.app.debug.Logger

/**
 * NOSLOP_RECORDING_SOUND_V1: the least a recorded video's sound is encoded with. CameraX takes the bitrate
 * from the phone's own video profile, which on many phones is 96 kbit/s for two channels. Settings > Content >
 * Recording Sound Quality sets a minimum; a phone that records with more keeps doing so. The compression before
 * sending copies the sound as it is, so this is also what the others hear.
 */
object RecordingSound {
    private const val TAG = "RECORDING_SOUND"
    private const val MOST = 512_000 // what Android's AAC encoder accepts

    /** Bits per second, or null to leave it to the phone. */
    internal fun atLeast(quality: String): Int? = when (quality) {
        AudioQuality.LOW -> null
        AudioQuality.HIGH -> 256_000
        else -> 192_000
    }

    /**
     * CameraX 1.5 can do this but offers it to apps only from 1.7, so its settings are reached through the
     * builder's field (kept in proguard-rules.pro). If that fails, the phone's own bitrate is used as before.
     */
    @SuppressLint("RestrictedApi")
    fun apply(builder: Recorder.Builder, quality: String): Boolean {
        val least = atLeast(quality) ?: return false
        return try {
            val field = Recorder.Builder::class.java.declaredFields.first { it.type == MediaSpec.Builder::class.java }
            field.isAccessible = true
            (field.get(builder) as MediaSpec.Builder).configureAudio { it.setBitrate(Range(least, MOST)) }
            Logger.info(TAG, "Sound is recorded with at least ${least / 1000} kbit/s")
            true
        } catch (e: Exception) {
            Logger.warn(TAG, "This CameraX has no choice of audio bitrate; using the phone's: ${e.message}")
            false
        }
    }
}
