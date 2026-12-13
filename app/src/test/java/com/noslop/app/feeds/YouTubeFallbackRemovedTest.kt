package com.noslop.app.feeds

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_NO_INVIDIOUS_FALLBACK_V1: the dead Piped/Invidious stream fallback is gone. */
class YouTubeFallbackRemovedTest {
    private val src: File = listOf(File("src/main/java/com/noslop/app"), File("app/src/main/java/com/noslop/app"))
        .first { it.isDirectory }

    @Test
    fun noInvidiousClient_andNoFallbackCall() {
        assertFalse(File(src, "feeds/api/InvidiousApiClient.kt").exists())
        val offenders = src.walkTopDown().filter { it.isFile && it.extension == "kt" && it.readText().contains("InvidiousApiClient") }
            .map { it.name }.toList()
        assertTrue(offenders.toString(), offenders.isEmpty())
        val yt = File(src, "feeds/api/YouTubeInternalClient.kt").readText()
        assertTrue(yt.contains("NOSLOP_NO_INVIDIOUS_FALLBACK_V1"))
    }
}
