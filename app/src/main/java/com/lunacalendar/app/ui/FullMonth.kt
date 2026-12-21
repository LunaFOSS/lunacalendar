package com.lunacalendar.app.ui

import android.text.format.DateFormat
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.model.markerKind
import com.lunacalendar.core.Event
import java.text.BreakIterator
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.ceil

internal data class MonthBar(val event: Event, val days: IntRange, val lane: Int)

internal fun weekBars(week: List<LocalDate>, schedule: Map<LocalDate, List<Event>>): List<MonthBar> {
    // Keep each occurrence in one lane across the week, clipped at the week boundaries.
    val spans = linkedMapOf<Event, IntRange>()
    week.forEachIndexed { index, date ->
        schedule[date].orEmpty().forEach { event ->
            spans[event] = (spans[event]?.first ?: index)..index
        }
    }
    val occupied = mutableListOf<BooleanArray>()
    return spans.entries.sortedByDescending { it.value.last - it.value.first }.map { (event, days) ->
        val lane = occupied.indexOfFirst { row -> days.none { row[it] } }.let {
            if (it >= 0) it else occupied.size.also { occupied.add(BooleanArray(7)) }
        }
        days.forEach { occupied[lane][it] = true }
        MonthBar(event, days, lane)
    }
}

private data class PlacedBar(
    val bar: MonthBar, val top: Dp, val height: Dp, val showTime: Boolean, val wrap: Boolean, val marker: MonthMarker,
)

private fun Density.placeBars(
    bars: List<MonthBar>, cellWidth: Dp, room: Int, compact: Int, line: Int,
    measurer: TextMeasurer, style: TextStyle, wrapTitles: Boolean, markers: EventMarkers,
): List<PlacedBar> {
    // Reserve a compact title for every visible entry below each span. A long event can
    // cross columns of different heights, so the tallest stack under the span sets its limit.
    val below = IntArray(bars.size)
    val used = IntArray(7)
    for (i in bars.indices.reversed()) {
        val days = bars[i].days
        below[i] = days.maxOf { used[it] }
        days.forEach { used[it] = below[i] + compact }
    }
    used.fill(0)
    val breaks by lazy(LazyThreadSafetyMode.NONE) { BreakIterator.getLineInstance() }
    return bars.mapIndexed { i, bar ->
        val top = bar.days.maxOf { used[it] }
        val spare = room - top - compact - below[i]
        val showTime = !bar.event.allDay && cellWidth < 96.dp && spare >= line
        val base = if (showTime) compact + line else compact
        val kind = bar.event.markerKind
        val marker = monthMarker(kind, markers.style(kind))
        val wrap = if (wrapTitles && room - top - base - below[i] >= line) {
            val width = (cellWidth * bar.days.count()).roundToPx() - marker.titleInsets(this, showTime)
            val title = bar.event.monthTitle()
            val layout = measurer.measure(title, style, maxLines = 2,
                overflow = TextOverflow.Ellipsis, constraints = Constraints(maxWidth = width.coerceAtLeast(1)))
            // Allow an ellipsis on line two. Avoid splitting a long first word in the middle.
            layout.lineCount == 2 && breaks.apply { setText(title) }.isBoundary(layout.getLineStart(1))
        } else false
        val height = if (wrap) base + line else base
        bar.days.forEach { used[it] = top + height }
        PlacedBar(bar, top.toDp(), height.toDp(), showTime, wrap, marker)
    }
}

private fun Event.monthTitle() = title.ifBlank { "Untitled" }

@Composable
internal fun FullMonth(state: CalendarState, model: CalendarViewModel) {
    var details by remember(state.unlocked) { mutableStateOf<LocalDate?>(null) }
    val clock24 = DateFormat.is24HourFormat(LocalContext.current)
    val shortTime = remember(clock24) { DateTimeFormatter.ofPattern(if (clock24) "HH:mm" else "h:mm") }
    val shortHour = remember { DateTimeFormatter.ofPattern("h") }
    val weeks = remember(state.window) { state.window.days().toList().chunked(7) }
    val showWeeks = state.preferences.weekNumbers
    val selectedDay = state.selectedDay
    val today = state.visibleToday
    val gutter = if (showWeeks) WeekColumnWidth else 0.dp
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val titleStyle = MaterialTheme.typography.labelSmall.copy(lineHeight = 14.sp)
    Column(Modifier.fillMaxSize()) {
        Weekdays(state.preferences.firstDay, showWeeks)
        HorizontalDivider()
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val cellWidth = (maxWidth - gutter) / 7
            val line = with(density) { maxOf(11.dp.roundToPx(), ceil(14.sp.toPx()).toInt()) }
            val compact = with(density) { line + 2 * (1.dp.roundToPx() + 2.dp.roundToPx()) }
            val header = with(density) { (line.toDp() + 12.dp).coerceAtLeast(28.dp) }
            val rowHeight = with(density) { (maxHeight / weeks.size).coerceAtLeast(header + compact.toDp()) }
            val room = with(density) { rowHeight.roundToPx() - header.roundToPx() }
            val limit = (room / compact).coerceAtLeast(1)
            val wrapTitles = state.preferences.wrapMonthTitles
            val markers = state.preferences.eventMarkers
            val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f)
            val scroll = key(state.window) { rememberScrollState() }
            Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                weeks.forEach { week ->
                    val bars = remember(week, state.schedule) { weekBars(week, state.schedule) }
                    val placed = remember(bars, cellWidth, room, density, measurer, titleStyle, wrapTitles, markers) {
                        val visible = bars.filter { it.lane < limit }.sortedBy { it.lane }
                        density.placeBars(visible, cellWidth, room, compact, line, measurer, titleStyle, wrapTitles, markers)
                    }
                    Box(Modifier.fillMaxWidth().height(rowHeight).drawBehind {
                        val side = gutter.toPx()
                        for (i in 1..6) {
                            val fromStart = side + (size.width - side) * i / 7
                            val x = if (layoutDirection == LayoutDirection.Ltr) fromStart else size.width - fromStart
                            drawLine(grid, Offset(x, 0f), Offset(x, size.height))
                        }
                        drawLine(grid, Offset(0f, size.height - 1), Offset(size.width, size.height - 1))
                    }) {
                        Row(Modifier.fillMaxSize()) {
                            if (showWeeks) WeekNumber(week.first(), rowHeight, labelHeight = header)
                            week.forEachIndexed { index, date ->
                                val hidden = bars.count { it.lane >= limit && index in it.days }
                                val events = state.schedule[date].orEmpty()
                                val chosen = selectedDay == date
                                val colors = MaterialTheme.colorScheme
                                Row(Modifier.weight(1f).fillMaxHeight().combinedClickable(
                                    onLongClickLabel = "Add event", onLongClick = { model.new(date) },
                                    onClick = {
                                        model.select(date)
                                        if (events.isEmpty()) model.new(date) else details = date
                                    }
                                ).semantics {
                                    selected = chosen
                                    contentDescription = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))
                                }, horizontalArrangement = Arrangement.Center) {
                                    val shape = when {
                                        chosen -> Modifier.background(colors.primary, CircleShape)
                                        today == date -> Modifier.border(1.dp, colors.primary, CircleShape)
                                        else -> Modifier
                                    }
                                    Box(Modifier.padding(2.dp).size(header - 4.dp).then(shape),
                                        contentAlignment = Alignment.Center) {
                                        Text(date.dayOfMonth.toString(), style = MaterialTheme.typography.labelLarge,
                                            color = when {
                                                chosen -> colors.onPrimary
                                                date == today -> colors.primary
                                                date.month == state.date.month -> colors.onSurface
                                                else -> colors.onSurfaceVariant.copy(alpha = .62f)
                                            })
                                    }
                                    if (hidden > 0) Box(Modifier.height(header), contentAlignment = Alignment.Center) {
                                        Text("+$hidden", maxLines = 1, style = MaterialTheme.typography.labelSmall,
                                            color = colors.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        placed.forEach { (bar, top, height, showTime, wrap, marker) ->
                            val time = if (showTime) {
                                val start = bar.event.start
                                val format = if (!clock24 && start.minute == 0 && cellWidth < 52.dp) shortHour else shortTime
                                start.format(format) + if (clock24) "" else if (start.hour < 12) "a" else "p"
                            } else null
                            val event = bar.event
                            MonthChip(event.markerKind, marker, event.monthTitle(), event.displayColor(), time, wrap, titleStyle,
                                Modifier.offset(gutter + cellWidth * bar.days.first, header + top)
                                    .width(cellWidth * bar.days.count()).height(height)) { model.open(event) }
                        }
                    }
                }
            }
        }
    }
    details?.let { day ->
        val clock = if (clock24) "HH:mm" else "h:mm a"
        val time = remember(clock) { DateTimeFormatter.ofPattern(clock) }
        Dialog(onDismissRequest = { details = null }) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(day.format(DateTimeFormatter.ofPattern("EEEE, MMM d")), Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium)
                        IconButton({ details = null; model.new(day) }) { Icon(Icons.Outlined.Add, "Add on $day") }
                    }
                    HorizontalDivider()
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(state.schedule[day].orEmpty()) { EventRow(it, day, time, state, model::open) }
                    }
                }
            }
        }
    }
}
