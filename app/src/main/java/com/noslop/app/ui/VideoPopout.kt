package com.noslop.app.ui

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.util.Rational
import android.view.TextureView
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import com.noslop.app.NoSlopApp
import com.noslop.app.debug.Logger
import com.noslop.app.util.LanguageManager

/**
 * NOSLOP_VIDEO_POPOUT_V1: Android's picture-in-picture for the video playing in the feed. Leaving the app
 * (home, or the recent apps) shrinks it to a small window over the other apps, which shows only the video,
 * with a play/pause button. It needs no permission. Settings > Content > Popout Player, on by default.
 *
 * Android 12+ opens the window itself (auto-enter); Android 8 to 11 are asked to in [onUserLeaveHint].
 */
object VideoPopout {
    private const val TAG = "VIDEO_POPOUT"
    private const val ACTION_TOGGLE = "com.noslop.app.action.POPOUT_TOGGLE"

    /** The video on screen in the feed. [setPaused] pauses and resumes it as a tap on the slide does. */
    class Playing(
        val player: Player,
        val width: Int,
        val height: Int,
        val paused: Boolean,
        val bounds: () -> Rect?,
        val setPaused: (Boolean) -> Unit
    )

    var playing by mutableStateOf<Playing?>(null)
        private set

    /** The feed is the page being shown: a video that only goes on playing behind another tab stays out. */
    var feedOnScreen by mutableStateOf(false)

    var inPopout by mutableStateOf(false)
        private set

    private var ownActivityAt = 0L

    fun show(video: Playing) { playing = video }

    /** [player] left the screen. Another slide's video may have taken over already. */
    fun gone(player: Player) { if (playing?.player === player) playing = null }

    /** Whether [player]'s picture is in the small window now, and so not on its slide. */
    fun holds(player: Player?): Boolean = inPopout && player != null && playing?.player === player

    fun isSupported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    /** Leaving the app now should open the window. */
    internal fun wanted(enabled: Boolean, feedOnScreen: Boolean, hasVideo: Boolean, paused: Boolean): Boolean =
        enabled && feedOnScreen && hasVideo && !paused

    private fun wantedNow(): Boolean =
        wanted(NoSlopApp.repository.mediaSettingsFlow.value.popoutVideo, feedOnScreen, playing != null, playing?.paused == true)

    /** The window's shape. Android refuses anything beyond 2.39:1 either way; 16:9 until the size is known. */
    internal fun shape(width: Int, height: Int): Pair<Int, Int> = when {
        width <= 0 || height <= 0 -> 16 to 9
        width * 100L > height * 239L -> 239 to 100
        height * 100L > width * 239L -> 100 to 239
        else -> width to height
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun params(context: Context): PictureInPictureParams {
        val video = playing
        val (w, h) = shape(video?.width ?: 0, video?.height ?: 0)
        val paused = video?.paused == true
        val label = LanguageManager.translate(if (paused) "Play" else "Pause")
        val icon = if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
        val toggle = PendingIntent.getBroadcast(
            context, 0, Intent(ACTION_TOGGLE).setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(w, h))
            .setActions(listOf(RemoteAction(Icon.createWithResource(context, icon), label, label, toggle)))
        if (!inPopout) video?.bounds?.invoke()?.let { builder.setSourceRectHint(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(wantedNow()).setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    /** Our own file picker, share sheet or browser is opening: that isn't leaving the video. */
    fun onOwnActivityStarting() { ownActivityAt = SystemClock.elapsedRealtime() }

    fun onUserLeaveHint(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
        if (!isSupported(activity) || !wantedNow() || SystemClock.elapsedRealtime() - ownActivityAt < 1_000L) return
        try {
            activity.enterPictureInPictureMode(params(activity))
        } catch (e: IllegalStateException) {
            Logger.warn(TAG, "The small window could not be opened: ${e.message}")
        }
    }

    /** [appVisible] is false when the window was closed with its X: the video must not go on unseen. */
    fun onModeChanged(inWindow: Boolean, appVisible: Boolean) {
        inPopout = inWindow
        Logger.info(TAG, if (inWindow) "Popped out" else if (appVisible) "Back in the app" else "Closed")
        if (!inWindow && !appVisible) playing?.setPaused?.invoke(true)
    }

    /**
     * The size the app is laid out at. While the small window is open that is the size it had before: laid
     * out in a window hardly taller than its own bars, the feed has no height left, runs many slides ahead
     * and counts them all as swiped away. The old size stays until the window has grown again, as leaving
     * the small window can be reported before the new size arrives.
     */
    internal class KeptSize {
        private var full: Pair<Int, Int>? = null
        private var small: Pair<Int, Int>? = null

        fun of(width: Int, height: Int, inWindow: Boolean): Pair<Int, Int> {
            val now = width to height
            val before = full
            if (before != null) {
                if (inWindow) {
                    small = now
                    return before
                }
                small?.let { if (width <= it.first && height <= it.second) return before }
            }
            if (!inWindow) {
                full = now
                small = null
            }
            return now
        }
    }

    /** Around the whole app: it keeps its size, orientation and place in the feed under the small window. */
    @Composable
    fun KeepsItsSize(activity: Activity, content: @Composable () -> Unit) {
        val current = LocalConfiguration.current
        val before = remember { mutableStateOf(current) }
        // Android's own answer is there before the resize; ours follows with the callback.
        val inWindow = inPopout || activity.isInPictureInPictureMode
        SideEffect { if (!inWindow) before.value = current }
        val size = remember { KeptSize() }
        CompositionLocalProvider(LocalConfiguration provides if (inWindow) before.value else current) {
            Box(
                Modifier.layout { measurable, constraints ->
                    val given = constraints.maxWidth to constraints.maxHeight
                    val kept = size.of(given.first, given.second, inPopout || activity.isInPictureInPictureMode)
                    val placeable = measurable.measure(if (kept == given) constraints else Constraints.fixed(kept.first, kept.second))
                    layout(minOf(placeable.width, given.first), minOf(placeable.height, given.second)) { placeable.place(0, 0) }
                },
                propagateMinConstraints = true
            ) { content() }
        }
    }

    /** Placed last in the main screen: keeps Android informed, and covers the app with the video in the window. */
    @Composable
    fun Host(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !isSupported(activity)) return
        val settings by NoSlopApp.repository.mediaSettingsFlow.collectAsState()
        val video = playing
        LaunchedEffect(settings.popoutVideo, video, feedOnScreen, inPopout) {
            try {
                activity.setPictureInPictureParams(params(activity))
            } catch (e: IllegalStateException) {
                Logger.warn(TAG, "Picture-in-picture is not available: ${e.message}")
            }
        }
        if (!inPopout) return

        DisposableEffect(Unit) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    playing?.let { it.setPaused(!it.paused) }
                }
            }
            ContextCompat.registerReceiver(activity, receiver, IntentFilter(ACTION_TOGGLE), ContextCompat.RECEIVER_NOT_EXPORTED)
            onDispose { activity.unregisterReceiver(receiver) }
        }

        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            val player = video?.player ?: return@BoxWithConstraints
            val ratio = if (video.width > 0 && video.height > 0) video.width.toFloat() / video.height else 16f / 9f
            Box(Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = maxWidth / maxHeight > ratio)) {
                // A texture, not a surface: the slide's own surface is still below, and two would overlap.
                key(player) {
                    AndroidView(
                        factory = { ctx -> TextureView(ctx).also { player.setVideoTextureView(it) } },
                        onRelease = { player.clearVideoTextureView(it) },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}
