package com.ccchanged.instantreplay

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import com.ccchanged.instantreplay.bridge.NativeBridge
import com.ccchanged.instantreplay.recording.DebugLogger
import com.ccchanged.instantreplay.recording.ReplayExporter
import com.ccchanged.instantreplay.recording.StorageGuard
import com.ccchanged.instantreplay.service.RecordingService
import com.ccchanged.instantreplay.ui.MainScreen
import com.ccchanged.instantreplay.ui.RecordingSettings
import com.ccchanged.instantreplay.ui.SettingsScreen
import com.ccchanged.instantreplay.ui.theme.InstantReplayTheme
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val PREFS_NAME = "instant_replay_prefs"
        private const val KEY_WIDTH_IDX = "width_index"
        private const val KEY_FPS_IDX = "fps_index"
        private const val KEY_BITRATE_IDX = "bitrate_index"
        private const val KEY_DURATION_IDX = "duration_index"
        private const val KEY_FPS = "fps"
        private const val KEY_BITRATE_MBPS = "bitrate_mbps"
        private const val KEY_DURATION_SEC = "duration_sec"
        private const val KEY_INTERNAL_AUDIO = "internal_audio"
    }

    // State.
    private var isRecording = mutableStateOf(false)
    private var isExporting = mutableStateOf(false)
    private var bufferDurationMs = mutableLongStateOf(0L)
    private var exportMessage = mutableStateOf<String?>(null)
    private var showSettings = mutableStateOf(false)
    private var settings = mutableStateOf(RecordingSettings())
    private var internalAudio = mutableStateOf(false)
    private var regularLogging = mutableStateOf(false)
    private var debugLogging = mutableStateOf(false)

    // Service binding.
    private var recordingService: RecordingService? = null
    private var serviceBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = (binder as RecordingService.LocalBinder).service
            recordingService = service
            serviceBound = true

            service.onStateChanged = { recording ->
                isRecording.value = recording
                if (recording) startBufferPolling()
            }
            service.onRecordingError = { msg ->
                isRecording.value = false
                exportMessage.value = "Error: $msg"
            }
            service.onExportStateChanged = { exporting, msg ->
                isExporting.value = exporting
                if (msg != null) {
                    exportMessage.value = msg
                }
            }

            // Sync state if service was already running.
            isRecording.value = service.isRecordingActive()
            isExporting.value = service.isExporting
            if (isRecording.value) startBufferPolling()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            recordingService = null
            serviceBound = false
        }
    }

    // MediaProjection permission launcher.
    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startRecordingService(result.resultCode, result.data!!)
        } else {
            Log.w(TAG, "MediaProjection permission denied")
            Toast.makeText(this, "Screen capture permission denied", Toast.LENGTH_SHORT).show()
        }
    }

    // Audio permission launcher for Internal Audio capture.
    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            launchScreenCapture()
        } else {
            Log.w(TAG, "RECORD_AUDIO permission denied")
            Toast.makeText(this, "Audio permission is required for Internal Audio", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        loadSettings()
        regularLogging.value = DebugLogger.isRegularEnabled
        debugLogging.value = DebugLogger.isEnabled

        setContent {
            InstantReplayTheme {
                val recording by isRecording
                val exporting by isExporting
                val duration by bufferDurationMs
                val message by exportMessage
                val settingsVisible by showSettings
                val currentSettings by settings
                val audioEnabled by internalAudio
                val regularEnabled by regularLogging
                val debugEnabled by debugLogging

                if (settingsVisible) {
                    SettingsScreen(
                        settings = currentSettings,
                        isRecording = recording,
                        internalAudio = audioEnabled,
                        regularLogging = regularEnabled,
                        debugLogging = debugEnabled,
                        onSettingsChanged = { newSettings ->
                            settings.value = newSettings
                            saveSettings(newSettings)
                        },
                        onInternalAudioChanged = { enabled ->
                            internalAudio.value = enabled
                            saveInternalAudio(enabled)
                        },
                        onRegularLoggingChanged = { enabled ->
                            regularLogging.value = enabled
                            if (!enabled) debugLogging.value = false
                            DebugLogger.setRegularEnabled(this@MainActivity, enabled)
                        },
                        onDebugLoggingChanged = { enabled ->
                            debugLogging.value = enabled
                            DebugLogger.setEnabled(this@MainActivity, enabled)
                        },
                        onBack = { showSettings.value = false },
                    )
                } else {
                    MainScreen(
                        isRecording = recording,
                        isExporting = exporting,
                        bufferDurationMs = duration,
                        onStartRecording = { onStartRecordingClicked() },
                        onStopRecording = { stopRecording() },
                        onSaveReplay = { saveReplay() },
                        onOpenSettings = { showSettings.value = true },
                        exportMessage = message,
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val intent = Intent(this, RecordingService::class.java)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    override fun onStop() {
        super.onStop()
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
            recordingService = null
        }
    }

    private fun onStartRecordingClicked() {
        // 1. Smart Low-Storage Guard: Minimum 1 GB free space required.
        if (!StorageGuard.hasSufficientStorage(this)) {
            val freeMb = StorageGuard.getAvailableBytes(this) / (1024 * 1024)
            val msg = "Insufficient storage: only ${freeMb} MB free (minimum 1 GB required)."
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            exportMessage.value = msg
            return
        }

        // 2. Check RECORD_AUDIO permission if Internal Audio is enabled.
        if (internalAudio.value) {
            val hasAudioPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            if (!hasAudioPermission) {
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                return
            }
        }

        launchScreenCapture()
    }

    private fun launchScreenCapture() {
        val projManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(projManager.createScreenCaptureIntent())
    }

    private fun startRecordingService(resultCode: Int, data: Intent) {
        val s = settings.value
        val intent = Intent(this, RecordingService::class.java).apply {
            action = RecordingService.ACTION_START
            putExtra(RecordingService.EXTRA_RESULT_CODE, resultCode)
            putExtra(RecordingService.EXTRA_RESULT_DATA, data)
            putExtra(RecordingService.EXTRA_WIDTH, s.width)
            putExtra(RecordingService.EXTRA_HEIGHT, s.height)
            putExtra(RecordingService.EXTRA_FPS, s.fps)
            putExtra(RecordingService.EXTRA_BITRATE, s.bitrate)
            putExtra(RecordingService.EXTRA_MAX_DURATION, s.durationSec)
            putExtra(RecordingService.EXTRA_INTERNAL_AUDIO, internalAudio.value)
        }
        ContextCompat.startForegroundService(this, intent)

        // Re-bind to get the service reference.
        if (!serviceBound) {
            bindService(
                Intent(this, RecordingService::class.java),
                serviceConnection,
                Context.BIND_AUTO_CREATE
            )
        }
    }

    private fun stopRecording() {
        if (isExporting.value) return
        val intent = Intent(this, RecordingService::class.java).apply {
            action = RecordingService.ACTION_STOP
        }
        startService(intent)
        isRecording.value = false
        bufferDurationMs.longValue = 0L
    }

    private fun saveReplay() {
        if (isExporting.value) return
        val s = settings.value
        val service = recordingService
        if (service != null && serviceBound) {
            service.saveReplay(
                durationSec = s.durationSec,
                width = s.width,
                height = s.height
            ) { path ->
                runOnUiThread {
                    exportMessage.value = if (path != null) {
                        "Saved: $path"
                    } else {
                        "Export failed"
                    }
                }
            }
        } else {
            isExporting.value = true
            exportMessage.value = "Exporting…"
            val ctx = applicationContext
            thread {
                val path = ReplayExporter.export(
                    context = ctx,
                    durationSec = s.durationSec,
                    width = s.width,
                    height = s.height,
                )
                runOnUiThread {
                    isExporting.value = false
                    exportMessage.value = if (path != null) {
                        "Saved: $path"
                    } else {
                        "Export failed"
                    }
                }
            }
        }
    }

    private fun startBufferPolling() {
        thread {
            while (isRecording.value) {
                try {
                    val duration = NativeBridge.nativeGetBufferDurationMs()
                    runOnUiThread {
                        bufferDurationMs.longValue = duration
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Buffer poll error", e)
                }
                Thread.sleep(500)
            }
        }
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val widthIndex = prefs.getInt(KEY_WIDTH_IDX, 1)
            .coerceIn(0, RecordingSettings.RESOLUTIONS.lastIndex)

        val legacyFps = listOf(15, 24, 30, 60)
        val rawFps = if (prefs.contains(KEY_FPS)) {
            prefs.getInt(KEY_FPS, RecordingSettings.DEFAULT_FPS)
        } else if (prefs.contains(KEY_FPS_IDX)) {
            val idx = prefs.getInt(KEY_FPS_IDX, 2).coerceIn(0, legacyFps.lastIndex)
            legacyFps[idx]
        } else {
            RecordingSettings.DEFAULT_FPS
        }

        val legacyBitratesMbps = listOf(2, 4, 8, 12, 16)
        val rawBitrateMbps = if (prefs.contains(KEY_BITRATE_MBPS)) {
            prefs.getInt(KEY_BITRATE_MBPS, RecordingSettings.DEFAULT_BITRATE_MBPS)
        } else if (prefs.contains(KEY_BITRATE_IDX)) {
            val idx = prefs.getInt(KEY_BITRATE_IDX, 2).coerceIn(0, legacyBitratesMbps.lastIndex)
            legacyBitratesMbps[idx]
        } else {
            RecordingSettings.DEFAULT_BITRATE_MBPS
        }

        val legacyDurations = listOf(15, 30, 60, 120, 300)
        val rawDurationSec = if (prefs.contains(KEY_DURATION_SEC)) {
            prefs.getInt(KEY_DURATION_SEC, RecordingSettings.DEFAULT_DURATION_SEC)
        } else if (prefs.contains(KEY_DURATION_IDX)) {
            val idx = prefs.getInt(KEY_DURATION_IDX, 2).coerceIn(0, legacyDurations.lastIndex)
            legacyDurations[idx]
        } else {
            RecordingSettings.DEFAULT_DURATION_SEC
        }

        settings.value = RecordingSettings(
            widthIndex = widthIndex,
            fps = RecordingSettings.normalizeFps(rawFps),
            bitrateMbps = RecordingSettings.normalizeBitrateMbps(rawBitrateMbps),
            durationSec = RecordingSettings.normalizeDurationSec(rawDurationSec),
        )
        internalAudio.value = prefs.getBoolean(KEY_INTERNAL_AUDIO, false)
    }

    private fun saveSettings(s: RecordingSettings) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            putInt(KEY_WIDTH_IDX, s.widthIndex)
            putInt(KEY_FPS, RecordingSettings.normalizeFps(s.fps))
            putInt(KEY_BITRATE_MBPS, RecordingSettings.normalizeBitrateMbps(s.bitrateMbps))
            putInt(KEY_DURATION_SEC, RecordingSettings.normalizeDurationSec(s.durationSec))
            apply()
        }
    }

    private fun saveInternalAudio(enabled: Boolean) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            putBoolean(KEY_INTERNAL_AUDIO, enabled)
            apply()
        }
    }
}
