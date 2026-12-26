package com.noslop.app.ui.react

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.Clock
import androidx.media3.common.util.Size
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.noslop.app.debug.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * NOSLOP_REACT_VIDEO_V1: makes the finished reaction. The camera's recording and the original are two layers of a
 * Media3 composition: the camera on top, moving where the user moved it, and the original below, laid out by
 * [ReactTimeline.parts] with a still picture and silence where it was paused.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object ReactionRenderer {
    private const val TAG = "REACT_VIDEO"
    private const val STILL_FRAME_RATE = 30

    /** The original is a little quieter than it plays, so that the voice over it can be heard. */
    private const val ORIGINAL_VOLUME = 0.7f

    /** A stream over Tor can pause for long; Media3 gives up after 10 s without this. */
    private const val PATIENCE_MS = 180_000L

    class Job(
        val camera: File,
        /** The original as it was played, with the source that can read it. */
        val originalUrl: String,
        val originalMimeType: String?,
        val dataSource: DataSource.Factory,
        val soundOnly: Boolean,
        /** The rendition that was played, so that the one already loaded is used again; 0 if unknown. */
        val playedWidth: Int,
        val playedHeight: Int,
        val parts: List<ReactTimeline.Part>,
        val stills: List<File>,
        val places: List<ReactTimeline.Place>,
        val canvas: ReactCanvas,
        val quality: String,
        val output: File
    )

    /** Bits per second of the finished picture. */
    internal fun bitrateFor(quality: String): Int = when (quality) {
        "low" -> 1_300_000
        "medium" -> 2_800_000
        else -> 5_000_000
    }

    /** Throws when it can't be made. [onProgress] gets 0 to 100. Cancelling the caller stops the work. */
    suspend fun render(context: Context, job: Job, onProgress: (Int) -> Unit): File = withContext(Dispatchers.Main) {
        val finished = CompletableDeferred<Unit>()
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setAssetLoaderFactory(assetLoaders(context, job))
            .setEncoderFactory(
                DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrateFor(job.quality)).build())
                    .build()
            )
            .setMaxDelayBetweenMuxerSamplesMs(PATIENCE_MS)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finished.complete(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    finished.completeExceptionally(exportException)
                }
            })
            .build()
        val startedAt = System.currentTimeMillis()
        Logger.info(TAG, "Making a reaction of ${job.parts.sumOf { it.durationMs }}ms: ${job.parts.size} parts, ${job.canvas.width}x${job.canvas.height}")
        try {
            transformer.start(composition(job), job.output.absolutePath)
            val holder = ProgressHolder()
            while (!finished.isCompleted) {
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                delay(300)
            }
            finished.await()
            Logger.info(TAG, "Reaction made in ${System.currentTimeMillis() - startedAt}ms, ${job.output.length() / 1024}KB")
            job.output
        } catch (e: Exception) {
            // Also when the user leaves. The transformer belongs to the main thread; after an error of its own this does nothing.
            Handler(Looper.getMainLooper()).post { transformer.cancel(); job.output.delete() }
            throw e
        }
    }

    private fun composition(job: Job): Composition {
        val canvas = job.canvas
        val camera = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(job.camera)))
            .setEffects(picture(Presentation.createForWidthAndHeight(canvas.cameraWidth, canvas.cameraHeight, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)))
            .build()
        // Media3 draws the first sequence on top, and the finished video has its frames.
        val sequences = mutableListOf(
            EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO)).addItem(camera).build()
        )
        if (job.soundOnly) {
            val total = job.parts.sumOf { it.durationMs }
            sequences += EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItem(still(job, 0, total)).build()
            val sound = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
            for (part in job.parts) {
                if (part.fromMs == null) sound.addGap(part.durationMs * 1000) else sound.addItem(played(job, part))
            }
            if (job.parts.any { it.fromMs != null }) sequences += sound.build()
        } else {
            val original = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO))
            for (part in job.parts) {
                original.addItem(if (part.fromMs == null) still(job, part.still, part.durationMs) else played(job, part))
            }
            sequences += original.build()
        }
        return Composition.Builder(sequences)
            .setVideoCompositorSettings(layout(job))
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
    }

    private fun layout(job: Job) = object : VideoCompositorSettings {
        override fun getOutputSize(inputSizes: List<Size>): Size = Size(job.canvas.width, job.canvas.height)

        override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
            val settings = StaticOverlaySettings.Builder()
            if (inputId == 0) {
                val (x, y) = job.canvas.middleOf(ReactTimeline.placeAt(job.places, presentationTimeUs / 1000))
                settings.setBackgroundFrameAnchor(x, y)
            }
            return settings.build()
        }
    }

    private fun wholeCanvas(job: Job) =
        Presentation.createForWidthAndHeight(job.canvas.width, job.canvas.height, Presentation.LAYOUT_SCALE_TO_FIT)

    private fun picture(presentation: Presentation) = Effects(emptyList<AudioProcessor>(), listOf<Effect>(presentation))

    private fun still(job: Job, index: Int, durationMs: Long): EditedMediaItem {
        val file = job.stills[index.coerceIn(job.stills.indices)]
        val item = MediaItem.Builder().setUri(Uri.fromFile(file)).setMimeType(MimeTypes.IMAGE_JPEG).setImageDurationMs(durationMs).build()
        return EditedMediaItem.Builder(item)
            .setDurationUs(durationMs * 1000)
            .setFrameRate(STILL_FRAME_RATE)
            .setEffects(picture(wholeCanvas(job)))
            .build()
    }

    private fun played(job: Job, part: ReactTimeline.Part): EditedMediaItem {
        val from = part.fromMs ?: 0
        val item = MediaItem.Builder()
            .setUri(job.originalUrl)
            .setMimeType(job.originalMimeType)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(from).setEndPositionMs(from + part.durationMs).build()
            )
            .build()
        val quieter = ChannelMixingAudioProcessor()
        for (channels in 1..2) quieter.putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(channels, channels).scaleBy(ORIGINAL_VOLUME))
        for (channels in 3..6) quieter.putChannelMixingMatrix(ChannelMixingMatrix.createForConstantPower(channels, 2).scaleBy(ORIGINAL_VOLUME))
        val effects = Effects(listOf<AudioProcessor>(quieter), if (job.soundOnly) emptyList<Effect>() else listOf<Effect>(wholeCanvas(job)))
        return EditedMediaItem.Builder(item).setRemoveVideo(job.soundOnly).setEffects(effects).build()
    }

    private fun assetLoaders(context: Context, job: Job) = DefaultAssetLoaderFactory(
        context,
        DefaultDecoderFactory.Builder(context).setEnableDecoderFallback(true).build(),
        Clock.DEFAULT,
        DefaultMediaSourceFactory(job.dataSource),
        DataSourceBitmapLoader.Builder(context).setMaximumOutputDimension(2048).build(),
        TrackSelector.Factory { ctx ->
            DefaultTrackSelector(ctx).apply {
                val wanted = buildUponParameters().setForceHighestSupportedBitrate(true).setConstrainAudioChannelCountToDeviceCapabilities(false)
                if (job.playedWidth > 0 && job.playedHeight > 0) wanted.setMaxVideoSize(job.playedWidth, job.playedHeight)
                else wanted.setMaxVideoSize(ReactCanvas.LONG_SIDE, 720)
                setParameters(wanted.build())
            }
        }
    )
}
