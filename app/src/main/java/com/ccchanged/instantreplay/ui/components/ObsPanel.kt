package com.ccchanged.instantreplay.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccchanged.instantreplay.ui.theme.VideoBufferColors

/**
 * Compact OBS-inspired dock panel with subtle 1dp border and optional header.
 */
@Composable
fun ObsPanel(
    modifier: Modifier = Modifier,
    title: String? = null,
    headerTrailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = VideoBufferColors.Panel,
        border = BorderStroke(1.dp, VideoBufferColors.Border),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (title != null || headerTrailing != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(VideoBufferColors.SurfaceSecondary)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (title != null) {
                        Text(
                            text = title.uppercase(),
                            color = VideoBufferColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.8.sp,
                        )
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }
                    if (headerTrailing != null) {
                        headerTrailing()
                    }
                }
                HorizontalDivider(
                    thickness = 1.dp,
                    color = VideoBufferColors.Divider,
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                content = content,
            )
        }
    }
}
