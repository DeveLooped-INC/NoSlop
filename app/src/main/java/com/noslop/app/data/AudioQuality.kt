package com.noslop.app.data

/**
 * NOSLOP_AUDIO_QUALITY_V1: Settings > Media Quality > Audio Quality ("low" / "medium" / "high") applied to
 * clearnet audio. It used to be saved and shown but read by nothing.
 *
 * It decides which encoding Jamendo streams and which file of an Internet Archive item is played. Both are
 * fixed when a feed page is fetched, so a change applies to audio fetched from then on. Podcast enclosures
 * are a single file, so they have nothing to choose. Videos recorded in the app have their own setting
 * (NOSLOP_RECORDING_SOUND_V1, [com.noslop.app.mesh.RecordingSound]).
 */
object AudioQuality {
    const val LOW = "low"
    const val MEDIUM = "medium"
    const val HIGH = "high"

    /** The current setting; "medium" (the default) until settings are loaded, e.g. in unit tests. */
    fun current(): String = try {
        com.noslop.app.NoSlopApp.repository.mediaSettingsFlow.value.audioQuality
    } catch (e: UninitializedPropertyAccessException) {
        MEDIUM
    }

    /**
     * Jamendo's `audioformat`: mp31 is 96 kbps MP3 (Jamendo's default, what every quality used before), mp32
     * is VBR MP3 at higher quality. Only "high" asks for more data over Tor.
     */
    fun jamendoFormat(quality: String): String = if (quality == HIGH) "mp32" else "mp31"

    /**
     * Picks the file to play from an Internet Archive item's (name, format) list, or null if none is
     * playable. Playable is unchanged: the MP3 formats, or a .mp3/.ogg/.m4a/.flac file. Among those:
     *  - low: the smallest MP3 (64 kbps and under), then Ogg, then VBR MP3, then the rest;
     *  - medium: VBR MP3, then 112-192 kbps MP3, then any other MP3 / M4A, then Ogg;
     *  - high: 256 kbps MP3 and up, then VBR MP3, then 160 kbps and up, then the rest.
     * FLAC is always last: a lossless master is tens of megabytes, too much to stream over Tor.
     * Ties keep the archive's own order.
     */
    fun pickArchiveAudio(files: List<Pair<String, String?>>, quality: String): Pair<String, String?>? {
        val playable = files.filter { (name, format) ->
            val n = name.lowercase()
            format == "VBR MP3" || format == "128Kbps MP3" || format == "MP3" ||
                n.endsWith(".mp3") || n.endsWith(".ogg") || n.endsWith(".m4a") || n.endsWith(".flac")
        }
        return playable.minByOrNull { (name, format) -> rank(name, format, quality) }
    }

    private val KBPS = Regex("(\\d+)\\s*kbps")

    private fun rank(name: String, format: String?, quality: String): Int {
        val f = format?.lowercase() ?: ""
        val n = name.lowercase()
        val kbps = KBPS.find(f)?.groupValues?.get(1)?.toIntOrNull()
        val flac = f.contains("flac") || n.endsWith(".flac")
        val vbrMp3 = f == "vbr mp3"
        val mp3 = f.contains("mp3") || n.endsWith(".mp3")
        val m4a = n.endsWith(".m4a")
        val ogg = f.contains("ogg") || n.endsWith(".ogg")
        if (flac) return 99
        return when (quality) {
            LOW -> when {
                kbps != null && kbps <= 64 -> 0
                ogg -> 1
                vbrMp3 -> 2
                kbps != null && kbps <= 128 -> 3
                mp3 || m4a -> 4
                else -> 5
            }
            HIGH -> when {
                kbps != null && kbps >= 256 -> 0
                vbrMp3 -> 1
                kbps != null && kbps >= 160 -> 2
                mp3 || m4a -> 3
                ogg -> 4
                else -> 5
            }
            else -> when {
                vbrMp3 -> 0
                kbps != null && kbps in 112..192 -> 1
                mp3 || m4a -> 2
                ogg -> 3
                else -> 4
            }
        }
    }
}
