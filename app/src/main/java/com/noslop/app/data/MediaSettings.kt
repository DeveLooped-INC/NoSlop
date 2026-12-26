package com.noslop.app.data

import com.google.gson.Gson

data class MediaSettings(
    val enabled: Boolean = true,
    val maxFileSizeMB: Int = 250,
    val autoDownloadFriends: Boolean = true,
    val autoDownloadPublic: Boolean = false,
    val backgroundPlayEnabled: Boolean = false,
    val backgroundPlayOutsideApp: Boolean = false,
    val videoQuality: String = "medium",
    val audioQuality: String = "medium",
    val imageQuality: String = "medium",
    val enableWebViewEmbeds: Boolean = false,
    /** NOSLOP_VIDEO_POPOUT_V1: a playing feed video goes on in a small window when the app is left. */
    val popoutVideo: Boolean = true,
    /** NOSLOP_BLUETOOTH_MIC_V1: videos are recorded with a connected Bluetooth headset's microphone. */
    val useBluetoothMic: Boolean = true,
    /** NOSLOP_RECORDING_SOUND_V1: the sound of videos recorded in the app. Not [audioQuality], which is what is played. */
    val recordingSoundQuality: String = "high"
) {
    fun toJson(): String = com.noslop.app.util.Json.gson.toJson(this)

    companion object {
        fun fromJson(json: String?): MediaSettings {
            if (json == null) return MediaSettings()
            return try {
                com.noslop.app.util.Json.gson.fromJson(json, MediaSettings::class.java)
            } catch (e: Exception) {
                MediaSettings()
            }
        }
    }
}
