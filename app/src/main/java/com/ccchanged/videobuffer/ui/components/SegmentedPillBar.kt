package com.ccchanged.videobuffer.ui.components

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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccchanged.videobuffer.ui.theme.VideoBufferColors

data class PillSegment<T>(
    val value: T,
    val label: String,
    val icon: ImageVector? = null,
)

/**
 * Connected pill-shaped segmented selector shared by bottom navigation and settings tabs.
 *
 * One continuous pill container split into flush equal-width segments with a sliding
 * muted-green active highlight.
 */
@Composable
fun <T> SegmentedPillBar(
    segments: List<PillSegment<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp,
    iconSize: Dp = 16.dp,
    fontSize: TextUnit = 13.sp,
) {
    if (segments.isEmpty()) return
    val selectedIndex = segments.indexOfFirst { it.value == selected }.coerceAtLeast(0)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        shape = CircleShape,
        color = VideoBufferColors.Panel,
        border = BorderStroke(1.dp, VideoBufferColors.Border),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape),
        ) {
            val segmentWidth = maxWidth / segments.size
            val indicatorOffset by animateDpAsState(
                targetValue = segmentWidth * selectedIndex,
                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                label = "pillIndicatorOffset",
            )

            // Thin vertical dividers between segments beneath the active highlight.
            for (i in 1 until segments.size) {
                Box(
                    modifier = Modifier
                        .offset(x = segmentWidth * i)
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(VideoBufferColors.Border),
                )
            }

            // Connected rectangular selection fill clipped by the outer pill shape.
            Box(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(segmentWidth)
                    .fillMaxHeight()
                    .background(VideoBufferColors.AccentGreen),
            )

            Row(modifier = Modifier.fillMaxSize()) {
                segments.forEach { segment ->
                    val isSelected = segment.value == selected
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
                                onClick = { onSelect(segment.value) },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            if (segment.icon != null) {
                                Icon(
                                    imageVector = segment.icon,
                                    contentDescription = null,
                                    tint = contentColor,
                                    modifier = Modifier.size(iconSize),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text(
                                text = segment.label,
                                color = contentColor,
                                fontSize = fontSize,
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
