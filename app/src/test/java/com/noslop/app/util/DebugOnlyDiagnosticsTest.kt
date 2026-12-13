package com.noslop.app.util

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_DEBUG_ONLY_DIAGNOSTICS_V1: the main-thread stall watcher and the A/V sync log run in debug builds
 * only; the A/V drift resync, a playback fix, runs in every build. (Unit tests run the debug build, so
 * these read the source.)
 */
class DebugOnlyDiagnosticsTest {
    private val src: File = listOf(File("src/main/java/com/noslop/app"), File("app/src/main/java/com/noslop/app"))
        .first { it.isDirectory }

    @Test
    fun stallWatcher_startsOnlyInDebugBuilds() {
        val s = File(src, "debug/MainThreadStallMonitor.kt").readText()
        val start = s.substring(s.indexOf("fun start()"))
        assertTrue(start.substringBefore("worker = Thread(").contains("if (!com.noslop.app.BuildConfig.DEBUG) return"))
    }

    @Test
    fun avSync_logsAndListensOnlyInDebug_butAlwaysResyncs() {
        val s = File(src, "ui/components/AvSyncDiagnostics.kt").readText()
        val log = s.substring(s.indexOf("private fun log(message: String)"))
        assertTrue(log.substringBefore("Logger.info(").contains("if (!com.noslop.app.BuildConfig.DEBUG) return"))
        assertTrue(s.contains("if (com.noslop.app.BuildConfig.DEBUG) player.addAnalyticsListener(diagnostics)"))
        assertTrue("attach still registers the player for the resync", s.contains("byPlayer[player] = diagnostics"))
        val sampler = s.substring(s.indexOf("suspend fun sampleWhilePlaying"), s.indexOf("override fun onVideoDecoderInitialized"))
        assertTrue("the resync is not behind a debug check", !sampler.contains("BuildConfig.DEBUG") && sampler.contains("player.seekTo(positionMs)"))
    }
}
