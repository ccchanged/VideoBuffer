package com.ccchanged.videobuffer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccchanged.videobuffer.ui.theme.VideoBufferColors

enum class AppDestination(
    val label: String,
    val icon: ImageVector,
) {
    Record(label = "Record", icon = Icons.Rounded.FiberManualRecord),
    Settings(label = "Settings", icon = Icons.Rounded.Settings),
}

/**
 * Custom two-segment connected pill navigation bar for VideoBuffer.
 */
@Composable
fun VideoBufferBottomBar(
    selected: AppDestination,
    onSelect: (AppDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val segments = remember {
        AppDestination.entries.map { PillSegment(value = it, label = it.label, icon = it.icon) }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(VideoBufferColors.Background)
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        SegmentedPillBar(
            segments = segments,
            selected = selected,
            onSelect = onSelect,
            modifier = Modifier.widthIn(max = 420.dp),
            height = 50.dp,
            iconSize = 18.dp,
            fontSize = 14.sp,
        )
    }
}
