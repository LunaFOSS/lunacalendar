package com.lunacalendar.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.R
import com.lunacalendar.app.model.*
import com.lunacalendar.core.Event

// Each vector includes its own whitespace within the same 8dp square.
// Use the same artwork in the calendar, settings preview and RemoteViews.
internal val MarkerKind.dateSymbol get() = when (this) {
    MarkerKind.SYSTEM -> R.drawable.widget_dot
    MarkerKind.PRIVATE -> R.drawable.widget_dot_square
    MarkerKind.ENCRYPTED -> R.drawable.widget_dot_lock
    MarkerKind.HOLIDAY -> R.drawable.widget_dot_star
}

@Composable
internal fun DateMarkers(events: List<Event>, markers: EventMarkers) {
    Row(Modifier.fillMaxWidth().height(12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        if (events.isEmpty()) return@Row
        val lock = markers.style(MarkerKind.ENCRYPTED) == MarkerStyle.FULL_ICONS && events.any { it.encrypted }
        val person = markers.style(MarkerKind.PRIVATE) == MarkerStyle.FULL_ICONS && events.any { it.isPrivate }
        if (person) FullDayIcon(MarkerKind.PRIVATE)
        if (lock) FullDayIcon(MarkerKind.ENCRYPTED)
        val slots = if (events.any { markers.dotKind(it.markerKind) != MarkerKind.SYSTEM }) 4 else 3
        val limit = slots - (if (person) 1 else 0) - (if (lock) 1 else 0)
        for (event in events.visibleDots(limit) { markers.dotKind(it.markerKind) }) {
            DayDot(markers.dotKind(event.markerKind), event.displayColor())
        }
    }
}

@Composable
internal fun FullDayIcon(kind: MarkerKind) {
    val icon = if (kind == MarkerKind.ENCRYPTED) R.drawable.widget_lock else R.drawable.widget_person
    Icon(painterResource(icon), null, Modifier.size(8.dp), tint = MaterialTheme.colorScheme.onSurface)
}

@Composable
internal fun DayDot(kind: MarkerKind, color: Color) {
    Icon(painterResource(kind.dateSymbol), null, Modifier.size(8.dp), tint = color.markerInk())
}
