package com.ccchanged.instantreplay.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccchanged.instantreplay.ui.theme.VideoBufferColors

enum class AppDestination(
    val label: String,
    val icon: ImageVector,
) {
    Record(label = "Record", icon = Icons.Rounded.FiberManualRecord),
    Settings(label = "Settings", icon = Icons.Rounded.Settings),
}

/**
 * Custom two-segment connected pill navigation bar for VideoBuffer.
 *
 * One continuous pill container split into two flush equal-width segments
 * with a sliding muted-green selection background.
 */
@Composable
fun VideoBufferBottomBar(
    selected: AppDestination,
    onSelect: (AppDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val destinations = AppDestination.entries
    val selectedIndex = destinations.indexOf(selected).coerceAtLeast(0)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(VideoBufferColors.Background)
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp)
                .height(50.dp),
            shape = CircleShape,
            color = VideoBufferColors.Panel,
            border = BorderStroke(1.dp, VideoBufferColors.Border),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape),
            ) {
                val segmentWidth = maxWidth / destinations.size
                val indicatorOffset by animateDpAsState(
                    targetValue = segmentWidth * selectedIndex,
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                    label = "pillIndicatorOffset",
                )

                // Thin center divider beneath the active segment highlight.
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(VideoBufferColors.Border),
                )

                // Connected rectangular selection fill clipped by outer pill shape.
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(segmentWidth)
                        .fillMaxHeight()
                        .background(VideoBufferColors.AccentGreen),
                )

                Row(modifier = Modifier.fillMaxSize()) {
                    destinations.forEach { destination ->
                        val isSelected = destination == selected
                        val contentColor by animateColorAsState(
                            targetValue = if (isSelected) {
                                VideoBufferColors.OnAccentGreen
                            } else {
                                VideoBufferColors.TextSecondary
                            },
                            animationSpec = tween(durationMillis = 180),
                            label = "segmentContentColor",
                        )

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    role = Role.Tab,
                                    onClick = { onSelect(destination) },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            ) {
                                Icon(
                                    imageVector = destination.icon,
                                    contentDescription = null,
                                    tint = contentColor,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = destination.label,
                                    color = contentColor,
                                    fontSize = 14.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
