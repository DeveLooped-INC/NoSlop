package com.noslop.app.mesh

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.video.VideoCapture
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.noslop.app.debug.Logger
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Handles real photo, video, and audio capture.
 */
class MediaCaptureManager(
    private val context: Context,
    /** NOSLOP_REACT_VIDEO_V1: for a recording during which the headset has to go on playing. */
    private val phoneMicrophoneOnly: Boolean = false,
    startWithFrontCamera: Boolean = false
) {

    private val TAG = "MEDIA_CAPTURE"
    private var cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null

    // NOSLOP_BLUETOOTH_MIC_V1
    private val bluetoothMic = BluetoothMic(context)
    private var followsBluetoothMic = false

    /**
     * Start the camera for preview and preparation.
     */
    fun startCamera(
        lifecycleOwner: LifecycleOwner,
        previewView: androidx.camera.view.PreviewView,
        onReady: () -> Unit
    ) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            val cameraProvider: ProcessCameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            imageCapture = ImageCapture.Builder().build()
            
            val recorderBuilder = Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.HD))
            val mediaSettings = com.noslop.app.NoSlopApp.repository.mediaSettingsFlow.value
            RecordingSound.apply(recorderBuilder, mediaSettings.recordingSoundQuality)
            followsBluetoothMic = !phoneMicrophoneOnly && mediaSettings.useBluetoothMic &&
                bluetoothMic.isConnected() && BluetoothMic.recordFromChosenMic(recorderBuilder)
            val recorder = recorderBuilder.build()
            videoCapture = VideoCapture.withOutput(recorder)

            val cameraSelector = if (isFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner, cameraSelector, preview, imageCapture, videoCapture
                )
                Logger.info(TAG, "Camera started successfully. Front camera: $isFrontCamera")
                onReady()
            } catch (exc: Exception) {
                Logger.error(TAG, "Use case binding failed", exc.message)
            }

        }, ContextCompat.getMainExecutor(context))
    }
    
    var isFrontCamera = startWithFrontCamera
        private set

    fun flipCamera(
        lifecycleOwner: LifecycleOwner,
        previewView: androidx.camera.view.PreviewView,
        onReady: () -> Unit
    ) {
        isFrontCamera = !isFrontCamera
        Logger.debug(TAG, "Flipping camera. Now front camera: $isFrontCamera")
        startCamera(lifecycleOwner, previewView, onReady)
    }

    /**
     * Capture a real photo.
     */
    fun takePhoto(onPhotoCaptured: (File?) -> Unit) {
        val imageCapture = imageCapture ?: return

        val photoFile = File(
            context.getExternalFilesDir(Environment.DIRECTORY_PICTURES),
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(System.currentTimeMillis()) + ".jpg"
        )

        val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()

        imageCapture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    Logger.error(TAG, "Photo capture failed: ${exc.message}")
                    onPhotoCaptured(null)
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    Logger.info(TAG, "Photo saved: ${photoFile.absolutePath}")
                    onPhotoCaptured(photoFile)
                }
            }
        )
    }

    /** Called when the countdown to a recording starts: a Bluetooth headset needs that time to open its microphone. */
    fun prepareMicrophone() {
        val mayRecord = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (followsBluetoothMic && mayRecord) bluetoothMic.start()
    }

    /** The camera is running and set up for video. */
    val canRecordVideo: Boolean get() = videoCapture != null

    /**
     * Start recording a real video. [onProgress] is told how much has been recorded, from 0 at the start on.
     */
    @SuppressLint("MissingPermission")
    fun startVideoRecording(onProgress: (Long) -> Unit = {}, onVideoCaptured: (File?) -> Unit) {
        val videoCapture = videoCapture ?: return

        val videoFile = File(
            context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(System.currentTimeMillis()) + ".mp4"
        )

        val outputOptions = FileOutputOptions.Builder(videoFile).build()

        var pendingRecording = videoCapture.output.prepareRecording(context, outputOptions)
        
        try {
            pendingRecording = pendingRecording.withAudioEnabled()
            Logger.info(TAG, "Audio explicitly enabled for video recording")
        } catch (e: SecurityException) {
            Logger.warn(TAG, "RECORD_AUDIO permission missing, recording video silently")
        } catch (e: Exception) {
            Logger.error(TAG, "Failed to enable audio: ${e.message}")
        }

        recording = pendingRecording.start(ContextCompat.getMainExecutor(context)) { recordEvent ->
                when (recordEvent) {
                    is VideoRecordEvent.Start -> onProgress(0)
                    is VideoRecordEvent.Status -> onProgress(recordEvent.recordingStats.recordedDurationNanos / 1_000_000)
                    is VideoRecordEvent.Finalize -> {
                        bluetoothMic.stop()
                        if (!recordEvent.hasError()) {
                            Logger.info(TAG, "Video saved: ${videoFile.absolutePath}")
                            onVideoCaptured(videoFile)
                        } else {
                            recording?.close()
                            recording = null
                            Logger.error(TAG, "Video recording error: ${recordEvent.error}")
                            onVideoCaptured(null)
                        }
                    }
                }
            }
    }

    /**
     * Stop video recording.
     */
    fun stopVideoRecording() {
        recording?.stop()
        recording = null
    }



    fun stopCamera() {
        if (recording == null) bluetoothMic.stop() // closed during the countdown; a recording closes it when it ends
        try {
            val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
            cameraProviderFuture.addListener({
                try {
                    val cameraProvider = cameraProviderFuture.get()
                    cameraProvider.unbindAll()
                    Logger.info(TAG, "Camera stopped and unbound")
                } catch (e: Exception) {
                    Logger.error(TAG, "Failed to unbind camera: ${e.message}")
                }
            }, ContextCompat.getMainExecutor(context))
        } catch (e: Exception) {
            Logger.error(TAG, "Failed to stop camera: ${e.message}")
        }
    }

    fun release() {
        stopCamera()
        cameraExecutor.shutdown()
    }
}
