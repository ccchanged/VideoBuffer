package com.ccchanged.instantreplay.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

data class RecordingSettings(
    val widthIndex: Int = 1,                           // Index into resolution options
    val fps: Int = DEFAULT_FPS,                        // 5..60 fps in steps of 5
    val bitrateMbps: Int = DEFAULT_BITRATE_MBPS,       // 1..100 Mbps
    val durationSec: Int = DEFAULT_DURATION_SEC,       // Replay duration in seconds
) {
    companion object {
        // Sensible presets — only commonly supported configurations.
        val RESOLUTIONS = listOf(
            "640x360" to (640 to 360),
            "1280x720" to (1280 to 720),
            "1920x1080" to (1920 to 1080),
        )

        const val MIN_FPS = 5
        const val MAX_FPS = 60
        const val FPS_STEP = 5
        const val DEFAULT_FPS = 30

        const val MIN_BITRATE_MBPS = 1
        const val MAX_BITRATE_MBPS = 100
        const val DEFAULT_BITRATE_MBPS = 8

        val DURATION_OPTIONS = listOf(15, 30, 60, 120, 180, 240, 300)
        const val DEFAULT_DURATION_SEC = 60

        fun normalizeFps(value: Int): Int {
            val clamped = value.coerceIn(MIN_FPS, MAX_FPS)
            return (((clamped + FPS_STEP / 2) / FPS_STEP) * FPS_STEP)
                .coerceIn(MIN_FPS, MAX_FPS)
        }

        fun normalizeBitrateMbps(value: Int): Int =
            value.coerceIn(MIN_BITRATE_MBPS, MAX_BITRATE_MBPS)

        fun normalizeDurationSec(value: Int): Int =
            if (value in DURATION_OPTIONS) value else DEFAULT_DURATION_SEC
    }

    private val safeWidthIndex: Int
        get() = widthIndex.coerceIn(0, RESOLUTIONS.lastIndex)

    val width: Int get() = RESOLUTIONS[safeWidthIndex].second.first
    val height: Int get() = RESOLUTIONS[safeWidthIndex].second.second
    val bitrate: Int get() = normalizeBitrateMbps(bitrateMbps) * 1_000_000
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: RecordingSettings,
    isRecording: Boolean,
    internalAudio: Boolean,
    regularLogging: Boolean,
    debugLogging: Boolean,
    onSettingsChanged: (RecordingSettings) -> Unit,
    onInternalAudioChanged: (Boolean) -> Unit,
    onRegularLoggingChanged: (Boolean) -> Unit,
    onDebugLoggingChanged: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    var current by remember { mutableStateOf(settings) }
    val focusManager = LocalFocusManager.current
    var bitrateInput by remember {
        val initial = RecordingSettings.normalizeBitrateMbps(settings.bitrateMbps).toString()
        mutableStateOf(TextFieldValue(text = initial, selection = TextRange(initial.length)))
    }
    var bitrateFieldFocused by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            if (isRecording) {
                Text(
                    text = "Stop recording to change settings.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }

            // Resolution.
            SettingDropdown(
                label = "Resolution",
                options = RecordingSettings.RESOLUTIONS.map { it.first },
                selectedIndex = current.widthIndex,
                enabled = !isRecording,
                onSelected = { idx ->
                    current = current.copy(widthIndex = idx)
                    onSettingsChanged(current)
                },
            )

            Spacer(modifier = Modifier.height(16.dp))

            // FPS Slider (5 to 60 fps in steps of 5).
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Frame Rate",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = "${current.fps} fps",
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (isRecording) {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
                Slider(
                    value = RecordingSettings.normalizeFps(current.fps).toFloat(),
                    onValueChange = { rawValue ->
                        val snapped = RecordingSettings.normalizeFps(rawValue.roundToInt())
                        if (snapped != current.fps) {
                            current = current.copy(fps = snapped)
                            onSettingsChanged(current)
                        }
                    },
                    valueRange = RecordingSettings.MIN_FPS.toFloat()..RecordingSettings.MAX_FPS.toFloat(),
                    steps = ((RecordingSettings.MAX_FPS - RecordingSettings.MIN_FPS) / RecordingSettings.FPS_STEP) - 1,
                    enabled = !isRecording,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "${RecordingSettings.MIN_FPS} fps",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${RecordingSettings.MAX_FPS} fps",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Bitrate input (1 to 100 Mbps).
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Video Bitrate",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
                OutlinedTextField(
                    value = bitrateInput,
                    onValueChange = { newValue ->
                        val raw = newValue.text
                        if (raw.contains('-')) {
                            val clampedText = RecordingSettings.MIN_BITRATE_MBPS.toString()
                            bitrateInput = TextFieldValue(
                                text = clampedText,
                                selection = TextRange(clampedText.length),
                            )
                            current = current.copy(bitrateMbps = RecordingSettings.MIN_BITRATE_MBPS)
                            onSettingsChanged(current)
                            return@OutlinedTextField
                        }

                        val digits = raw.filter { it.isDigit() }
                        if (digits.isEmpty()) {
                            bitrateInput = TextFieldValue(text = "", selection = TextRange.Zero)
                            return@OutlinedTextField
                        }

                        val parsed = digits.toLongOrNull()
                        val clamped = when {
                            parsed != null && parsed <= 0L -> RecordingSettings.MIN_BITRATE_MBPS
                            parsed == null || parsed > RecordingSettings.MAX_BITRATE_MBPS ->
                                RecordingSettings.MAX_BITRATE_MBPS
                            else -> parsed.toInt()
                        }

                        if (parsed == null || parsed != clamped.toLong()) {
                            val clampedText = clamped.toString()
                            bitrateInput = TextFieldValue(
                                text = clampedText,
                                selection = TextRange(clampedText.length),
                            )
                        } else {
                            bitrateInput = if (digits != raw) {
                                TextFieldValue(
                                    text = digits,
                                    selection = TextRange(digits.length),
                                )
                            } else {
                                newValue
                            }
                        }

                        if (clamped != current.bitrateMbps) {
                            current = current.copy(bitrateMbps = clamped)
                            onSettingsChanged(current)
                        }
                    },
                    enabled = !isRecording,
                    singleLine = true,
                    suffix = { Text("Mbps") },
                    supportingText = {
                        Text(
                            "Range: ${RecordingSettings.MIN_BITRATE_MBPS}–${RecordingSettings.MAX_BITRATE_MBPS} Mbps",
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { focusManager.clearFocus() }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focusState ->
                            if (bitrateFieldFocused && !focusState.isFocused) {
                                val normalized = current.bitrateMbps.toString()
                                bitrateInput = TextFieldValue(
                                    text = normalized,
                                    selection = TextRange(normalized.length),
                                )
                            }
                            bitrateFieldFocused = focusState.isFocused
                        },
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Replay duration horizontal choice chips (15s to 300s).
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Replay Duration",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RecordingSettings.DURATION_OPTIONS.forEach { sec ->
                        FilterChip(
                            selected = current.durationSec == sec,
                            onClick = {
                                if (current.durationSec != sec) {
                                    current = current.copy(durationSec = sec)
                                    onSettingsChanged(current)
                                }
                            },
                            enabled = !isRecording,
                            label = { Text("${sec}s") },
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(16.dp))

            // Audio settings.
            Text(
                text = "Audio",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(bottom = 8.dp),
            )

            // Internal Audio switch.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Internal Audio",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = "Records the Internal Audio while Buffering.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = internalAudio,
                    onCheckedChange = onInternalAudioChanged,
                    enabled = !isRecording,
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(16.dp))

            // Logging toggles.
            Text(
                text = "Logging",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(bottom = 8.dp),
            )

            // Regular logging.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Regular Logging",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = "Save info, warning and error logs to a text file in Downloads/InstantReplay.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = regularLogging,
                    onCheckedChange = onRegularLoggingChanged,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Debug logging (only available while regular logging is on).
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Debug Logging",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = "Also save debug logs to the same file. Turn on Regular Logging first.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = debugLogging && regularLogging,
                    onCheckedChange = onDebugLoggingChanged,
                    enabled = regularLogging,
                )
            }

            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingDropdown(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    enabled: Boolean,
    onSelected: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }

    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(bottom = 4.dp),
        )

        ExposedDropdownMenuBox(
            expanded = expanded && enabled,
            onExpandedChange = { if (enabled) expanded = it },
        ) {
            OutlinedTextField(
                value = options.getOrElse(selectedIndex) { "" },
                onValueChange = {},
                readOnly = true,
                enabled = enabled,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(),
            )

            ExposedDropdownMenu(
                expanded = expanded && enabled,
                onDismissRequest = { expanded = false },
            ) {
                options.forEachIndexed { index, text ->
                    DropdownMenuItem(
                        text = { Text(text) },
                        onClick = {
                            onSelected(index)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}
