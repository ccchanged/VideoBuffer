package com.ccchanged.videobuffer.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccchanged.videobuffer.recording.EncoderSize
import com.ccchanged.videobuffer.recording.ResolutionPreset
import com.ccchanged.videobuffer.recording.StorageGuard
import com.ccchanged.videobuffer.ui.components.ObsPanel
import com.ccchanged.videobuffer.ui.theme.InstantReplayTheme
import com.ccchanged.videobuffer.ui.theme.VideoBufferColors
import java.util.Locale

/**
 * Snapshot of real backend metrics polled from Rust ([NativeBridge.nativeGetBufferStatus])
 * and Android storage ([StorageGuard.getAvailableBytes]).
 */
data class BufferTelemetry(
    val bufferState: Int = 0, // 0=Idle, 1=Recording, 2=Exporting, 3=Error
    val durationMs: Long = 0L,
    val segmentCount: Int = 0,
    val totalBytes: Long = 0L,
    val availableStorageBytes: Long = 0L,
)

/**
 * Main Record dashboard inspired by OBS Studio's compact dark dock layout.
 */
@Composable
fun MainScreen(
    isRecording: Boolean,
    isExporting: Boolean,
    telemetry: BufferTelemetry,
    settings: RecordingSettings,
    encoderSize: EncoderSize,
    isBatteryOptimizationDisabled: Boolean,
    onDisableBatteryOptimization: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onSaveReplay: () -> Unit,
    exportMessage: String?,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(VideoBufferColors.Background)
            .statusBarsPadding(),
    ) {
        VideoBufferTopBar(
            isRecording = isRecording,
            isExporting = isExporting,
            telemetry = telemetry,
            settings = settings,
            encoderSize = encoderSize,
        )

        HorizontalDivider(thickness = 1.dp, color = VideoBufferColors.Divider)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BufferStatisticsRow(
                isRecording = isRecording,
                isExporting = isExporting,
                telemetry = telemetry,
                targetDurationSec = settings.durationSec,
            )

            BufferControlsPanel(
                isRecording = isRecording,
                isExporting = isExporting,
                durationMs = telemetry.durationMs,
                targetDurationSec = settings.durationSec,
                onSaveReplay = onSaveReplay,
                onStartRecording = onStartRecording,
                onStopRecording = onStopRecording,
                exportMessage = exportMessage,
            )

            if (!isBatteryOptimizationDisabled) {
                BatteryOptimizationWarningPanel(
                    onDisableBatteryOptimization = onDisableBatteryOptimization,
                )
            }

            PerformanceInfoPanel(
                isRecording = isRecording,
                isExporting = isExporting,
                telemetry = telemetry,
                settings = settings,
                encoderSize = encoderSize,
            )
        }
    }
}

@Composable
private fun VideoBufferTopBar(
    isRecording: Boolean,
    isExporting: Boolean,
    telemetry: BufferTelemetry,
    settings: RecordingSettings,
    encoderSize: EncoderSize,
) {
    val dotColor by animateColorAsState(
        targetValue = when {
            telemetry.bufferState == 3 -> VideoBufferColors.RecordingRed
            isExporting -> VideoBufferColors.WarningAmber
            isRecording -> VideoBufferColors.AccentGreen
            else -> VideoBufferColors.TextMuted
        },
        animationSpec = tween(200),
        label = "topBarDotColor",
    )

    val statusBadgeText = when {
        telemetry.bufferState == 3 -> "ERR"
        isExporting -> "SAVING"
        isRecording -> "LIVE"
        else -> "IDLE"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(VideoBufferColors.Panel)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "VideoBuffer",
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
                Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = statusBadgeText,
                        color = VideoBufferColors.TextPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp,
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(4.dp),
            color = VideoBufferColors.SurfaceSecondary,
            border = BorderStroke(1.dp, VideoBufferColors.Border),
        ) {
            Text(
                text = "${encoderSize.width}×${encoderSize.height} · ${settings.fps} FPS",
                color = VideoBufferColors.TextSecondary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun BufferStatisticsRow(
    isRecording: Boolean,
    isExporting: Boolean,
    telemetry: BufferTelemetry,
    targetDurationSec: Int,
) {
    val isActive = isRecording || telemetry.bufferState == 1 || telemetry.bufferState == 2
    val lowStorage = telemetry.availableStorageBytes in 1L until StorageGuard.MIN_STORAGE_BYTES

    val (healthText, healthColor) = when {
        telemetry.bufferState == 3 -> "Error" to VideoBufferColors.RecordingRed
        !isActive && !isExporting -> "Standby" to VideoBufferColors.TextMuted
        lowStorage -> "Low Storage" to VideoBufferColors.WarningAmber
        isExporting -> "Exporting" to VideoBufferColors.WarningAmber
        telemetry.durationMs <= 0L -> "Priming" to VideoBufferColors.WarningAmber
        else -> "Healthy" to VideoBufferColors.AccentGreen
    }

    val statusValueText = when {
        telemetry.bufferState == 3 -> "ERROR"
        isExporting -> "EXPORTING"
        isActive -> "ACTIVE"
        else -> "INACTIVE"
    }

    val statusValueColor = when {
        telemetry.bufferState == 3 -> VideoBufferColors.RecordingRed
        isExporting -> VideoBufferColors.WarningAmber
        isActive -> VideoBufferColors.AccentGreen
        else -> VideoBufferColors.TextSecondary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ObsPanel(
            title = "Buffer Status",
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            Text(
                text = statusValueText,
                color = statusValueColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
            )
            Spacer(modifier = Modifier.height(8.dp))
            StatLine(
                label = "Buffered",
                value = "${formatDurationSec(telemetry.durationMs)} / ${targetDurationSec}s",
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Health",
                    color = VideoBufferColors.TextSecondary,
                    fontSize = 12.sp,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(healthColor),
                    )
                    Text(
                        text = healthText,
                        color = healthColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        ObsPanel(
            title = "Memory Usage",
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            Text(
                text = formatBytes(telemetry.totalBytes),
                color = VideoBufferColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
            )
            Spacer(modifier = Modifier.height(8.dp))
            StatLine(
                label = "Segments",
                value = "${telemetry.segmentCount}",
            )
            Spacer(modifier = Modifier.height(6.dp))
            StatLine(
                label = "Disk Free",
                value = if (telemetry.availableStorageBytes > 0L) {
                    formatBytes(telemetry.availableStorageBytes)
                } else {
                    "—"
                },
                valueColor = if (lowStorage) VideoBufferColors.WarningAmber else VideoBufferColors.TextPrimary,
            )
        }
    }
}

@Composable
private fun BufferControlsPanel(
    isRecording: Boolean,
    isExporting: Boolean,
    durationMs: Long,
    targetDurationSec: Int,
    onSaveReplay: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    exportMessage: String?,
) {
    val targetMs = (targetDurationSec * 1000L).coerceAtLeast(1000L)
    val rawProgress = (durationMs.toFloat() / targetMs.toFloat()).coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = tween(durationMillis = 250),
        label = "bufferFillProgress",
    )

    val canSaveClip = isRecording && !isExporting && durationMs > 0L

    ObsPanel(
        title = "Buffer Controls",
        headerTrailing = {
            Text(
                text = "${formatDurationSec(durationMs)} / ${targetDurationSec}s",
                color = if (isRecording) VideoBufferColors.AccentGreen else VideoBufferColors.TextSecondary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
            )
        },
    ) {
        // Buffer duration capacity indicator.
        LinearProgressIndicator(
            progress = { animatedProgress },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = if (isRecording) VideoBufferColors.AccentGreen else VideoBufferColors.TextMuted,
            trackColor = VideoBufferColors.SurfaceSecondary,
        )

        Spacer(modifier = Modifier.height(14.dp))

        // Primary prominent Save Clip CTA.
        Button(
            onClick = onSaveReplay,
            enabled = canSaveClip,
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp),
            shape = RoundedCornerShape(6.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = VideoBufferColors.AccentGreen,
                contentColor = VideoBufferColors.OnAccentGreen,
                disabledContainerColor = VideoBufferColors.SurfaceSecondary,
                disabledContentColor = VideoBufferColors.TextMuted,
            ),
        ) {
            if (isExporting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = VideoBufferColors.AccentGreen,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Saving Clip…",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Bookmark,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Save Clip",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Start / Stop buffer toggle.
        OutlinedButton(
            onClick = if (isRecording) onStopRecording else onStartRecording,
            enabled = !isExporting,
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(
                1.dp,
                if (isRecording) VideoBufferColors.RecordingRed.copy(alpha = 0.65f) else VideoBufferColors.Border,
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = VideoBufferColors.SurfaceSecondary,
                contentColor = if (isRecording) VideoBufferColors.RecordingRed else VideoBufferColors.TextPrimary,
                disabledContentColor = VideoBufferColors.TextMuted,
            ),
        ) {
            Icon(
                imageVector = if (isRecording) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isRecording) "Stop Buffer" else "Start Buffer",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (exportMessage != null) {
            Spacer(modifier = Modifier.height(12.dp))
            val isError = exportMessage.startsWith("Error", ignoreCase = true) ||
                exportMessage.contains("failed", ignoreCase = true) ||
                exportMessage.contains("Insufficient", ignoreCase = true)
            val isSuccess = exportMessage.startsWith("Saved", ignoreCase = true)

            val borderColor = when {
                isError -> VideoBufferColors.RecordingRed.copy(alpha = 0.7f)
                isSuccess -> VideoBufferColors.AccentGreen.copy(alpha = 0.7f)
                else -> VideoBufferColors.Border
            }
            val textColor = when {
                isError -> VideoBufferColors.RecordingRed
                isSuccess -> VideoBufferColors.AccentGreen
                else -> VideoBufferColors.TextSecondary
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(4.dp),
                color = VideoBufferColors.SurfaceSecondary,
                border = BorderStroke(1.dp, borderColor),
            ) {
                Text(
                    text = exportMessage,
                    color = textColor,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun BatteryOptimizationWarningPanel(
    onDisableBatteryOptimization: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = VideoBufferColors.Panel,
        border = BorderStroke(1.dp, VideoBufferColors.WarningAmber.copy(alpha = 0.65f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VideoBufferColors.SurfaceSecondary)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = VideoBufferColors.WarningAmber,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "BACKGROUND PROTECTION",
                    color = VideoBufferColors.WarningAmber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                )
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = VideoBufferColors.WarningAmber.copy(alpha = 0.25f),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Some Android systems may stop VideoBuffer in the background while you use other apps, causing sudden buffer stops. Disable battery saving for this app to keep buffering stable.",
                    color = VideoBufferColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )

                OutlinedButton(
                    onClick = onDisableBatteryOptimization,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, VideoBufferColors.WarningAmber.copy(alpha = 0.7f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = VideoBufferColors.SurfaceSecondary,
                        contentColor = VideoBufferColors.WarningAmber,
                    ),
                ) {
                    Text(
                        text = "Disable Battery Saving",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun PerformanceInfoPanel(
    isRecording: Boolean,
    isExporting: Boolean,
    telemetry: BufferTelemetry,
    settings: RecordingSettings,
    encoderSize: EncoderSize,
) {
    val encodingStatus = when {
        telemetry.bufferState == 3 -> "Error"
        isExporting || telemetry.bufferState == 2 -> "Exporting"
        isRecording || telemetry.bufferState == 1 -> "Encoding"
        else -> "Standby"
    }

    val encodingColor = when (encodingStatus) {
        "Error" -> VideoBufferColors.RecordingRed
        "Exporting" -> VideoBufferColors.WarningAmber
        "Encoding" -> VideoBufferColors.AccentGreen
        else -> VideoBufferColors.TextSecondary
    }

    ObsPanel(title = "Performance Information") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MetricCell(
                    label = "Encoding Status",
                    value = encodingStatus,
                    valueColor = encodingColor,
                    modifier = Modifier.weight(1f),
                )
                MetricCell(
                    label = "Video Resolution",
                    value = "${encoderSize.width}×${encoderSize.height}",
                    modifier = Modifier.weight(1f),
                )
            }

            HorizontalDivider(thickness = 1.dp, color = VideoBufferColors.Divider)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MetricCell(
                    label = "Target FPS",
                    value = "${settings.fps} fps",
                    modifier = Modifier.weight(1f),
                )
                MetricCell(
                    label = "Buffer Duration",
                    value = formatDurationSec(telemetry.durationMs),
                    modifier = Modifier.weight(1f),
                )
            }

            HorizontalDivider(thickness = 1.dp, color = VideoBufferColors.Divider)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MetricCell(
                    label = "GOP Segments",
                    value = "${telemetry.segmentCount}",
                    modifier = Modifier.weight(1f),
                )
                MetricCell(
                    label = "Video Bitrate",
                    value = "${settings.bitrateMbps} Mbps",
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun StatLine(
    label: String,
    value: String,
    valueColor: Color = VideoBufferColors.TextPrimary,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = VideoBufferColors.TextSecondary,
            fontSize = 12.sp,
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun MetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = VideoBufferColors.TextPrimary,
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            color = VideoBufferColors.TextSecondary,
            fontSize = 11.sp,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            color = valueColor,
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private fun formatDurationSec(durationMs: Long): String {
    val safeMs = durationMs.coerceAtLeast(0L)
    return String.format(Locale.US, "%.1fs", safeMs / 1000.0)
}

private fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f GB", safe / (1024.0 * 1024.0 * 1024.0))
        safe >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
        safe >= 1024L -> String.format(Locale.US, "%.0f KB", safe / 1024.0)
        else -> "$safe B"
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF17191D)
@Composable
private fun MainScreenPreview() {
    InstantReplayTheme {
        MainScreen(
            isRecording = true,
            isExporting = false,
            telemetry = BufferTelemetry(
                bufferState = 1,
                durationMs = 24_600L,
                segmentCount = 12,
                totalBytes = 18L * 1024L * 1024L,
                availableStorageBytes = 42L * 1024L * 1024L * 1024L,
            ),
            settings = RecordingSettings(
                resolutionPreset = ResolutionPreset.P720,
                fps = 30,
                bitrateMbps = 8,
                durationSec = 60,
            ),
            encoderSize = EncoderSize(1554, 720),
            isBatteryOptimizationDisabled = false,
            onDisableBatteryOptimization = {},
            onStartRecording = {},
            onStopRecording = {},
            onSaveReplay = {},
            exportMessage = null,
        )
    }
}
