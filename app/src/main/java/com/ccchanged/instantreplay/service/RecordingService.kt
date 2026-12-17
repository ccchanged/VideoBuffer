package com.ccchanged.instantreplay.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import com.ccchanged.instantreplay.App
import com.ccchanged.instantreplay.MainActivity
import com.ccchanged.instantreplay.R
import com.ccchanged.instantreplay.bridge.NativeBridge
import com.ccchanged.instantreplay.recording.AudioRecorder
import com.ccchanged.instantreplay.recording.DisplayResolution
import com.ccchanged.instantreplay.recording.ReplayExporter
import com.ccchanged.instantreplay.recording.ResolutionPreset
import com.ccchanged.instantreplay.recording.ScreenRecorder
import com.ccchanged.instantreplay.recording.StorageGuard
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Foreground service that maintains the screen recording and internal audio session.
 *
 * Holds the MediaProjection, manages ScreenRecorder and AudioRecorder, monitors
 * display/orientation changes so capture dimensions and buffer segments stay
 * consistent, and keeps the process alive while recording in the background.
 */
class RecordingService : Service() {

    companion object {
        private const val TAG = "RecordingService"
        private const val RECONFIGURE_DEBOUNCE_MS = 150L

        const val ACTION_START = "com.ccchanged.instantreplay.START"
        const val ACTION_STOP = "com.ccchanged.instantreplay.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_RESOLUTION_PRESET = "resolution_preset"
        const val EXTRA_FPS = "fps"
        const val EXTRA_BITRATE = "bitrate"
        const val EXTRA_MAX_DURATION = "max_duration"
        const val EXTRA_INTERNAL_AUDIO = "internal_audio"
    }

    inner class LocalBinder : Binder() {
        val service: RecordingService get() = this@RecordingService
    }

    private val binder = LocalBinder()
    private val pipelineLock = Any()
    private val lifecycleExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "RecordingLifecycle")
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private var projection: MediaProjection? = null
    private var recorder: ScreenRecorder? = null
    private var audioRecorder: AudioRecorder? = null
    private var displayManager: DisplayManager? = null
    private var displayListenerRegistered = false

    @Volatile
    private var isRecording = false

    @Volatile
    private var isDestroyed = false

    @Volatile
    var isExporting = false
        private set

    // Active recording configuration and resolved dimensions for the current orientation.
    private var activePreset: ResolutionPreset = ResolutionPreset.DEFAULT
    private var recordWidth = 0
    private var recordHeight = 0
    private var recordFps = 30
    private var recordBitrate = 8_000_000
    private var maxDurationSec = 60
    private var recordInternalAudio = false

    @Volatile
    var currentWidth: Int = 0
        private set

    @Volatile
    var currentHeight: Int = 0
        private set

    /** Callbacks to notify the activity of state and dimension changes. */
    var onStateChanged: ((Boolean) -> Unit)? = null
    var onRecordingError: ((String) -> Unit)? = null
    var onExportStateChanged: ((Boolean, String?) -> Unit)? = null
    var onDimensionsChanged: ((Int, Int) -> Unit)? = null

    private val reconfigureRunnable = Runnable {
        if (isRecording && !isDestroyed) {
            lifecycleExecutor.execute {
                reconfigureIfNeeded()
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                scheduleReconfigureForDisplayChange()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val resultData: Intent? = intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                val presetShortEdge = intent.getIntExtra(
                    EXTRA_RESOLUTION_PRESET,
                    ResolutionPreset.DEFAULT.shortEdgePx,
                )
                val preset = ResolutionPreset.fromShortEdge(presetShortEdge)
                val fps = intent.getIntExtra(EXTRA_FPS, 30)
                val bitrate = intent.getIntExtra(EXTRA_BITRATE, 8_000_000)
                val maxDuration = intent.getIntExtra(EXTRA_MAX_DURATION, 60)
                val internalAudio = intent.getBooleanExtra(EXTRA_INTERNAL_AUDIO, false)

                startForeground(App.NOTIFICATION_ID, createNotification())
                lifecycleExecutor.execute {
                    startRecording(
                        resultCode = resultCode,
                        resultData = resultData,
                        preset = preset,
                        fps = fps,
                        bitrate = bitrate,
                        durationSec = maxDuration,
                        internalAudio = internalAudio,
                    )
                }
            }
            ACTION_STOP -> {
                mainHandler.removeCallbacks(reconfigureRunnable)
                isRecording = false
                lifecycleExecutor.execute {
                    stopRecordingImmediately()
                    mainHandler.post {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startRecording(
        resultCode: Int,
        resultData: Intent?,
        preset: ResolutionPreset,
        fps: Int,
        bitrate: Int,
        durationSec: Int,
        internalAudio: Boolean,
    ) {
        synchronized(pipelineLock) {
            if (isRecording || isDestroyed) return

            // 1. Storage Guard check: must have at least 1 GB free space.
            if (!StorageGuard.hasSufficientStorage(this)) {
                val freeMb = StorageGuard.getAvailableBytes(this) / (1024 * 1024)
                val msg = "Insufficient storage: only ${freeMb} MB free (minimum 1 GB required)."
                Log.e(TAG, msg)
                onRecordingError?.invoke(msg)
                mainHandler.post {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return
            }

            if (resultData == null) {
                Log.e(TAG, "No result data for MediaProjection")
                onRecordingError?.invoke("Permission denied")
                mainHandler.post {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return
            }

            activePreset = preset
            recordFps = fps
            recordBitrate = bitrate
            maxDurationSec = durationSec
            recordInternalAudio = internalAudio

            val profile = DisplayResolution.getCaptureProfile(this)
            val resolvedSize = DisplayResolution.resolveEncoderSize(this, preset, profile)
            recordWidth = resolvedSize.width
            recordHeight = resolvedSize.height
            currentWidth = resolvedSize.width
            currentHeight = resolvedSize.height

            // 2. Initialize a clean Rust buffer without interrupting any prior export snapshot.
            ReplayExporter.withSnapshotLock {
                ReplayExporter.clearCodecConfig()
                NativeBridge.nativeDestroy()
                NativeBridge.nativeInit(maxDurationSec)
            }

            // 3. Create MediaProjection.
            val projManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = projManager.getMediaProjection(resultCode, resultData)
            if (proj == null) {
                Log.e(TAG, "Failed to create MediaProjection")
                NativeBridge.nativeDestroy()
                onRecordingError?.invoke("MediaProjection unavailable")
                mainHandler.post {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return
            }

            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.w(TAG, "MediaProjection stopped by system")
                    mainHandler.removeCallbacks(reconfigureRunnable)
                    isRecording = false
                    if (!isDestroyed) {
                        lifecycleExecutor.execute {
                            synchronized(pipelineLock) {
                                if (projection === proj) {
                                    stopRecordingLocked(notifyState = true)
                                }
                            }
                            mainHandler.post {
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf()
                            }
                        }
                    }
                }
            }, mainHandler)

            projection = proj

            if (!startCapturePipelinesLocked(proj, resolvedSize.width, resolvedSize.height, profile.densityDpi)) {
                stopRecordingLocked(notifyState = true)
                mainHandler.post {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return
            }

            registerDisplayListener()
            isRecording = true
            onDimensionsChanged?.invoke(resolvedSize.width, resolvedSize.height)
            onStateChanged?.invoke(true)
            Log.i(
                TAG,
                "Recording started: preset=${preset.label}, native=${profile.nativeWidth}x${profile.nativeHeight}, encoder=${resolvedSize.width}x${resolvedSize.height} @ ${recordFps}fps (internal audio: $recordInternalAudio)"
            )
        }
    }

    private fun startCapturePipelinesLocked(
        proj: MediaProjection,
        width: Int,
        height: Int,
        densityDpi: Int,
    ): Boolean {
        val rec = ScreenRecorder(
            projection = proj,
            width = width,
            height = height,
            densityDpi = densityDpi,
            fps = recordFps,
            bitrate = recordBitrate,
        )

        rec.onError = { e ->
            Log.e(TAG, "Recording error", e)
            isRecording = false
            onStateChanged?.invoke(false)
            onRecordingError?.invoke(e.message ?: "Unknown error")
        }

        rec.onStopped = {
            if (!isRecording) {
                onStateChanged?.invoke(false)
            }
        }

        rec.start()
        if (!rec.isActive()) {
            recorder = null
            return false
        }
        recorder = rec

        if (recordInternalAudio) {
            val audioRec = AudioRecorder(proj)
            audioRec.onError = { e ->
                Log.w(TAG, "Audio recording error", e)
            }
            audioRec.start()
            audioRecorder = audioRec
        }

        return true
    }

    private fun scheduleReconfigureForDisplayChange() {
        if (!isRecording || isDestroyed) return
        mainHandler.removeCallbacks(reconfigureRunnable)
        mainHandler.postDelayed(reconfigureRunnable, RECONFIGURE_DEBOUNCE_MS)
    }

    private fun reconfigureIfNeeded() {
        synchronized(pipelineLock) {
            val proj = projection
            val rec = recorder
            if (!isRecording || isDestroyed || proj == null || rec == null) return

            val profile = DisplayResolution.getCaptureProfile(this)
            val nextSize = DisplayResolution.resolveEncoderSize(this, activePreset, profile)

            if (nextSize.width == recordWidth && nextSize.height == recordHeight) {
                return
            }

            Log.i(
                TAG,
                "Display dimensions changed (${recordWidth}x${recordHeight} -> ${nextSize.width}x${nextSize.height}, native=${profile.nativeWidth}x${profile.nativeHeight}); restarting replay buffer"
            )

            // Keep VirtualDisplay and AudioRecorder alive so MediaProjection is never asked
            // to create a second capture session on Android 14+. Pause audio pushes while
            // resetting the Rust rolling buffer cleanly between encoder instances.
            val activeAudio = audioRecorder
            val restarted = rec.reconfigure(
                newWidth = nextSize.width,
                newHeight = nextSize.height,
                newDensityDpi = profile.densityDpi,
            ) {
                activeAudio?.setPaused(true)
                ReplayExporter.withSnapshotLock {
                    ReplayExporter.clearCodecConfig()
                    NativeBridge.nativeDestroy()
                    NativeBridge.nativeInit(maxDurationSec)
                    activeAudio?.resyncCodecConfig()
                }
                activeAudio?.setPaused(false)
            }

            if (restarted) {
                recordWidth = nextSize.width
                recordHeight = nextSize.height
                currentWidth = nextSize.width
                currentHeight = nextSize.height
                onDimensionsChanged?.invoke(nextSize.width, nextSize.height)
                Log.i(TAG, "Replay buffer restarted at ${nextSize.width}x${nextSize.height}")
            } else {
                activeAudio?.setPaused(false)
                stopRecordingLocked(notifyState = true)
                onRecordingError?.invoke("Failed to restart capture after orientation change")
                mainHandler.post {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    /**
     * Export the replay buffer while screen recording continues in the background.
     */
    fun saveReplay(
        durationSec: Int = maxDurationSec,
        onComplete: ((String?) -> Unit)? = null,
    ) {
        if (isExporting) return

        val (exportWidth, exportHeight) = synchronized(pipelineLock) {
            recordWidth to recordHeight
        }
        if (exportWidth <= 0 || exportHeight <= 0) {
            onComplete?.invoke(null)
            return
        }

        isExporting = true
        onExportStateChanged?.invoke(true, "Exporting…")
        updateNotification("Saving replay…")

        thread(name = "SaveReplayExport") {
            var savedPath: String? = null
            try {
                savedPath = ReplayExporter.export(
                    context = applicationContext,
                    durationSec = durationSec,
                    width = exportWidth,
                    height = exportHeight,
                )
                Log.i(TAG, "Replay exported: $savedPath")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to export replay", e)
            } finally {
                isExporting = false
                val msg = if (savedPath != null) "Saved: $savedPath" else "Export failed"
                onExportStateChanged?.invoke(false, msg)
                onComplete?.invoke(savedPath)
                if (isRecording) {
                    updateNotification(getString(R.string.notification_text))
                }
            }
        }
    }

    fun stopRecordingImmediately() {
        mainHandler.removeCallbacks(reconfigureRunnable)
        synchronized(pipelineLock) {
            stopRecordingLocked(notifyState = true)
        }
    }

    private fun stopRecordingLocked(notifyState: Boolean) {
        unregisterDisplayListener()
        isRecording = false
        recorder?.stop()
        recorder = null
        audioRecorder?.stop()
        audioRecorder = null
        try {
            projection?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping MediaProjection", e)
        }
        projection = null
        recordWidth = 0
        recordHeight = 0
        currentWidth = 0
        currentHeight = 0
        ReplayExporter.withSnapshotLock {
            ReplayExporter.clearCodecConfig()
            NativeBridge.nativeDestroy()
        }
        if (notifyState) {
            onStateChanged?.invoke(false)
        }
        Log.i(TAG, "Recording stopped immediately")
    }

    fun isRecordingActive(): Boolean = isRecording && recorder?.isActive() == true

    private fun registerDisplayListener() {
        if (displayListenerRegistered) return
        val dm = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return
        displayManager = dm
        dm.registerDisplayListener(displayListener, mainHandler)
        displayListenerRegistered = true
    }

    private fun unregisterDisplayListener() {
        if (!displayListenerRegistered) return
        try {
            displayManager?.unregisterDisplayListener(displayListener)
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering DisplayListener", e)
        }
        displayListenerRegistered = false
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        scheduleReconfigureForDisplayChange()
    }

    override fun onDestroy() {
        isDestroyed = true
        mainHandler.removeCallbacks(reconfigureRunnable)
        synchronized(pipelineLock) {
            stopRecordingLocked(notifyState = false)
        }
        lifecycleExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun updateNotification(text: String) {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(App.NOTIFICATION_ID, createNotification(text))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to update notification", e)
        }
    }

    private fun createNotification(contentText: String = getString(R.string.notification_text)): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return Notification.Builder(this, App.NOTIFICATION_CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }
}
