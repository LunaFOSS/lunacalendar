package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.lunacalendar.core.Event
import com.lunacalendar.core.ImportedCalendar
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.MAX_REMINDERS
import com.lunacalendar.core.SkipReason
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val SkipReason.label get() = when (this) {
    SkipReason.METHOD -> "Unsupported calendar method"
    SkipReason.CANCELLED -> "Cancelled event"
    SkipReason.STATUS -> "Unsupported event status"
    SkipReason.DUPLICATE_ID -> "Another event uses the same ID"
    SkipReason.SERIES_EXCEPTION -> "Series has individual changes or exceptions"
    SkipReason.REPEATED_FIELD -> "A field appears more than once"
    SkipReason.TEXT_ENCODING -> "Unsupported text encoding"
    SkipReason.MISSING_START -> "Missing start date"
    SkipReason.START -> "Invalid start date or time"
    SkipReason.TIME_ZONE -> "Unknown time zone"
    SkipReason.END -> "Invalid end date or time"
    SkipReason.DURATION -> "Invalid or unsupported duration"
    SkipReason.REMINDER -> "Invalid or unsupported reminder"
    SkipReason.REMINDER_LIMIT -> "More than $MAX_REMINDERS reminders"
    SkipReason.REPEAT -> "Invalid or unsupported repeat rule"
    SkipReason.REPEAT_LIMIT -> "Calendar exceeds the repeat limit"
    SkipReason.EXTRA_DATES -> "Additional repeat dates"
    SkipReason.EXCLUSION_RULE -> "Unsupported exclusion rule"
    SkipReason.DETACHED -> "Unmatched change to a series"
    SkipReason.EXCLUSION_LIMIT -> "Too many excluded dates"
    SkipReason.MALFORMED -> "Malformed event field"
}

private val SkipReason.change get() = when (this) {
    SkipReason.REPEAT -> "Unsupported repeat rule · First occurrence only"
    SkipReason.REPEAT_LIMIT -> "Repeat limit exceeded · First occurrence only"
    SkipReason.EXCLUSION_RULE -> "Unsupported exclusion rule · First occurrence only"
    SkipReason.EXTRA_DATES -> "Additional dates omitted"
    SkipReason.DETACHED -> "Separate event"
    SkipReason.SERIES_EXCEPTION -> "Some exceptions omitted"
    SkipReason.EXCLUSION_LIMIT -> "Excess exclusions omitted"
    SkipReason.REMINDER -> "Unsupported reminders omitted"
    SkipReason.REMINDER_LIMIT -> "First $MAX_REMINDERS reminders only"
    SkipReason.TEXT_ENCODING -> "Unreadable text omitted"
    SkipReason.END, SkipReason.DURATION -> "End time replaced"
    SkipReason.REPEATED_FIELD -> "First value of repeated fields"
    SkipReason.STATUS -> "Unsupported status omitted"
    SkipReason.TIME_ZONE -> "Unknown time zone replaced"
    SkipReason.DUPLICATE_ID -> "Duplicate ID, saved separately"
    SkipReason.METHOD -> "Unsupported method · Save as a regular event"
    SkipReason.MALFORMED -> "Malformed field omitted"
    else -> label
}

private fun Event.summary(date: DateTimeFormatter, time: DateTimeFormatter) = buildList {
    if (allDay) {
        add(if (firstDay == lastDay) "All day" else "Through ${lastDay.format(date)}")
    } else {
        val finish = if (start.toLocalDate() == end.toLocalDate()) end.format(time)
            else "${end.format(date)} ${end.format(time)}"
        add("${start.format(time)} – $finish $zoneId")
    }
    if (repeat != Repeat.NONE) add(repeatLabel())
    if (reminders.isNotEmpty()) add(if (reminders.size == 1) "1 reminder" else "${reminders.size} reminders")
    if (location.isNotBlank()) add("Location")
    if (notes.isNotBlank()) add("Notes")
    if (url.isNotBlank()) add("URL")
    if (categories.isNotEmpty()) add("Categories")
}.joinToString(" · ")

private val Event.hasDetails get() = repeat != Repeat.NONE || reminders.isNotEmpty() || location.isNotBlank() ||
    notes.isNotBlank() || url.isNotBlank() || categories.isNotEmpty()

@Composable
private fun EventDetails(event: Event, date: DateTimeFormatter) {
    Column(Modifier.fillMaxWidth().padding(start = 32.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        @Composable fun detail(label: String, value: String) {
            if (value.isBlank()) return
            Column {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // Plain text only. Limit what is laid out in one lazy item without altering the saved value.
                val preview = if (value.length <= 1_024) value else value.take(1_024) + "…"
                Text(preview, style = MaterialTheme.typography.bodyMedium, maxLines = 32,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
        if (event.repeat != Repeat.NONE) {
            val end = event.repeatUntil?.let { "Through ${it.format(date)}" }
                ?: event.repeatRule.count?.let { if (it == 1) "1 occurrence" else "$it occurrences" } ?: "No end"
            detail("Repeat", "${event.repeatLabel()} · $end")
        }
        if (event.excludedDates.isNotEmpty()) detail("Excluded dates",
            event.excludedDates.joinToString(limit = 30, truncated = "…") { it.format(date) })
        if (event.reminders.isNotEmpty()) {
            val labels = mutableListOf<String>()
            for (offset in event.reminders) labels.add(reminderLabel(offset, event.allDay))
            detail("Reminders", labels.joinToString("\n"))
        }
        detail("Location", event.location)
        detail("Notes", event.notes)
        detail("URL", event.url)
        detail("Categories", event.categories.joinToString(limit = 32, truncated = "…") { it.take(160) })
    }
}

@Composable
internal fun SkippedEvents(
    calendar: ImportedCalendar, approved: Set<Int>, close: () -> Unit, approve: (Set<Int>) -> Unit,
) {
    val entries = calendar.skippedEntries
    val partials = calendar.partials
    var selected by remember { mutableStateOf(approved) }
    var search by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf<Int?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        expanded = null
        search = ""
    }
    val date = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    val time = remember { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT) }
    val matches = remember(entries, search) {
        val query = search.trim()
        if (query.isEmpty()) entries else entries.filter {
            it.title.contains(query, ignoreCase = true) || it.reason.label.contains(query, ignoreCase = true) ||
                it.date?.format(date)?.contains(query, ignoreCase = true) == true
        }
    }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Skipped events", false, close) {
            if (partials.isNotEmpty()) FilledTonalButton({ approve(selected) },
                enabled = selected.isNotEmpty() || approved.isNotEmpty()) { Text("Apply") }
            else Text(if (matches.size == entries.size) "${entries.size}" else "${matches.size} of ${entries.size}",
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.widthIn(max = 620.dp).fillMaxSize().padding(horizontal = 20.dp)) {
            if (entries.size > 6) OutlinedTextField(search, { expanded = null; search = it.take(180) },
                Modifier.fillMaxWidth().padding(top = 12.dp), label = { Text("Search skipped events") }, singleLine = true)
            if (partials.isNotEmpty()) {
                val visible = remember(matches) { matches.mapNotNull { it.position.takeIf(partials::containsKey) }.toSet() }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Include partial events (${selected.size})", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall)
                    if (partials.size > 1) {
                        TextButton({ selected = selected + visible }, enabled = visible.isNotEmpty()) { Text("All") }
                        TextButton({ selected = selected - visible }, enabled = visible.isNotEmpty()) { Text("None") }
                    }
                }
            }
            LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(matches, key = { _, item -> item.position }) { index, item ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val candidate = partials[item.position]
                    val checked = item.position in selected
                    val toggle = if (candidate == null) Modifier else Modifier.toggleable(checked, role = Role.Checkbox) {
                        selected = if (it) selected + item.position else selected - item.position
                    }
                    val details = candidate?.event?.takeIf { it.hasDetails }
                    Row(Modifier.fillMaxWidth().then(toggle).padding(top = 12.dp, bottom = if (details == null) 12.dp else 0.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (candidate != null) Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(top = 2.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(item.title.ifBlank { "Untitled" }, style = MaterialTheme.typography.titleMedium)
                            val number = "Event ${item.position}"
                            Text(item.date?.let { "${it.format(date)} · $number" } ?: number,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (candidate == null) Text(item.reason.label, style = MaterialTheme.typography.bodyMedium)
                            else {
                                Text(candidate.event.summary(date, time), style = MaterialTheme.typography.bodyMedium)
                                Text(candidate.changes.joinToString(" · ") { it.change },
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                    if (details != null) {
                        val open = expanded == item.position
                        TextButton({ expanded = if (open) null else item.position }, Modifier.padding(start = 32.dp),
                            contentPadding = PaddingValues(0.dp)) {
                            Text(if (open) "Hide details" else "Details")
                            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                        }
                        if (open) EventDetails(details, date)
                    }
                }
                if (matches.isEmpty()) item { Text("No matches", Modifier.padding(vertical = 12.dp)) }
            }
        }
    }
}
