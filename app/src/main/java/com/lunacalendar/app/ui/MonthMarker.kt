package com.lunacalendar.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.lunacalendar.app.model.MarkerKind
import com.lunacalendar.app.model.MarkerStyle
import com.lunacalendar.core.EventStorage

// The wrapping pass and the actual chip must round each inset separately, just
// like Compose. A lock or corner symbol only uses space on the first row.
internal enum class MonthMarker(
    val start: Dp = 2.dp, val end: Dp = 2.dp,
    val iconSize: Dp = 0.dp, val gap: Dp = 0.dp, val corner: Dp = 0.dp,
) {
    NONE,
    ICON(iconSize = 11.dp, gap = 1.dp),
    SMALL_LOCK(iconSize = 8.dp),
    LINE(start = 5.5.dp),
    DASHES(start = 3.6.dp, end = 1.4.dp),
    DOT(corner = 4.dp),
    BADGE(corner = 8.dp),
    OUTLINE(3.5.dp, 3.5.dp),
    INSET(4.dp, 4.dp),
    STRIPES;

    fun titleInsets(density: Density, showTime: Boolean): Int = with(density) {
        2 * 1.5.dp.roundToPx() + start.roundToPx() + end.roundToPx() +
            if (showTime) 0 else iconSize.roundToPx() + gap.roundToPx() + corner.roundToPx()
    }
}

internal fun monthMarker(kind: MarkerKind, style: MarkerStyle): MonthMarker {
    if (kind == MarkerKind.SYSTEM) return MonthMarker.NONE
    return when (style) {
        MarkerStyle.COMPACT -> when (kind) {
            MarkerKind.PRIVATE -> MonthMarker.LINE
            MarkerKind.ENCRYPTED -> MonthMarker.SMALL_LOCK
            else -> MonthMarker.DASHES
        }
        MarkerStyle.FULL_ICONS -> MonthMarker.ICON
        MarkerStyle.CORNERS -> if (kind == MarkerKind.PRIVATE) MonthMarker.DOT else MonthMarker.BADGE
        MarkerStyle.BACKGROUNDS -> when (kind) {
            MarkerKind.PRIVATE -> MonthMarker.OUTLINE
            MarkerKind.ENCRYPTED -> MonthMarker.INSET
            else -> MonthMarker.STRIPES
        }
        MarkerStyle.HIDDEN -> MonthMarker.NONE
    }
}

private fun DrawScope.drawMarker(marker: MonthMarker, color: Color, ink: Color) {
    fun leading(offset: Dp) = if (layoutDirection == LayoutDirection.Ltr) offset.toPx() else size.width - offset.toPx()
    when (marker) {
        MonthMarker.LINE -> {
            val x = leading(2.8.dp)
            drawLine(ink, Offset(x, 2.dp.toPx()), Offset(x, size.height - 2.dp.toPx()), 1.7.dp.toPx())
        }
        MonthMarker.DASHES -> {
            val x = leading(1.8.dp)
            var y = 2.dp.toPx()
            while (y < size.height - 2.dp.toPx()) {
                drawLine(ink, Offset(x, y), Offset(x, minOf(y + 3.dp.toPx(), size.height - 2.dp.toPx())), 1.5.dp.toPx())
                y += 5.dp.toPx()
            }
        }
        MonthMarker.OUTLINE, MonthMarker.INSET -> {
            val outline = marker == MonthMarker.OUTLINE
            val inset = if (outline) .75.dp.toPx() else 2.dp.toPx()
            drawRoundRect(if (outline) color else ink, Offset(inset, inset),
                Size((size.width - 2 * inset).coerceAtLeast(0f), (size.height - 2 * inset).coerceAtLeast(0f)),
                cornerRadius = CornerRadius(4.dp.toPx() - inset), style = Stroke(if (outline) 2 * inset else 1.dp.toPx()))
        }
        MonthMarker.STRIPES -> {
            // Shade away from the title color to keep the letters legible.
            val stripe = (if (ink == Color.Black) Color.White else Color.Black).copy(alpha = .24f)
            drawHolidayStripes(stripe)
        }
        else -> Unit
    }
}

internal fun DrawScope.drawHolidayStripes(stripe: Color) {
    val gap = 6.dp.toPx()
    val width = 1.5.dp.toPx()
    var x = 0f
    while (x < size.width + size.height) {
        drawLine(stripe, Offset(x, 0f), Offset(x - size.height, size.height), width)
        x += gap
    }
}

@Composable
internal fun MarkerSample(
    kind: MarkerKind, style: MarkerStyle, title: String, color: Color, modifier: Modifier = Modifier,
) {
    MonthChip(kind, monthMarker(kind, style), title, color, null, false,
        MaterialTheme.typography.labelSmall.copy(lineHeight = 14.sp), modifier.heightIn(min = 20.dp))
}

@Composable
internal fun MonthChip(
    kind: MarkerKind, marker: MonthMarker, title: String, color: Color, time: String?, wrap: Boolean,
    style: TextStyle, modifier: Modifier, open: (() -> Unit)? = null,
) {
    val outline = marker == MonthMarker.OUTLINE
    val background = if (outline) lerp(MaterialTheme.colorScheme.surface, color, .09f) else color
    val ink = if (background.luminance() > .18f) Color.Black else Color.White
    val borderColor = if (outline) color.markerInk() else color
    val action = if (open == null) Modifier else Modifier.clickable(onClick = open).semantics {
        // Changing the visual marker never removes this information from TalkBack.
        if (kind != MarkerKind.SYSTEM) contentDescription = kind.label
    }
    Box(modifier.padding(horizontal = 1.5.dp, vertical = 1.dp).clip(RoundedCornerShape(4.dp))
        .background(background).drawBehind { drawMarker(marker, borderColor, ink) }.then(action)) {
        Column(Modifier.align(Alignment.CenterStart)
            .padding(start = marker.start, end = marker.end, top = 2.dp, bottom = 2.dp)) {
            Row(Modifier.padding(end = marker.corner), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(marker.gap)) {
                if (marker.iconSize > 0.dp) {
                    val icon = when {
                        marker == MonthMarker.SMALL_LOCK -> Icons.Filled.Lock
                        kind == MarkerKind.PRIVATE -> EventStorage.PRIVATE.icon
                        kind == MarkerKind.ENCRYPTED -> EventStorage.ENCRYPTED.icon
                        else -> Icons.Outlined.Celebration
                    }
                    Icon(icon, null, Modifier.size(marker.iconSize), tint = ink)
                }
                if (time != null) Text(time, color = ink, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1,
                    style = MaterialTheme.typography.bodySmall)
                else ChipTitle(title, ink, wrap, style)
            }
            if (time != null) ChipTitle(title, ink, wrap, style)
        }
        if (marker.corner > 0.dp) {
            val spot = Modifier.align(Alignment.TopEnd).padding(top = 1.dp, end = 1.dp).size(marker.corner)
            if (marker == MonthMarker.DOT) Box(spot.drawBehind { drawCircle(ink) })
            else Icon(if (kind == MarkerKind.HOLIDAY) Icons.Filled.Star else Icons.Filled.Lock, null, spot, tint = ink)
        }
    }
}

@Composable
private fun ChipTitle(title: String, ink: Color, wrap: Boolean, style: TextStyle) {
    Text(title, color = ink, style = style, maxLines = if (wrap) 2 else 1, overflow = TextOverflow.Ellipsis)
}
