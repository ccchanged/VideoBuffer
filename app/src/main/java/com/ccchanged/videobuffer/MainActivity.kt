package com.ccchanged.videobuffer

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.ccchanged.videobuffer.bridge.NativeBridge
import com.ccchanged.videobuffer.recording.BatteryOptimization
import com.ccchanged.videobuffer.recording.DebugLogger
import com.ccchanged.videobuffer.recording.DisplayResolution
import com.ccchanged.videobuffer.recording.EncoderSize
import com.ccchanged.videobuffer.recording.ReplayExporter
import com.ccchanged.videobuffer.recording.ResolutionPreset
import com.ccchanged.videobuffer.recording.StorageGuard
import com.ccchanged.videobuffer.service.RecordingService
import com.ccchanged.videobuffer.ui.BufferTelemetry
import com.ccchanged.videobuffer.ui.MainScreen
import com.ccchanged.videobuffer.ui.RecordingSettings
import com.ccchanged.videobuffer.ui.SettingsScreen
import com.ccchanged.videobuffer.ui.SettingsSection
import com.ccchanged.videobuffer.ui.components.AppDestination
import com.ccchanged.videobuffer.ui.components.VideoBufferBottomBar
import com.ccchanged.videobuffer.ui.theme.InstantReplayTheme
import com.ccchanged.videobuffer.ui.theme.VideoBufferColors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val PREFS_NAME = "instant_replay_prefs"
        private const val KEY_WIDTH_IDX = "width_index"
        private const val KEY_RESOLUTION_PRESET = "resolution_preset"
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
    private var bufferTelemetry = mutableStateOf(BufferTelemetry())
    private var encoderSize = mutableStateOf(EncoderSize(1280, 720))
    private var exportMessage = mutableStateOf<String?>(null)
    private var currentDestination = mutableStateOf(AppDestination.Record)
    private var selectedSettingsSection = mutableStateOf(SettingsSection.Video)
    private var settings = mutableStateOf(RecordingSettings())
    private var internalAudio = mutableStateOf(false)
    private var regularLogging = mutableStateOf(false)
    private var debugLogging = mutableStateOf(false)
    private var isBatteryOptimizationDisabled = mutableStateOf(false)
    private val isPolling = AtomicBoolean(false)

    // Service binding.
    private var recordingService: RecordingService? = null
    private var serviceBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = (binder as RecordingService.LocalBinder).service
            recordingService = service
            serviceBound = true

            service.onStateChanged = { recording ->
                runOnUiThread {
                    isRecording.value = recording
                    if (recording) {
                        startBufferPolling()
                    } else {
                        updateResolvedDimensions()
                    }
                }
            }
            service.onRecordingError = { msg ->
                runOnUiThread {
                    isRecording.value = false
                    exportMessage.value = "Error: $msg"
                }
            }
            service.onExportStateChanged = { exporting, msg ->
                runOnUiThread {
                    isExporting.value = exporting
                    if (msg != null) {
                        exportMessage.value = msg
                    }
                }
            }
            service.onDimensionsChanged = { width, height ->
                runOnUiThread {
                    if (width > 0 && height > 0) {
                        encoderSize.value = EncoderSize(width, height)
                    }
                }
            }

            // Sync state if service was already running.
            isRecording.value = service.isRecordingActive()
            isExporting.value = service.isExporting
            if (isRecording.value && service.currentWidth > 0 && service.currentHeight > 0) {
                encoderSize.value = EncoderSize(service.currentWidth, service.currentHeight)
            } else {
                updateResolvedDimensions()
            }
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
        updateResolvedDimensions()
        regularLogging.value = DebugLogger.isRegularEnabled
        debugLogging.value = DebugLogger.isEnabled
        isBatteryOptimizationDisabled.value = BatteryOptimization.isIgnoringBatteryOptimizations(this)
        bufferTelemetry.value = BufferTelemetry(
            availableStorageBytes = StorageGuard.getAvailableBytes(this),
        )

        setContent {
            InstantReplayTheme {
                val recording by isRecording
                val exporting by isExporting
                val telemetry by bufferTelemetry
                val currentEncoderSize by encoderSize
                val message by exportMessage
                val destination by currentDestination
                val settingsSection by selectedSettingsSection
                val currentSettings by settings
                val audioEnabled by internalAudio
                val regularEnabled by regularLogging
                val debugEnabled by debugLogging
                val batteryUnrestricted by isBatteryOptimizationDisabled
                val recordScrollState = rememberScrollState()
                val settingsScrollState = rememberScrollState()

                BackHandler(enabled = destination == AppDestination.Settings) {
                    currentDestination.value = AppDestination.Record
                }

                Scaffold(
                    containerColor = VideoBufferColors.Background,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    bottomBar = {
                        VideoBufferBottomBar(
                            selected = destination,
                            onSelect = { currentDestination.value = it },
                        )
                    },
                ) { padding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                    ) {
                        Crossfade(
                            targetState = destination,
                            animationSpec = tween(durationMillis = 160),
                            label = "destinationCrossfade",
                        ) { target ->
                            when (target) {
                                AppDestination.Record -> {
                                    MainScreen(
                                        isRecording = recording,
                                        isExporting = exporting,
                                        telemetry = telemetry,
                                        settings = currentSettings,
                                        encoderSize = currentEncoderSize,
                                        isBatteryOptimizationDisabled = batteryUnrestricted,
                                        onDisableBatteryOptimization = { openBatteryOptimizationSettings() },
                                        onStartRecording = { onStartRecordingClicked() },
                                        onStopRecording = { stopRecording() },
                                        onSaveReplay = { saveReplay() },
                                        exportMessage = message,
                                        scrollState = recordScrollState,
                                    )
                                }
                                AppDestination.Settings -> {
                                    SettingsScreen(
                                        settings = currentSettings,
                                        resolvedEncoderSize = currentEncoderSize,
                                        isRecording = recording,
                                        internalAudio = audioEnabled,
                                        regularLogging = regularEnabled,
                                        debugLogging = debugEnabled,
                                        onSettingsChanged = { newSettings ->
                                            settings.value = newSettings
                                            saveSettings(newSettings)
                                            updateResolvedDimensions()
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
                                        selectedSection = settingsSection,
                                        onSelectSection = { selectedSettingsSection.value = it },
                                        scrollState = settingsScrollState,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        updateResolvedDimensions()
        thread(name = "TelemetryRefresh") {
            refreshTelemetry()
        }
        val intent = Intent(this, RecordingService::class.java)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    override fun onResume() {
        super.onResume()
        isBatteryOptimizationDisabled.value = BatteryOptimization.isIgnoringBatteryOptimizations(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateResolvedDimensions()
    }

    override fun onStop() {
        super.onStop()
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
            recordingService = null
        }
    }

    private fun openBatteryOptimizationSettings() {
        if (!BatteryOptimization.requestDisableBatteryOptimization(this)) {
            Toast.makeText(this, "Unable to open battery settings", Toast.LENGTH_SHORT).show()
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
            putExtra(RecordingService.EXTRA_RESOLUTION_PRESET, s.resolutionPreset.shortEdgePx)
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
        bufferTelemetry.value = BufferTelemetry(
            availableStorageBytes = StorageGuard.getAvailableBytes(this),
        )
    }

    private fun saveReplay() {
        if (isExporting.value) return
        val s = settings.value
        val service = recordingService
        if (service != null && serviceBound) {
            service.saveReplay(
                durationSec = s.durationSec,
            ) { path ->
                runOnUiThread {
                    exportMessage.value = if (path != null) {
                        "Saved: $path"
                    } else {
                        "Export failed"
                    }
                }
                refreshTelemetry()
            }
        } else {
            isExporting.value = true
            exportMessage.value = "Exporting…"
            val ctx = applicationContext
            val fallbackSize = encoderSize.value
            thread {
                val path = ReplayExporter.export(
                    context = ctx,
                    durationSec = s.durationSec,
                    width = fallbackSize.width,
                    height = fallbackSize.height,
                )
                runOnUiThread {
                    isExporting.value = false
                    exportMessage.value = if (path != null) {
                        "Saved: $path"
                    } else {
                        "Export failed"
                    }
                }
                refreshTelemetry()
            }
        }
    }

    private fun updateResolvedDimensions() {
        val service = recordingService
        if (service != null && serviceBound && service.isRecordingActive() &&
            service.currentWidth > 0 && service.currentHeight > 0
        ) {
            encoderSize.value = EncoderSize(service.currentWidth, service.currentHeight)
        } else {
            encoderSize.value = DisplayResolution.resolveEncoderSize(
                context = this,
                preset = settings.value.resolutionPreset,
            )
        }
    }

    private fun refreshTelemetry() {
        val status = try {
            NativeBridge.nativeGetBufferStatus()
        } catch (e: Exception) {
            Log.w(TAG, "Buffer status query error", e)
            null
        }
        val freeBytes = StorageGuard.getAvailableBytes(this)
        val updated = if (status != null && status.size >= 4) {
            BufferTelemetry(
                bufferState = status[0],
                durationMs = status[1].toLong().coerceAtLeast(0L),
                segmentCount = status[2].coerceAtLeast(0),
                totalBytes = status[3].toLong().coerceAtLeast(0L),
                availableStorageBytes = freeBytes,
            )
        } else {
            bufferTelemetry.value.copy(availableStorageBytes = freeBytes)
        }
        runOnUiThread {
            bufferTelemetry.value = updated
        }
    }

    private fun startBufferPolling() {
        if (!isPolling.compareAndSet(false, true)) return
        thread(name = "TelemetryPoll") {
            try {
                while (isRecording.value || isExporting.value) {
                    refreshTelemetry()
                    Thread.sleep(500)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Buffer poll error", e)
            } finally {
                isPolling.set(false)
            }
        }
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val resolutionPreset = if (prefs.contains(KEY_RESOLUTION_PRESET)) {
            ResolutionPreset.fromShortEdge(
                prefs.getInt(KEY_RESOLUTION_PRESET, ResolutionPreset.DEFAULT.shortEdgePx),
            )
        } else if (prefs.contains(KEY_WIDTH_IDX)) {
            ResolutionPreset.fromLegacyWidthIndex(prefs.getInt(KEY_WIDTH_IDX, 1))
        } else {
            ResolutionPreset.DEFAULT
        }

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
            resolutionPreset = resolutionPreset,
            fps = RecordingSettings.normalizeFps(rawFps),
            bitrateMbps = RecordingSettings.normalizeBitrateMbps(rawBitrateMbps),
            durationSec = RecordingSettings.normalizeDurationSec(rawDurationSec),
        )
        internalAudio.value = prefs.getBoolean(KEY_INTERNAL_AUDIO, false)
    }

    private fun saveSettings(s: RecordingSettings) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            putInt(KEY_RESOLUTION_PRESET, s.resolutionPreset.shortEdgePx)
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
