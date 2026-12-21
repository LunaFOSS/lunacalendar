@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.lunacalendar.app.ui

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.RepeatRule
import com.lunacalendar.core.dayBit
import com.lunacalendar.core.validRepeat
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal fun Event.scheduleIssue(): String? {
    if (end <= start) return if (allDay) "End date precedes start" else "End must be after start"
    if (repeatUntil?.isBefore(firstDay) == true) return "Repeat ends before start"
    if (!validRepeat()) return "Check repeat settings"
    if (!allDay) {
        val rules = ZoneId.of(zoneId).rules
        if (rules.getValidOffsets(start).isEmpty() || rules.getValidOffsets(end).isEmpty()) {
            return "Time skipped in $zoneId"
        }
    }
    return null
}

internal fun Event.moveStart(to: LocalDateTime): Event {
    var rule = repeatRule
    val day = to.toLocalDate()
    if (rule.weekdays != 0 && rule.weekdays and day.dayOfWeek.dayBit == 0) {
        rule = rule.copy(weekdays = (rule.weekdays and firstDay.dayOfWeek.dayBit.inv()) or day.dayOfWeek.dayBit)
    }
    if (rule.monthOrdinal != 0) {
        val last = rule.monthOrdinal == -1 && day.plusWeeks(1).month != day.month
        rule = rule.copy(monthOrdinal = if (last) -1 else (day.dayOfMonth - 1) / 7 + 1)
    }
    // A saved occurrence can move past the original end. A single edit leaves the
    // master alone, while a wider edit must also include the new start.
    val until = repeatUntil?.let { if (id > 0L) maxOf(it, day) else it }
    return copy(start = to, end = to.plus(Duration.between(start, end)), repeatRule = rule, repeatUntil = until)
}

internal fun Event.asAllDay(): Event =
    copy(allDay = true, start = firstDay.atStartOfDay(), end = lastDay.plusDays(1).atStartOfDay())

internal fun Event.asTimed(previous: Event?): Event {
    val from = previous?.start?.toLocalTime() ?: LocalTime.of(9, 0)
    val to = previous?.end?.toLocalTime() ?: LocalTime.of(10, 0)
    val endDate = if (to == LocalTime.MIDNIGHT) end.toLocalDate() else lastDay
    return copy(allDay = false, start = firstDay.atTime(from), end = endDate.atTime(to),
        zoneId = previous?.zoneId ?: ZoneId.systemDefault().id)
}

@Composable
private fun Event.scheduleSummary(): String {
    val day = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    val time = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(LocalContext.current)) "HH:mm" else "h:mm a")
    val endDate = if (allDay) lastDay else end.toLocalDate()
    return buildString {
        append(day.format(firstDay))
        if (!allDay) append(" ${time.format(start)}")
        if (firstDay != endDate) append(" – ${day.format(endDate)}")
        if (!allDay) append(if (firstDay == endDate) " – ${time.format(end)}" else " ${time.format(end)}")
        if (repeat != Repeat.NONE) append(" · ${repeatLabel()}")
    }
}

@Composable
internal fun EventSchedule(
    sections: EventSections, event: Event, enabled: Boolean, toggleAllDay: () -> Unit, update: (Event) -> Unit,
) {
    EditorGroup {
        EditorHeading(Icons.Outlined.AccessTime, "Schedule", sections.schedule, "",
            { sections.schedule = !sections.schedule }) {
            Row(Modifier.heightIn(min = 48.dp).toggleable(
                value = event.allDay, enabled = enabled, role = Role.Switch,
                onValueChange = { toggleAllDay() }), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("All day", style = MaterialTheme.typography.bodyMedium)
                Switch(event.allDay, onCheckedChange = null, enabled = enabled)
            }
        }
        if (sections.schedule) {
            HorizontalDivider()
            TimingRows(event, enabled, update)
        } else {
            Text(event.scheduleSummary(), Modifier.fillMaxWidth().padding(bottom = 10.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun TimingRows(event: Event, enabled: Boolean, update: (Event) -> Unit) {
    var repeats by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(false) }
    val endDay = if (event.allDay) event.end.toLocalDate().minusDays(1) else event.end.toLocalDate()
    ScheduleDate("Start", event.firstDay, enabled,
        onDate = { update(event.moveStart(it.atTime(event.start.toLocalTime()))) }) {
        if (!event.allDay) ScheduleTime("Start time", event.start.toLocalTime(), enabled) {
            update(event.moveStart(event.firstDay.atTime(it)))
        }
    }
    ScheduleDate("End", endDay, enabled, onDate = {
        val end = if (event.allDay) it.plusDays(1).atStartOfDay() else it.atTime(event.end.toLocalTime())
        update(event.copy(end = end))
    }) {
        if (!event.allDay) ScheduleTime("End time", event.end.toLocalTime(), enabled) {
            update(event.copy(end = endDay.atTime(it)))
        }
    }
    if (!event.allDay) TimeZoneRow(event, enabled) { update(event.copy(zoneId = it)) }
    HorizontalDivider()
    Box {
        ChoiceRow(Icons.Outlined.Repeat, "Repeat", event.repeatLabel(), enabled) { repeats = true }
        ChoiceMenu(repeats, { repeats = false }) {
            val chosen = if (event.repeatRule != RepeatRule()) Repeat.CUSTOM else event.repeat
            for (option in Repeat.entries) {
                ChoiceItem(option.label(), chosen == option) {
                    repeats = false
                    if (option == Repeat.CUSTOM) custom = true
                    else update(event.copy(repeat = option, repeatRule = RepeatRule(),
                        excludedDates = if (option == Repeat.NONE) emptyList() else event.excludedDates,
                        repeatUntil = if (option == Repeat.NONE) null else event.repeatUntil))
                }
            }
        }
    }
    if (custom) CustomRepeat(event, { custom = false }) { custom = false; update(it) }
    val count = event.repeatRule.count
    if (count != null) {
        val end = if (count == 1) "After 1 occurrence" else "After $count occurrences"
        ChoiceRow(Icons.Outlined.Repeat, "Ends", end, enabled) { custom = true }
    } else if (event.repeat != Repeat.NONE && event.repeat != Repeat.CUSTOM) {
        ScheduleDate("Until", event.repeatUntil, enabled, fallback = event.firstDay,
            onDate = { update(event.copy(repeatUntil = it)) }) {
            if (enabled && event.repeatUntil != null) {
                IconButton(onClick = { update(event.copy(repeatUntil = null)) }) {
                    Icon(Icons.Outlined.Close, "Clear end date", Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
internal fun ScheduleDate(
    label: String,
    day: LocalDate?,
    enabled: Boolean,
    fallback: LocalDate = requireNotNull(day),
    onDate: (LocalDate) -> Unit,
    trailing: @Composable () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled) { open = true },
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            Text(day?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) ?: "No end",
                color = MaterialTheme.colorScheme.primary)
        }
        trailing()
    }
    if (open) {
        val date = day ?: fallback
        val state = rememberDatePickerState(
            initialSelectedDateMillis = date.toEpochDay() * 86_400_000L,
            yearRange = minOf(date.year, 1900)..maxOf(date.year, 2100),
        )
        DatePickerDialog(onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { onDate(LocalDate.ofEpochDay(it / 86_400_000L)) }
                    open = false
                }, enabled = state.selectedDateMillis != null) { Text("OK") }
            },
            dismissButton = { TextButton({ open = false }) { Text("Cancel") } }) {
            CalendarDatePicker(state)
        }
    }
}

@Composable
internal fun ScheduleTime(label: String, time: LocalTime, enabled: Boolean, onTime: (LocalTime) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val clock24 = DateFormat.is24HourFormat(LocalContext.current)
    val format = DateTimeFormatter.ofPattern(if (clock24) "HH:mm" else "h:mm a")
    Box(Modifier.widthIn(min = 92.dp).heightIn(min = 48.dp).clickable(enabled, onClickLabel = label) { open = true }
        .padding(start = 12.dp), contentAlignment = Alignment.CenterEnd) {
        Text(time.format(format), color = MaterialTheme.colorScheme.primary)
    }
    if (open) {
        var type by remember { mutableStateOf(false) }
        val state = rememberTimePickerState(time.hour, time.minute, clock24)
        TimePickerDialog(onDismissRequest = { open = false }, title = { Text(label) },
            modeToggleButton = {
                IconButton({ type = !type }) {
                    if (type) Icon(Icons.Outlined.AccessTime, "Clock") else Icon(Icons.Outlined.Keyboard, "Keyboard")
                }
            }, confirmButton = {
                TextButton(onClick = {
                    onTime(LocalTime.of(state.hour, state.minute))
                    open = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton({ open = false }) { Text("Cancel") } }) {
            if (type) TimeInput(state) else TimePicker(state)
        }
    }
}

@Composable
internal fun ChoiceRow(icon: ImageVector, label: String, value: String, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label)
        Text(value, Modifier.weight(1f), color = MaterialTheme.colorScheme.primary, maxLines = 2,
            textAlign = androidx.compose.ui.text.style.TextAlign.End, overflow = TextOverflow.Ellipsis)
        if (enabled) Icon(Icons.Outlined.ExpandMore, null, Modifier.size(20.dp))
    }
}

internal fun Repeat.label() = when (this) {
    Repeat.NONE -> "Never"
    Repeat.DAILY -> "Daily"
    Repeat.WEEKLY -> "Weekly"
    Repeat.MONTHLY -> "Monthly"
    Repeat.YEARLY -> "Yearly"
    Repeat.CUSTOM -> "Custom"
}
