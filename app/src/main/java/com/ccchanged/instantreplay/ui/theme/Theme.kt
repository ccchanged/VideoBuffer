package com.ccchanged.instantreplay.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * OBS Studio–inspired dark color palette for VideoBuffer.
 */
object VideoBufferColors {
    val Background = Color(0xFF17191D)
    val Panel = Color(0xFF22252B)
    val SurfaceSecondary = Color(0xFF252930)
    val Border = Color(0xFF323741)
    val Divider = Color(0xFF2C3039)

    val AccentGreen = Color(0xFF53D68B)
    val OnAccentGreen = Color(0xFF0B1F14)

    val TextPrimary = Color(0xFFF0F2F5)
    val TextSecondary = Color(0xFF9AA3B2)
    val TextMuted = Color(0xFF6E7787)

    val RecordingRed = Color(0xFFE5534B)
    val WarningAmber = Color(0xFFE0A94F)
}

private val VideoBufferDarkScheme = darkColorScheme(
    primary = VideoBufferColors.AccentGreen,
    onPrimary = VideoBufferColors.OnAccentGreen,
    primaryContainer = VideoBufferColors.SurfaceSecondary,
    onPrimaryContainer = VideoBufferColors.AccentGreen,
    secondary = VideoBufferColors.TextSecondary,
    onSecondary = VideoBufferColors.Background,
    secondaryContainer = VideoBufferColors.SurfaceSecondary,
    onSecondaryContainer = VideoBufferColors.TextPrimary,
    background = VideoBufferColors.Background,
    onBackground = VideoBufferColors.TextPrimary,
    surface = VideoBufferColors.Panel,
    onSurface = VideoBufferColors.TextPrimary,
    surfaceContainer = VideoBufferColors.Panel,
    surfaceVariant = VideoBufferColors.SurfaceSecondary,
    onSurfaceVariant = VideoBufferColors.TextSecondary,
    outline = VideoBufferColors.Border,
    outlineVariant = VideoBufferColors.Divider,
    error = VideoBufferColors.RecordingRed,
    onError = VideoBufferColors.TextPrimary,
)

private val VideoBufferTypography = Typography(
    titleMedium = TextStyle(
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp,
        color = VideoBufferColors.TextPrimary,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        color = VideoBufferColors.TextSecondary,
    ),
    bodyMedium = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.Normal,
        color = VideoBufferColors.TextPrimary,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Normal,
        color = VideoBufferColors.TextSecondary,
    ),
)

@Composable
fun InstantReplayTheme(
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            val barColor = VideoBufferColors.Background.toArgb()
            @Suppress("DEPRECATION")
            window.statusBarColor = barColor
            @Suppress("DEPRECATION")
            window.navigationBarColor = barColor
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
    }

    MaterialTheme(
        colorScheme = VideoBufferDarkScheme,
        typography = VideoBufferTypography,
        content = content,
    )
}
