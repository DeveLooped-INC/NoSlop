// FILE: app/src/test/java/com/noslop/app/ui/KeptLoadControlTest.kt
package com.noslop.app.ui

import androidx.media3.exoplayer.analytics.PlayerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** NOSLOP_KEEP_SWIPED_V1 / NOSLOP_WARM_BACK_BUFFER_V1: a kept player keeps a back buffer to resync in. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeptLoadControlTest {

    // NOSLOP_WARM_BACK_BUFFER_V1: ExoPlayer reads the back buffer once, when the player is built as a
    // preload, so the answer can't depend on the player's role. Every role answers 60 s from the keyframe.
    @Test
    fun everyRoleReportsTheOnScreenBackBuffer() {
        var foreground = false
        var kept = false
        val control = AdaptiveTorLoadControl(isForeground = { foreground }, isKept = { kept })
        val player = PlayerId("kept-test")
        control.onPrepared(player)

        assertEquals("read at build, as a preload", 60_000_000L, control.getBackBufferDurationUs(player))
        assertTrue("from the keyframe, so a seek to where it is stays in the buffer", control.retainBackBufferFromKeyframe(player))

        kept = true
        assertEquals(60_000_000L, control.getBackBufferDurationUs(player))
        assertTrue(control.retainBackBufferFromKeyframe(player))

        foreground = true
        assertEquals("on screen", 60_000_000L, control.getBackBufferDurationUs(player))

        control.onStopped(player)
        control.onReleased(player)
    }

    @Test
    fun thePreloadOnlyConstructorStillWorks() {
        val control = AdaptiveTorLoadControl(isForeground = { false })
        val player = PlayerId("kept-test-2")
        control.onPrepared(player)
        assertEquals(60_000_000L, control.getBackBufferDurationUs(player))
        control.onReleased(player)
    }
}
