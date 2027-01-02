/*
 * SPDX-FileCopyrightText: crDroid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.crdroid.themestore.clock

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.crdroid.themestore.R
import kotlinx.coroutines.delay

private const val PREFS = "clock_style"
private const val KEY_DRAGGED = "dragged"
private const val INTRO_MS = 1800L

// Where the clock is, as fractions of the preview.
internal class ClockBounds(val rect: Rect, val large: Boolean)

// Whether a clock was ever dragged, which ends the hint.
internal fun wasDragged(context: Context) =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DRAGGED, false)

internal fun setDragged(context: Context) =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putBoolean(KEY_DRAGGED, true).apply()

// Where a clock stops: its start, center or end as 0, 0.5 or 1. Null in between.
internal class ClockStops(val x: Float?, val y: Float?)

internal fun clockStops(x: Float, y: Float, large: Boolean): ClockStops {
    val stops = listOf(0f, 0.5f, 1f)
    return if (large) {
        ClockStops(stops.find { it == (x + 1f) / 2f }, stops.find { it == (y + 1f) / 2f })
    } else {
        ClockStops(stops.find { it == x }, y.takeIf { it == 0f || it == 1f })
    }
}

/** Shows that the clock can be dragged. [stops] is null unless it is being dragged. */
@Composable
internal fun BoxScope.ClockDragOverlay(
    bounds: ClockBounds?,
    stops: ClockStops?,
    showHint: Boolean,
) {
    var intro by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(bounds != null) {
        if (bounds == null) return@LaunchedEffect
        delay(INTRO_MS)
        intro = false
    }
    val alpha by animateFloatAsState(
        targetValue = if (bounds != null && (intro || stops != null)) 1f else 0f,
        label = "ClockOutline",
    )
    val guideColor = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize().clip(RoundedCornerShape(24.dp))) {
        if (bounds == null || alpha == 0f) return@Canvas
        val inset = 4.dp.toPx()
        val clock = Rect(
            bounds.rect.left * size.width,
            bounds.rect.top * size.height,
            bounds.rect.right * size.width,
            bounds.rect.bottom * size.height,
        )
        stops?.x?.let {
            val fraction = if (layoutDirection == LayoutDirection.Rtl) 1f - it else it
            val x = clock.left + clock.width * fraction
            drawGuide(guideColor, Offset(x, 0f), Offset(x, size.height))
        }
        stops?.y?.let {
            val y = clock.top + clock.height * it
            drawGuide(guideColor, Offset(0f, y), Offset(size.width, y))
        }
        val outline = clock.inflate(inset)
        // Visible on light and dark wallpapers
        drawOutline(outline, Color.Black.copy(alpha = 0.3f * alpha), 3.dp.toPx())
        drawOutline(outline, Color.White.copy(alpha = alpha), 1.5.dp.toPx())
    }
    AnimatedVisibility(
        visible = showHint && bounds != null,
        modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.OpenWith, null, Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.themestore_clock_drag_hint),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun DrawScope.drawOutline(rect: Rect, color: Color, width: Float) = drawRoundRect(
    color = color,
    topLeft = rect.topLeft,
    size = Size(rect.width, rect.height),
    cornerRadius = CornerRadius(12.dp.toPx()),
    style = Stroke(width),
)

private fun DrawScope.drawGuide(color: Color, start: Offset, end: Offset) = drawLine(
    color = color,
    start = start,
    end = end,
    strokeWidth = 1.5.dp.toPx(),
    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
)
