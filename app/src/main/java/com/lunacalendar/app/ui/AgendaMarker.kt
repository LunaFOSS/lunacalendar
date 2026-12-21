package com.lunacalendar.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.MarkerKind
import com.lunacalendar.app.model.MarkerStyle
import com.lunacalendar.core.EventStorage

// A small symbol can disappear altogether when the event and surface are
// the same color. Leave the event color intact on the main calendar bar.
@Composable
internal fun Color.markerInk(): Color =
    markerInk(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.onSurface)

internal fun Color.markerInk(surface: Color, onSurface: Color): Color {
    val base = surface.luminance()
    val ink = luminance()
    val ratio = (maxOf(ink, base) + .05f) / (minOf(ink, base) + .05f)
    return if (ratio >= 2.5f) this else lerp(this, onSurface, .52f)
}

@Composable
private fun AgendaBar(kind: MarkerKind, compact: Boolean, color: Color) {
    val shape = RoundedCornerShape(2.dp)
    val edge = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .3f)
    val ink = color.markerInk()
    // Draw the lock into the whitespace beside the bar, keeping every title aligned.
    Box(Modifier.size(4.dp, 34.dp), contentAlignment = Alignment.Center) {
        when {
            !compact || kind == MarkerKind.SYSTEM -> Box(Modifier.fillMaxSize().background(color, shape).border(.5.dp, edge, shape))
            kind == MarkerKind.PRIVATE -> Row(Modifier.requiredWidth(6.dp).fillMaxHeight(),
                horizontalArrangement = Arrangement.SpaceBetween) {
                repeat(2) { Box(Modifier.width(2.dp).fillMaxHeight().background(ink, shape)) }
            }
            kind == MarkerKind.ENCRYPTED -> {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                    repeat(2) { Box(Modifier.fillMaxWidth().height(9.dp).background(ink, shape)) }
                }
                Icon(Icons.Filled.Lock, null, Modifier.requiredSize(14.dp), tint = ink)
            }
            else -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                repeat(4) { Box(Modifier.fillMaxWidth().height(5.5.dp).background(ink, shape)) }
            }
        }
    }
}

@Composable
private fun Modifier.agendaBackground(kind: MarkerKind, color: Color): Modifier {
    val shape = RoundedCornerShape(6.dp)
    val ink = color.markerInk()
    val clipped = clip(shape)
    return when (kind) {
        MarkerKind.PRIVATE -> clipped.border(1.5.dp, ink, shape)
        MarkerKind.ENCRYPTED -> clipped.background(ink.copy(alpha = .12f)).border(1.5.dp, ink, shape)
            .padding(3.dp).border(1.dp, ink, RoundedCornerShape(3.dp))
        MarkerKind.HOLIDAY -> clipped.background(ink.copy(alpha = .08f))
            .drawBehind { drawHolidayStripes(ink.copy(alpha = .15f)) }
        MarkerKind.SYSTEM -> this
    }
}

@Composable
internal fun AgendaLabel(kind: MarkerKind, style: MarkerStyle, color: Color, title: String,
    detail: String, modifier: Modifier = Modifier, sample: Boolean = false) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val field = style == MarkerStyle.BACKGROUNDS
    val padding = if (field && kind == MarkerKind.ENCRYPTED) 3.dp else 0.dp
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (!field) AgendaBar(kind, style == MarkerStyle.COMPACT, color)
        val box = if (field) Modifier.agendaBackground(kind, color) else Modifier
        Box(box.weight(1f).heightIn(min = 34.dp - padding * 2).padding(
            start = (if (field) 14.dp else 10.dp) - padding,
            end = if (field) 8.dp - padding else 0.dp,
            top = if (field) 6.dp - padding else 0.dp,
            bottom = if (field) 6.dp - padding else 0.dp
        ), contentAlignment = Alignment.CenterStart) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (style == MarkerStyle.FULL_ICONS && (kind == MarkerKind.PRIVATE || kind == MarkerKind.ENCRYPTED)) {
                        val storage = if (kind == MarkerKind.PRIVATE) EventStorage.PRIVATE else EventStorage.ENCRYPTED
                        Icon(storage.icon, null, Modifier.size(17.dp), tint = secondary)
                    }
                    Text(title, style = if (sample) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                        maxLines = if (sample) 1 else 2, overflow = TextOverflow.Ellipsis)
                }
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun AgendaEndMarker(kind: MarkerKind, style: MarkerStyle) {
    if (style != MarkerStyle.CORNERS) return
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
        if (kind == MarkerKind.PRIVATE) Box(Modifier.size(7.dp).background(tint, CircleShape))
        else Icon(if (kind == MarkerKind.HOLIDAY) Icons.Filled.Star else Icons.Filled.Lock, null,
            Modifier.size(16.dp), tint = tint)
    }
}
