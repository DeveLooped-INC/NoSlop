package com.noslop.app.ui.react

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlipCameraAndroid
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.noslop.app.NoSlopApp
import com.noslop.app.debug.Logger
import com.noslop.app.feeds.MediaKind
import com.noslop.app.mesh.MediaCaptureManager
import com.noslop.app.ui.PreloadManager
import com.noslop.app.ui.components.ChunkedRangeDataSource
import com.noslop.app.ui.components.VideoSource
import com.noslop.app.ui.components.mediaClientFor
import com.noslop.app.ui.components.resolveSource
import com.noslop.app.ui.playableMediaUrl
import com.noslop.app.ui.theme.AccentGreen
import com.noslop.app.ui.theme.DestructiveRed
import com.noslop.app.ui.theme.PrimaryBlack
import com.noslop.app.ui.theme.SurfaceDark
import com.noslop.app.ui.theme.TextLight
import com.noslop.app.ui.theme.TextMuted
import com.noslop.app.util.LanguageManager
import com.noslop.app.util.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

private const val TAG = "REACT_VIDEO"

private enum class Step { LOADING, READY, COUNTDOWN, RECORDING, MAKING, UNUSABLE, FAILED }

/**
 * NOSLOP_REACT_VIDEO_V1: everything one reaction holds that isn't on screen: the original's player, what has been
 * loaded of it, and the notes taken while recording. Used on the main thread.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class ReactSession(private val context: Context) {
    val dir = File(context.externalCacheDir ?: context.cacheDir, "react_${UUID.randomUUID()}").apply { mkdirs() }
    private var cache: SimpleCache? = null

    init {
        // What an app that was killed left behind.
        val yesterday = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        dir.parentFile?.listFiles { f -> f.name.startsWith("react_") && f.lastModified() < yesterday }?.forEach { it.deleteRecursively() }
    }

    var player: ExoPlayer? = null
        private set
    var playedUrl = ""
        private set
    var mimeType: String? = null
        private set
    lateinit var dataSource: DataSource.Factory
        private set

    // Notes, with the clock's time; the recording's own start is known only as it goes.
    var startedAt = 0L
    val changes = mutableListOf<ReactTimeline.Change>()
    val places = mutableListOf<ReactTimeline.Place>()
    val stills = mutableListOf<File>()
    var camera: File? = null
    var originalMs = 0L
    var playedWidth = 0
    var playedHeight = 0

    /** Opens the original as its slide does: same address, same route, same local server for encrypted files. */
    suspend fun open(target: ReactTarget): ExoPlayer? {
        val soundOnly = target.kind == ReactRules.Kind.AUDIO
        val url = if (soundOnly) playableMediaUrl(target.url)
        else (resolveSource(target.url, context = context) as? VideoSource.Direct)?.url ?: return null
        val local = url.startsWith("file://") || url.contains("127.0.0.1") || url.contains("localhost")
        val upstream = DefaultDataSource.Factory(
            context, ChunkedRangeDataSource.Factory(OkHttpDataSource.Factory(mediaClientFor(url, target.url)))
        )
        // What plays from the internet is kept until the reaction is made, so that most of it isn't loaded twice.
        // Mesh media isn't: it is on the phone already, and encrypted there.
        dataSource = if (local) upstream else {
            val kept = cache ?: SimpleCache(File(dir, "original"), LeastRecentlyUsedCacheEvictor(MAX_KEPT_BYTES), StandaloneDatabaseProvider(context))
            cache = kept
            CacheDataSource.Factory().setCache(kept).setUpstreamDataSourceFactory(upstream).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        }
        playedUrl = url
        mimeType = if (soundOnly) null else MediaKind.streamMimeType(url)
        closePlayer()
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true
            )
            .build().apply {
                trackSelectionParameters = trackSelectionParameters.buildUpon().setMaxVideoSize(ReactCanvas.LONG_SIDE, 720).build()
                setMediaItem(MediaItem.Builder().setUri(url).setMimeType(mimeType).build())
                prepare()
            }.also { player = it }
    }

    fun clearNotes() {
        changes.clear()
        places.clear()
        stills.clear()
        startedAt = 0L
    }

    /** A recording's time is behind the clock by what the encoder still holds: the smallest difference is the start. */
    fun noteProgress(recordedMs: Long) {
        if (recordedMs <= 0) return
        val start = SystemClock.elapsedRealtime() - recordedMs
        startedAt = if (startedAt == 0L) start else minOf(startedAt, start)
    }

    fun closePlayer() {
        player?.let {
            it.videoFormat?.let { f -> playedWidth = f.width.coerceAtLeast(0); playedHeight = f.height.coerceAtLeast(0) }
            if (it.duration > 0) originalMs = it.duration
            it.release()
        }
        player = null
    }

    /** After whatever still reads from it has been told to stop (that too is posted to the main thread). */
    fun close() {
        closePlayer()
        Handler(Looper.getMainLooper()).post {
            val kept = cache
            val recorded = camera
            com.noslop.app.util.AppScopes.io.launch {
                delay(2_000)
                kept?.release()
                recorded?.delete()
                dir.deleteRecursively()
            }
        }
    }

    companion object {
        private const val MAX_KEPT_BYTES = 600L * 1024 * 1024
    }
}

/**
 * Records a reaction to [target]: the original fills the picture, the camera is a smaller one on it that can be
 * dragged anywhere, or sent to the other side with a tap. The original starts with the recording and can be paused
 * and resumed, with its button or a tap on it, while the recording goes on. The recording holds the camera only;
 * [ReactionRenderer] then puts the two together.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun ReactScreen(target: ReactTarget, onFinished: (FinishedReaction) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val session = remember { ReactSession(context.applicationContext) }
    // The phone's own microphone: a Bluetooth headset can't play in full quality while its microphone is in use.
    val capture = remember { MediaCaptureManager(context, phoneMicrophoneOnly = true, startWithFrontCamera = true) }
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    fun allowed() = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        .all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    var mayRecord by remember { mutableStateOf(allowed()) }
    var refused by remember { mutableStateOf(false) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        mayRecord = allowed()
        refused = !mayRecord
    }
    LaunchedEffect(Unit) {
        if (!mayRecord) askPermission.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    var step by remember { mutableStateOf(Step.LOADING) }
    var attempt by remember { mutableStateOf(0) }
    var soundOnly by remember { mutableStateOf(target.kind == ReactRules.Kind.AUDIO) }
    var canvas by remember { mutableStateOf(ReactCanvas.forOriginal(0, 0)) }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var picture by remember { mutableStateOf<TextureView?>(null) }
    var preview by remember { mutableStateOf<PreviewView?>(null) }
    var cover by remember { mutableStateOf<Bitmap?>(null) }
    var playing by remember { mutableStateOf(false) }
    var positionMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    var dragged by remember { mutableStateOf<Float?>(null) }
    var countdown by remember { mutableStateOf(0) }
    var recordedMs by remember { mutableStateOf(0L) }
    var progress by remember { mutableStateOf(0) }
    var place by remember { mutableStateOf(ReactTimeline.Place(0, 1f, 1f)) }

    /** The original's picture as it stands now, for the time it is paused. Returns its number. */
    fun keepStill(): Int {
        val now = if (soundOnly) null else picture?.takeIf { it.isAvailable && it.width > 0 }?.bitmap
        if (now == null && session.stills.isNotEmpty()) return session.stills.lastIndex
        val bitmap = now ?: cover ?: plainCover(null)
        val file = File(session.dir, "still_${UUID.randomUUID()}.jpg")
        session.stills += file
        // Small, and needed complete when the recording ends: written right here.
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return session.stills.lastIndex
    }

    fun noteChange(isPlaying: Boolean) {
        val at = player ?: return
        val still = if (isPlaying && session.stills.isNotEmpty()) session.stills.lastIndex else keepStill()
        session.changes += ReactTimeline.Change(SystemClock.elapsedRealtime(), isPlaying, at.currentPosition, still)
    }

    fun movePlace(x: Float, y: Float) {
        place = ReactTimeline.Place(SystemClock.elapsedRealtime(), x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
        if (step == Step.RECORDING) session.places += place
    }

    /** NOSLOP_REACT_TAP_V1: the play button and a tap on the original do the same. */
    fun toggleOriginal() {
        val original = player ?: return
        if (step != Step.READY && step != Step.RECORDING) return
        when (ReactRules.onTap(ended = original.playbackState == Player.STATE_ENDED, wantsToPlay = original.playWhenReady)) {
            ReactRules.Tap.PLAY_AGAIN -> {
                original.seekTo(0)
                original.play()
            }
            ReactRules.Tap.PAUSE -> original.pause()
            ReactRules.Tap.PLAY -> original.play()
        }
    }

    fun make() {
        val camera = session.camera ?: return
        step = Step.MAKING
        progress = 0
        scope.launch {
            try {
                session.closePlayer()
                player = null
                capture.stopCamera()
                // Players kept for a swipe back hold decoders that are needed now.
                PreloadManager.evictAll()
                val totalMs = withContext(Dispatchers.IO) { lengthOf(camera) }
                val start = if (session.startedAt > 0) session.startedAt else session.changes.firstOrNull()?.atMs ?: 0
                val parts = ReactTimeline.parts(session.changes.map { it.copy(atMs = it.atMs - start) }, totalMs, session.originalMs)
                if (parts.isEmpty()) throw IllegalStateException("The recording is empty")
                val finished = File(session.dir.parentFile, ReactRules.fileName(target.friendsOnly, System.currentTimeMillis()))
                ReactionRenderer.render(
                    context,
                    ReactionRenderer.Job(
                        camera = camera, originalUrl = session.playedUrl, originalMimeType = session.mimeType,
                        dataSource = session.dataSource, soundOnly = soundOnly,
                        playedWidth = session.playedWidth, playedHeight = session.playedHeight,
                        parts = parts, stills = session.stills.toList(),
                        places = session.places.map { it.copy(atMs = it.atMs - start) }, canvas = canvas,
                        quality = NoSlopApp.repository.mediaSettingsFlow.value.videoQuality, output = finished
                    )
                ) { progress = it }
                onFinished(FinishedReaction(finished, reactionText(target), target.friendsOnly))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.error(TAG, "The reaction could not be made: ${e.message}", e.stackTraceToString())
                step = Step.FAILED
            }
        }
    }

    fun startRecording() {
        val original = player ?: return
        if (!capture.canRecordVideo) {
            Logger.warn(TAG, "The camera is not ready")
            step = Step.READY
            return
        }
        session.clearNotes()
        session.places += place.copy(atMs = SystemClock.elapsedRealtime())
        recordedMs = 0
        step = Step.RECORDING
        noteChange(isPlaying = false)
        var begun = false
        capture.startVideoRecording(
            onProgress = { ms ->
                session.noteProgress(ms)
                recordedMs = ms
                if (!begun) {
                    begun = true
                    original.play()
                }
                if (ms >= ReactRules.MAX_MS && step == Step.RECORDING) capture.stopVideoRecording()
            }
        ) { file ->
            original.pause()
            if (file == null) {
                Logger.warn(TAG, "The camera gave no recording")
                step = if (step == Step.RECORDING) Step.READY else step
            } else {
                session.camera?.delete()
                session.camera = file
                make()
            }
        }
    }

    // The original: found, opened, and shown before anything is recorded.
    LaunchedEffect(attempt, mayRecord) {
        if (!mayRecord || step == Step.MAKING) return@LaunchedEffect
        step = Step.LOADING
        cover = if (target.kind == ReactRules.Kind.AUDIO) coverOf(context, target) else null
        val opened = try {
            session.open(target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.warn(TAG, "The original could not be opened: ${e.message}")
            null
        }
        if (opened == null) {
            step = Step.UNUSABLE
            return@LaunchedEffect
        }
        opened.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_READY || step != Step.LOADING) return
                if (opened.isCurrentMediaItemLive) {
                    step = Step.UNUSABLE
                    return
                }
                durationMs = opened.duration.coerceAtLeast(0)
                val hasPicture = opened.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
                if (!hasPicture && !soundOnly) {
                    soundOnly = true
                    scope.launch { cover = coverOf(context, target) }
                }
                if (!hasPicture || opened.videoSize.width > 0) step = Step.READY
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width <= 0 || size.height <= 0 || soundOnly || step == Step.RECORDING) return
                canvas = ReactCanvas.forOriginal((size.width * size.pixelWidthHeightRatio).roundToInt(), size.height)
                if (step == Step.LOADING && opened.playbackState == Player.STATE_READY) step = Step.READY
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (step == Step.RECORDING) noteChange(isPlaying)
            }

            override fun onPlayerError(error: PlaybackException) {
                Logger.warn(TAG, "The original stopped: ${error.errorCodeName}")
                // While recording it simply stands still from here on.
                if (step == Step.LOADING || step == Step.READY) step = Step.UNUSABLE
            }
        })
        player = opened
    }

    LaunchedEffect(player, step) {
        while (player != null && (step == Step.READY || step == Step.RECORDING)) {
            positionMs = player?.currentPosition ?: 0
            delay(250)
        }
    }

    LaunchedEffect(countdown) {
        if (countdown > 0) {
            delay(1000)
            countdown -= 1
            if (countdown == 0 && step == Step.COUNTDOWN) startRecording()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            // The camera stops with the app: end the recording properly while it still can be.
            if (event == Lifecycle.Event.ON_PAUSE) {
                if (step == Step.RECORDING) capture.stopVideoRecording()
                if (step == Step.COUNTDOWN) {
                    countdown = 0
                    step = Step.READY
                }
                player?.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        onDispose {
            capture.release()
            session.close()
        }
    }

    val busy = step == Step.RECORDING || step == Step.COUNTDOWN || step == Step.MAKING
    Dialog(
        onDismissRequest = { if (!busy) onClose() },
        // NOSLOP_REACT_FITS_SCREEN_V1: with decorFitsSystemWindows left on, Compose makes the content as tall as the whole
        // display and Android puts the window between the system bars: the bottom, with the buttons, was cut off, and
        // no inset said so. Off, the window is the display and the padding below keeps everything clear of the bars.
        properties = DialogProperties(
            dismissOnClickOutside = false, dismissOnBackPress = !busy, usePlatformDefaultWidth = false, decorFitsSystemWindows = false
        )
    ) {
        // Back must not throw a recording away.
        BackHandler(enabled = busy) { Logger.debug(TAG, "Back ignored while recording or making the video") }
        val view = LocalView.current
        DisposableEffect(view) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
        Column(
            modifier = Modifier.fillMaxSize().background(PrimaryBlack).safeDrawingPadding().padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(target.title, color = TextLight, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f))
                if (step == Step.RECORDING) {
                    Text("● " + clock(recordedMs) + " / " + clock(ReactRules.MAX_MS), color = DestructiveRed, fontWeight = FontWeight.Bold)
                } else if (!busy) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close".tr, tint = TextLight) }
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    !mayRecord -> Message(if (refused) "Camera and microphone are needed to record a reaction.".tr else "")
                    step == Step.UNUSABLE -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Message("This can't be used for a reaction.".tr)
                        TextButton(onClick = { attempt++ }) { Text("Retry".tr, color = AccentGreen) }
                    }
                    step == Step.FAILED -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Message("The reaction video could not be made.".tr)
                        Button(onClick = { make() }, colors = ButtonDefaults.buttonColors(containerColor = AccentGreen, contentColor = PrimaryBlack)) { Text("Retry".tr) }
                    }
                    step == Step.MAKING -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Message("Making your reaction video... {progress}%".tr.replace("{progress}", progress.toString()))
                        Spacer(modifier = Modifier.height(16.dp))
                        LinearProgressIndicator(progress = { progress / 100f }, color = AccentGreen)
                        Spacer(modifier = Modifier.height(16.dp))
                        TextButton(onClick = onClose) { Text("Cancel".tr, color = TextMuted) }
                    }
                    else -> {
                        // Drawn to the finished video's proportions: what is seen here is what comes out.
                        BoxWithConstraints(
                            modifier = Modifier
                                .aspectRatio(canvas.width.toFloat() / canvas.height, matchHeightConstraintsFirst = canvas.height > canvas.width)
                                .background(Color.Black)
                                .clipToBounds(),
                            contentAlignment = Alignment.Center
                        ) {
                            val scale = constraints.maxWidth.toFloat() / canvas.width
                            val density = LocalDensity.current
                            val sound = cover
                            if (soundOnly) {
                                if (sound != null) AndroidView(
                                    factory = { android.widget.ImageView(it).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER } },
                                    update = { it.setImageBitmap(sound) }, modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                val size = player?.videoSize
                                val ratio = if (size != null && size.width > 0 && size.height > 0) size.width * size.pixelWidthHeightRatio / size.height
                                else canvas.width.toFloat() / canvas.height
                                AndroidView(
                                    factory = { ctx -> TextureView(ctx).also { picture = it } },
                                    update = { shown ->
                                        // Once for each player: setting it again would restart the picture.
                                        if (shown.tag !== player) {
                                            shown.tag = player
                                            player?.setVideoTextureView(shown)
                                        }
                                    },
                                    modifier = Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = ratio < canvas.width.toFloat() / canvas.height)
                                )
                            }
                            // Over the original and under the camera's picture, whose own taps and drags don't reach it.
                            Box(
                                modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { toggleOriginal() } },
                                contentAlignment = Alignment.Center
                            ) {
                                if (!playing && (step == Step.READY || step == Step.RECORDING)) {
                                    // The button below says it to a screen reader.
                                    Icon(
                                        Icons.Default.PlayArrow, contentDescription = null, tint = Color.White.copy(alpha = 0.8f),
                                        modifier = Modifier.size(56.dp).background(Color.Black.copy(alpha = 0.4f), CircleShape)
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .offset { IntOffset((canvas.leftOf(place.x) * scale).roundToInt(), (canvas.topOf(place.y) * scale).roundToInt()) }
                                    .size(with(density) { (canvas.cameraWidth * scale).toDp() }, with(density) { (canvas.cameraHeight * scale).toDp() })
                                    .clipToBounds()
                                    .pointerInput(canvas, scale) {
                                        detectDragGestures { change, drag ->
                                            change.consume()
                                            val (dx, dy) = canvas.placeShift(drag.x / scale, drag.y / scale)
                                            movePlace(place.x + dx, place.y + dy)
                                        }
                                    }
                                    .pointerInput(Unit) { detectTapGestures { movePlace(if (place.x < 0.5f) 1f else 0f, place.y) } }
                            ) {
                                AndroidView(
                                    factory = { ctx ->
                                        PreviewView(ctx).apply {
                                            // A texture: it moves with the box and lies over the original.
                                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                            scaleType = PreviewView.ScaleType.FILL_CENTER
                                            capture.startCamera(lifecycleOwner, this) {}
                                        }.also { preview = it }
                                    },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            if (step == Step.LOADING) CircularProgressIndicator(color = AccentGreen)
                            if (countdown > 0) Text(countdown.toString(), color = Color.White, fontSize = 96.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            val original = player
            if (mayRecord && (step == Step.LOADING || step == Step.READY || step == Step.COUNTDOWN || step == Step.RECORDING)) {
                if (step == Step.LOADING) Hint("Loading the original...".tr)
                if (step == Step.READY) {
                    // Where the original starts.
                    if (original != null && durationMs > 0) {
                        Slider(
                            value = (dragged ?: positionMs.toFloat()).coerceIn(0f, durationMs.toFloat()),
                            onValueChange = { dragged = it },
                            onValueChangeFinished = {
                                dragged?.let { positionMs = it.toLong(); original.seekTo(it.toLong()) }
                                dragged = null
                            },
                            valueRange = 0f..durationMs.toFloat(),
                            colors = SliderDefaults.colors(thumbColor = AccentGreen, activeTrackColor = AccentGreen)
                        )
                        Hint(clock(dragged?.toLong() ?: positionMs) + " / " + clock(durationMs))
                    }
                    if (ReactRules.hasRoomForHints(LocalConfiguration.current.screenHeightDp)) {
                        Hint("Drag your picture anywhere. A tap moves it to the other side.".tr)
                        Hint("Tap the original to pause or resume it.".tr)
                    }
                    if (!remember { hasHeadphones(context) }) Hint("Use headphones, or your microphone records the original too.".tr)
                }
                Row(
                    modifier = Modifier.padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    val shown = Modifier.size(64.dp)
                    if (step == Step.READY || step == Step.RECORDING) {
                        IconButton(
                            onClick = { toggleOriginal() },
                            modifier = shown.background(SurfaceDark, CircleShape)
                        ) {
                            Icon(
                                if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (playing) "Pause original".tr else "Play original".tr, tint = AccentGreen
                            )
                        }
                    }
                    if (step == Step.READY) {
                        IconButton(
                            onClick = {
                                original?.pause()
                                // Previewed to its end, it would stand there for the whole recording.
                                if (original?.playbackState == Player.STATE_ENDED) original.seekTo(0)
                                step = Step.COUNTDOWN
                                countdown = 3
                            },
                            modifier = shown.background(DestructiveRed, CircleShape)
                        ) { Icon(Icons.Default.Videocam, contentDescription = "Record Video".tr, tint = Color.White) }
                        IconButton(
                            onClick = { preview?.let { capture.flipCamera(lifecycleOwner, it) {} } },
                            modifier = shown.background(SurfaceDark, CircleShape)
                        ) { Icon(Icons.Default.FlipCameraAndroid, contentDescription = "Flip".tr, tint = TextLight) }
                    }
                    if (step == Step.RECORDING) {
                        IconButton(onClick = { capture.stopVideoRecording() }, modifier = shown.background(Color.White, CircleShape)) {
                            Icon(Icons.Default.Stop, contentDescription = "Stop Recording".tr, tint = DestructiveRed)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) = Text(text, color = TextLight, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))

@Composable
private fun Hint(text: String) = Text(text, color = TextMuted, fontSize = 12.sp, textAlign = TextAlign.Center)

private fun clock(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
}

private fun reactionText(target: ReactTarget): String =
    LanguageManager.translate("Reaction to: {title}").replace("{title}", target.title) + (target.link?.let { "\n$it" } ?: "")

private fun lengthOf(video: File): Long {
    val reader = MediaMetadataRetriever()
    return try {
        reader.setDataSource(video.absolutePath)
        reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
    } finally {
        reader.release()
    }
}

private fun hasHeadphones(context: Context): Boolean {
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val headphones = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID
    )
    return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in headphones }
}

/** What is shown for sound: its picture on black, through the app's own image loader (and so its route). */
private suspend fun coverOf(context: Context, target: ReactTarget): Bitmap = withContext(Dispatchers.IO) {
    val picture = try {
        val embedded = target.thumbnailB64?.let { android.util.Base64.decode(it, android.util.Base64.DEFAULT) }
        when {
            target.thumbnailUrl != null -> {
                val request = coil.request.ImageRequest.Builder(context).data(target.thumbnailUrl).allowHardware(false).size(ReactCanvas.LONG_SIDE).build()
                (coil.Coil.imageLoader(context).execute(request).drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            }
            embedded != null -> android.graphics.BitmapFactory.decodeByteArray(embedded, 0, embedded.size)
            else -> null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.debug(TAG, "No picture for the sound: ${e.message}")
        null
    }
    plainCover(picture)
}

private fun plainCover(picture: Bitmap?): Bitmap {
    val size = ReactCanvas.forOriginal(0, 0)
    val cover = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(cover)
    canvas.drawColor(AndroidColor.rgb(12, 12, 12))
    if (picture != null) {
        val scale = minOf(size.width.toFloat() / picture.width, size.height.toFloat() / picture.height)
        val left = (size.width - picture.width * scale) / 2
        val top = (size.height - picture.height * scale) / 2
        canvas.drawBitmap(picture, null, RectF(left, top, left + picture.width * scale, top + picture.height * scale), Paint(Paint.FILTER_BITMAP_FLAG))
    } else {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.rgb(0, 200, 110); textSize = size.height * 0.4f; textAlign = Paint.Align.CENTER }
        canvas.drawText("♪", size.width / 2f, size.height * 0.62f, paint)
    }
    return cover
}
