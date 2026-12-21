package com.lunacalendar.app.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lunacalendar.app.model.markerKind
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.CalendarView
import com.lunacalendar.app.model.MonthAgenda
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun Agenda(state: CalendarState, model: CalendarViewModel) {
    val clock24 = DateFormat.is24HourFormat(LocalContext.current)
    val clock = remember(clock24) { DateTimeFormatter.ofPattern(if (clock24) "HH:mm" else "h:mm a") }
    val day = state.date
    val view = state.preferences.view
    val searching = state.query != null
    val entries = state.schedule[day].orEmpty()
    val list = rememberLazyListState()
    val week = view == CalendarView.WEEK && !searching
    val month = view == CalendarView.MONTH && !searching
    val range = state.agendaWindow
    val grouped = month && state.preferences.monthAgenda != MonthAgenda.DAY
    val days = if (week) range.days().toList() else state.schedule.keys.filter { it in range }.sorted()
    LaunchedEffect(day, view, state.query, range, state.preferences.monthAgenda, if (week) state.schedule else null, if (view == CalendarView.DAY) entries else null) {
        val index = when {
            week -> days.takeWhile { it < day }.sumOf { 1 + state.schedule[it].orEmpty().size }
            !searching && view == CalendarView.DAY -> {
                val first = entries.firstOrNull()
                if (first != null && (first.allDay || first.firstDay < day)) 0
                else ((first?.start?.hour ?: 9) - 1).coerceAtLeast(0)
            }
            else -> 0
        }
        list.scrollToItem(index)
    }

    Column(Modifier.fillMaxSize()) {
        if (!searching) {
            val last = range.until.minusDays(1)
            val label = if (week || view == CalendarView.AGENDA || grouped && last != day) {
                val short = DateTimeFormatter.ofPattern("MMM d")
                "${range.from.format(short)} – ${last.format(short)}"
            } else day.format(DateTimeFormatter.ofPattern("EEEE, MMM d"))
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
                .heightIn(min = 54.dp).padding(start = 18.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (month) {
                    var expanded by remember { mutableStateOf(false) }
                    val prefs = state.preferences
                    Box(Modifier.weight(1f)) {
                        Row(Modifier.heightIn(min = 48.dp).clickable(onClickLabel = "Month agenda") { expanded = true },
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium)
                            Icon(Icons.Outlined.ExpandMore, "Month agenda", Modifier.padding(start = 4.dp).size(18.dp))
                        }
                        ChoiceMenu(expanded, { expanded = false }) {
                            MonthAgenda.entries.forEach { choice ->
                                ChoiceItem(choice.label, choice == prefs.monthAgenda) {
                                    expanded = false
                                    model.setPreferences(prefs.copy(monthAgenda = choice))
                                }
                            }
                        }
                    }
                } else Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                FilledIconButton({ model.new() }) { Icon(Icons.Outlined.Add, "New event") }
            }
        }
        val empty = when {
            searching || grouped || view == CalendarView.AGENDA -> days.isEmpty()
            view == CalendarView.MONTH -> entries.isEmpty()
            else -> false
        }
        if (empty) {
            if (!state.loading) Text(if (searching) "No matches" else "No events",
                Modifier.padding(horizontal = 18.dp, vertical = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
            when {
                searching || week || grouped || view == CalendarView.AGENDA -> {
                    days.forEach { date ->
                        item {
                            Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).clickable { model.new(date) }
                                .padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(date.format(DateTimeFormatter.ofPattern("EEE, MMM d")), Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (date == state.today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                                Icon(Icons.Outlined.Add, "Add on $date", Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        items(state.schedule[date].orEmpty()) { EventRow(it, date, clock, state, model::open) }
                    }
                }
                view == CalendarView.DAY -> {
                    items(entries.filter { it.allDay || it.firstDay < day }) { EventRow(it, day, clock, state, model::open) }
                    for (hour in 0..23) {
                        item {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f))
                            Row(Modifier.fillMaxWidth().heightIn(min = 45.dp).clickable { model.new(day, hour) }
                                .padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(day.atTime(hour, 0).format(clock), style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        items(entries.filter { !it.allDay && it.firstDay == day && it.start.hour == hour }) {
                            EventRow(it, day, clock, state, model::open)
                        }
                    }
                }
                else -> items(entries) { EventRow(it, day, clock, state, model::open) }
            }
        }
    }
}

@Composable
internal fun EventRow(event: Event, date: LocalDate, clock: DateTimeFormatter,
    state: CalendarState, open: (Event) -> Unit) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val calendar = when {
        event.holidayKey != null -> state.preferences.holidays.find { it.key == event.holidayKey }?.name
        event.encrypted -> if (state.unlocked && event.importId != null)
            state.encryptedCalendars.find { it.id == event.importId }?.name else null
        event.isPrivate -> state.privateCalendars.find { it.id == event.calendarId }?.name
        state.accountCalendars.isNotEmpty() || state.calendars.size > 1 || (state.unlocked && state.encryptedCalendars.isNotEmpty()) ->
            state.calendars.find { it.id == event.calendarId }?.name
                ?: state.accountCalendars.find { it.id == event.calendarId }?.name
        else -> null
    }
    val detail = listOfNotNull(calendar, event.location.takeIf { it.isNotBlank() }).joinToString(" · ")
    Row(Modifier.fillMaxWidth().clickable { open(event) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.widthIn(min = 64.dp, max = 92.dp)) {
            val firstLine = when {
                event.holidayKey != null -> "Holiday"
                event.allDay -> "All day"
                date > event.firstDay -> event.firstDay.format(DateTimeFormatter.ofPattern("MMM d"))
                else -> event.start.format(clock)
            }
            Text(firstLine, style = MaterialTheme.typography.labelLarge)
            if (!event.allDay || event.lastDay > event.firstDay) {
                val end = if (event.lastDay > date || event.allDay)
                    event.lastDay.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT))
                    else event.end.format(clock)
                Text(end, style = MaterialTheme.typography.bodySmall, color = secondary)
            }
        }
        val kind = event.markerKind
        val description = if (event.encrypted || event.isPrivate) Modifier.semantics { contentDescription = kind.label }
            else Modifier
        val style = state.preferences.eventMarkers.style(kind)
        AgendaLabel(kind, style, event.displayColor(), event.title.ifBlank { "Untitled" },
            detail, Modifier.weight(1f).then(description))
        if (event.repeat != Repeat.NONE) Icon(Icons.Outlined.Repeat, "Repeats", Modifier.size(16.dp), tint = secondary)
        if (event.reminders.isNotEmpty()) Icon(Icons.Outlined.NotificationsNone, "Reminder", Modifier.size(16.dp), tint = secondary)
        AgendaEndMarker(kind, style)
    }
}
