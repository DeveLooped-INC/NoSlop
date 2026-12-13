package com.noslop.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** NOSLOP_AUDIO_QUALITY_V1 */
class AudioQualityTest {

    // A typical Internet Archive item, in the archive's own order (FLAC master first).
    private val item = listOf(
        "track01.flac" to "Flac",
        "track01_64kb.mp3" to "64Kbps MP3",
        "track01.ogg" to "Ogg Vorbis",
        "track01.mp3" to "VBR MP3",
        "track01_128kb.mp3" to "128Kbps MP3",
        "track01_320kb.mp3" to "320Kbps MP3",
        "track01.png" to "PNG"
    )

    private fun pick(q: String, files: List<Pair<String, String?>> = item) = AudioQuality.pickArchiveAudio(files, q)?.first

    @Test
    fun eachQualityPicksItsFile_andNeverTheFlacMasterWhileAnythingElseExists() {
        assertEquals("track01_64kb.mp3", pick(AudioQuality.LOW))
        assertEquals("track01.mp3", pick(AudioQuality.MEDIUM))
        assertEquals("track01_320kb.mp3", pick(AudioQuality.HIGH))
    }

    @Test
    fun withoutThePreferredFile_theNextBestIsUsed() {
        val noVbr = item.filterNot { it.second == "VBR MP3" }
        assertEquals("track01_128kb.mp3", pick(AudioQuality.MEDIUM, noVbr))
        val no320 = item.filterNot { it.second == "320Kbps MP3" }
        assertEquals("track01.mp3", pick(AudioQuality.HIGH, no320))
    }

    @Test
    fun flacOnlyWhenNothingElseIsPlayable_andNothingPlayableIsNull() {
        assertEquals("a.flac", pick(AudioQuality.HIGH, listOf("a.flac" to "Flac", "cover.jpg" to "JPEG")))
        assertNull(pick(AudioQuality.MEDIUM, listOf("cover.jpg" to "JPEG", "notes.txt" to "Text")))
    }

    @Test
    fun anUnknownSettingBehavesAsMedium() = assertEquals(pick(AudioQuality.MEDIUM), pick("something-else"))

    @Test
    fun jamendoOnlyHighAsksForTheLargerStream() {
        assertEquals("mp31", AudioQuality.jamendoFormat(AudioQuality.LOW))
        assertEquals("mp31", AudioQuality.jamendoFormat(AudioQuality.MEDIUM))
        assertEquals("mp32", AudioQuality.jamendoFormat(AudioQuality.HIGH))
    }

    @Test
    fun withoutLoadedSettings_currentIsMedium() = assertEquals(AudioQuality.MEDIUM, AudioQuality.current())
}
