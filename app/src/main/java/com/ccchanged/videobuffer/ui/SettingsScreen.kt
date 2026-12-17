package com.ccchanged.videobuffer.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccchanged.videobuffer.recording.EncoderSize
import com.ccchanged.videobuffer.recording.ResolutionPreset
import com.ccchanged.videobuffer.ui.components.ObsPanel
import com.ccchanged.videobuffer.ui.components.PillSegment
import com.ccchanged.videobuffer.ui.components.SegmentedPillBar
import com.ccchanged.videobuffer.ui.theme.InstantReplayTheme
import com.ccchanged.videobuffer.ui.theme.VideoBufferColors
import kotlin.math.roundToInt

enum class SettingsSection(
    val label: String,
    val icon: ImageVector,
) {
    Video(label = "Video", icon = Icons.Rounded.Videocam),
    Audio(label = "Audio", icon = Icons.Rounded.VolumeUp),
    Misc(label = "Misc", icon = Icons.Rounded.Tune),
}

data class RecordingSettings(
    val resolutionPreset: ResolutionPreset = ResolutionPreset.DEFAULT, // Dynamic short-edge preset
    val fps: Int = DEFAULT_FPS,                                        // 5..60 fps in steps of 5
    val bitrateMbps: Int = DEFAULT_BITRATE_MBPS,                       // 1..100 Mbps
    val durationSec: Int = DEFAULT_DURATION_SEC,                       // Replay duration in seconds
) {
    companion object {
        val RESOLUTION_PRESETS = ResolutionPreset.entries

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

    val bitrate: Int get() = normalizeBitrateMbps(bitrateMbps) * 1_000_000
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: RecordingSettings,
    resolvedEncoderSize: EncoderSize,
    isRecording: Boolean,
    internalAudio: Boolean,
    regularLogging: Boolean,
    debugLogging: Boolean,
    onSettingsChanged: (RecordingSettings) -> Unit,
    onInternalAudioChanged: (Boolean) -> Unit,
    onRegularLoggingChanged: (Boolean) -> Unit,
    onDebugLoggingChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    selectedSection: SettingsSection = SettingsSection.Video,
    onSelectSection: (SettingsSection) -> Unit = {},
    scrollState: ScrollState = rememberScrollState(),
) {
    var current by remember { mutableStateOf(settings) }
    LaunchedEffect(settings) {
        current = settings
    }
    LaunchedEffect(selectedSection) {
        scrollState.scrollTo(0)
    }
    val focusManager = LocalFocusManager.current
    val sectionSegments = remember {
        SettingsSection.entries.map { PillSegment(value = it, label = it.label, icon = it.icon) }
    }
    var bitrateInput by remember {
        val initial = RecordingSettings.normalizeBitrateMbps(settings.bitrateMbps).toString()
        mutableStateOf(TextFieldValue(text = initial, selection = TextRange(initial.length)))
    }
    var bitrateFieldFocused by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(VideoBufferColors.Background)
            .statusBarsPadding(),
    ) {
        SettingsTopBar(isRecording = isRecording)
        HorizontalDivider(thickness = 1.dp, color = VideoBufferColors.Divider)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(VideoBufferColors.Background)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            SegmentedPillBar(
                segments = sectionSegments,
                selected = selectedSection,
                onSelect = { next ->
                    if (next != selectedSection) {
                        focusManager.clearFocus()
                        onSelectSection(next)
                    }
                },
                height = 42.dp,
                iconSize = 16.dp,
                fontSize = 13.sp,
            )
        }
        HorizontalDivider(thickness = 1.dp, color = VideoBufferColors.Divider)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isRecording && selectedSection != SettingsSection.Misc) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(6.dp),
                    color = VideoBufferColors.SurfaceSecondary,
                    border = BorderStroke(1.dp, VideoBufferColors.RecordingRed.copy(alpha = 0.6f)),
                ) {
                    Text(
                        text = "Stop buffering on the Record tab to modify video, buffer, and audio settings.",
                        color = VideoBufferColors.RecordingRed,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }
            }

            Crossfade(
                targetState = selectedSection,
                animationSpec = tween(durationMillis = 150),
                label = "settingsSectionCrossfade",
            ) { section ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (section) {
                        SettingsSection.Video -> {
                            // Video encoder panel.
                            ObsPanel(
                                title = "Video Output",
                                headerTrailing = {
                                    Text(
                                        text = "${resolvedEncoderSize.width}×${resolvedEncoderSize.height}",
                                        color = VideoBufferColors.TextSecondary,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                },
                            ) {
                                SettingDropdown(
                                    label = "Resolution Quality",
                                    options = RecordingSettings.RESOLUTION_PRESETS.map { it.label },
                                    selectedIndex = RecordingSettings.RESOLUTION_PRESETS.indexOf(current.resolutionPreset)
                                        .coerceAtLeast(0),
                                    enabled = !isRecording,
                                    onSelected = { idx ->
                                        val preset = RecordingSettings.RESOLUTION_PRESETS[idx]
                                        current = current.copy(resolutionPreset = preset)
                                        onSettingsChanged(current)
                                    },
                                )

                                Spacer(modifier = Modifier.height(14.dp))
                                HorizontalDivider(thickness = 1.dp, color = VideoBufferColors.Divider)
                                Spacer(modifier = Modifier.height(14.dp))

                                // FPS Slider (5 to 60 fps in steps of 5).
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Frame Rate",
                                        color = VideoBufferColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "${current.fps} fps",
                                        color = if (isRecording) {
                                            VideoBufferColors.TextMuted
                                        } else {
                                            VideoBufferColors.AccentGreen
                                        },
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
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
                                    colors = SliderDefaults.colors(
                                        thumbColor = VideoBufferColors.AccentGreen,
                                        activeTrackColor = VideoBufferColors.AccentGreen,
                                        inactiveTrackColor = VideoBufferColors.SurfaceSecondary,
                                        activeTickColor = VideoBufferColors.OnAccentGreen,
                                        inactiveTickColor = VideoBufferColors.Border,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "${RecordingSettings.MIN_FPS} fps",
                                        color = VideoBufferColors.TextMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        text = "${RecordingSettings.MAX_FPS} fps",
                                        color = VideoBufferColors.TextMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }

                                Spacer(modifier = Modifier.height(14.dp))
                                HorizontalDivider(thickness = 1.dp, color = VideoBufferColors.Divider)
                                Spacer(modifier = Modifier.height(14.dp))

                                // Bitrate input (1 to 100 Mbps).
                                Text(
                                    text = "Video Bitrate",
                                    color = VideoBufferColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(bottom = 6.dp),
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
                                    suffix = {
                                        Text(
                                            text = "Mbps",
                                            color = VideoBufferColors.TextSecondary,
                                            fontSize = 12.sp,
                                        )
                                    },
                                    supportingText = {
                                        Text(
                                            text = "Range: ${RecordingSettings.MIN_BITRATE_MBPS}–${RecordingSettings.MAX_BITRATE_MBPS} Mbps",
                                            color = VideoBufferColors.TextMuted,
                                            fontSize = 11.sp,
                                        )
                                    },
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = VideoBufferColors.SurfaceSecondary,
                                        unfocusedContainerColor = VideoBufferColors.SurfaceSecondary,
                                        disabledContainerColor = VideoBufferColors.SurfaceSecondary.copy(alpha = 0.6f),
                                        focusedBorderColor = VideoBufferColors.AccentGreen,
                                        unfocusedBorderColor = VideoBufferColors.Border,
                                        focusedTextColor = VideoBufferColors.TextPrimary,
                                        unfocusedTextColor = VideoBufferColors.TextPrimary,
                                        cursorColor = VideoBufferColors.AccentGreen,
                                    ),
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

                            // Replay Buffer duration panel.
                            ObsPanel(
                                title = "Replay Buffer",
                                headerTrailing = {
                                    Text(
                                        text = "${current.durationSec}s",
                                        color = VideoBufferColors.AccentGreen,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                },
                            ) {
                                Text(
                                    text = "Replay Duration",
                                    color = VideoBufferColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    RecordingSettings.DURATION_OPTIONS.forEach { sec ->
                                        val selected = current.durationSec == sec
                                        FilterChip(
                                            selected = selected,
                                            onClick = {
                                                if (!selected) {
                                                    current = current.copy(durationSec = sec)
                                                    onSettingsChanged(current)
                                                }
                                            },
                                            enabled = !isRecording,
                                            shape = RoundedCornerShape(6.dp),
                                            colors = FilterChipDefaults.filterChipColors(
                                                containerColor = VideoBufferColors.SurfaceSecondary,
                                                labelColor = VideoBufferColors.TextSecondary,
                                                selectedContainerColor = VideoBufferColors.AccentGreen,
                                                selectedLabelColor = VideoBufferColors.OnAccentGreen,
                                                disabledContainerColor = VideoBufferColors.SurfaceSecondary.copy(alpha = 0.6f),
                                                disabledSelectedContainerColor = VideoBufferColors.AccentGreen.copy(alpha = 0.4f),
                                            ),
                                            border = FilterChipDefaults.filterChipBorder(
                                                enabled = !isRecording,
                                                selected = selected,
                                                borderColor = VideoBufferColors.Border,
                                                selectedBorderColor = VideoBufferColors.AccentGreen,
                                            ),
                                            label = {
                                                Text(
                                                    text = "${sec}s",
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        SettingsSection.Audio -> {
                            // Audio panel.
                            ObsPanel(title = "Audio") {
                                SettingToggleRow(
                                    title = "Internal Audio",
                                    subtitle = "Records device internal audio while buffering.",
                                    checked = internalAudio,
                                    enabled = !isRecording,
                                    onCheckedChange = onInternalAudioChanged,
                                )
                            }
                        }

                        SettingsSection.Misc -> {
                            // Diagnostics / Logging panel.
                            ObsPanel(title = "Logging") {
                                SettingToggleRow(
                                    title = "Regular Logging",
                                    subtitle = "Save info, warning, and error logs to Downloads/InstantReplay.",
                                    checked = regularLogging,
                                    enabled = true,
                                    onCheckedChange = onRegularLoggingChanged,
                                )

                                Spacer(modifier = Modifier.height(12.dp))
                                HorizontalDivider(thickness = 1.dp, color = VideoBufferColors.Divider)
                                Spacer(modifier = Modifier.height(12.dp))

                                SettingToggleRow(
                                    title = "Debug Logging",
                                    subtitle = "Also write verbose debug logs to the same file. Requires Regular Logging.",
                                    checked = debugLogging && regularLogging,
                                    enabled = regularLogging,
                                    onCheckedChange = onDebugLoggingChanged,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTopBar(isRecording: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(VideoBufferColors.Panel)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Settings",
            color = VideoBufferColors.TextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.2.sp,
        )
        Surface(
            shape = RoundedCornerShape(4.dp),
            color = VideoBufferColors.SurfaceSecondary,
            border = BorderStroke(1.dp, VideoBufferColors.Border),
        ) {
            Text(
                text = if (isRecording) "LOCKED" else "READY",
                color = if (isRecording) VideoBufferColors.RecordingRed else VideoBufferColors.AccentGreen,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(
                text = title,
                color = if (enabled) VideoBufferColors.TextPrimary else VideoBufferColors.TextMuted,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = VideoBufferColors.TextSecondary,
                fontSize = 12.sp,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = VideoBufferColors.OnAccentGreen,
                checkedTrackColor = VideoBufferColors.AccentGreen,
                uncheckedThumbColor = VideoBufferColors.TextSecondary,
                uncheckedTrackColor = VideoBufferColors.SurfaceSecondary,
                uncheckedBorderColor = VideoBufferColors.Border,
            ),
        )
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
            color = VideoBufferColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(bottom = 6.dp),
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
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = VideoBufferColors.SurfaceSecondary,
                    unfocusedContainerColor = VideoBufferColors.SurfaceSecondary,
                    disabledContainerColor = VideoBufferColors.SurfaceSecondary.copy(alpha = 0.6f),
                    focusedBorderColor = VideoBufferColors.AccentGreen,
                    unfocusedBorderColor = VideoBufferColors.Border,
                    focusedTextColor = VideoBufferColors.TextPrimary,
                    unfocusedTextColor = VideoBufferColors.TextPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled),
            )

            ExposedDropdownMenu(
                expanded = expanded && enabled,
                onDismissRequest = { expanded = false },
                containerColor = VideoBufferColors.Panel,
            ) {
                options.forEachIndexed { index, text ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = text,
                                color = if (index == selectedIndex) {
                                    VideoBufferColors.AccentGreen
                                } else {
                                    VideoBufferColors.TextPrimary
                                },
                            )
                        },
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

@Preview(showBackground = true, backgroundColor = 0xFF17191D)
@Composable
private fun SettingsScreenPreview() {
    InstantReplayTheme {
        SettingsScreen(
            settings = RecordingSettings(),
            resolvedEncoderSize = EncoderSize(1554, 720),
            isRecording = false,
            internalAudio = true,
            regularLogging = true,
            debugLogging = false,
            onSettingsChanged = {},
            onInternalAudioChanged = {},
            onRegularLoggingChanged = {},
            onDebugLoggingChanged = {},
        )
    }
}
