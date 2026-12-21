package com.lunacalendar.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.*

private enum class FilterTab(val title: String) {
    CALENDARS("Calendars"), CATEGORIES("Categories"), EVENTS("Events")
}

@Composable
internal fun CalendarFilterPanel(
    state: CalendarState,
    modifier: Modifier,
    update: (CalendarFilters) -> Unit,
    close: () -> Unit,
) {
    val sources = remember(state.calendars, state.accountCalendars, state.calendarAccess, state.privateCalendars, state.preferences, state.unlocked, state.encryptedCalendars,
        state.encryptedCategoryCounts) { state.filterCalendars() }
    val calendars = remember(sources) { sources.associateBy { it.key } }
    val categories = remember(sources) {
        sources.flatMap { it.categories }.filter { it.isNotEmpty() }.distinct()
            .sortedWith(String.CASE_INSENSITIVE_ORDER) + ""
    }
    val filters = state.filters
    val tabs = FilterTab.entries.filter {
        it != FilterTab.CATEGORIES || categories.size > 1 || filters.categories != null
    }
    var tab by remember(tabs) { mutableStateOf(tabs.first()) }

    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 10.dp, top = 8.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    InlineChoices(tabs, tab, { it.title }) { tab = it }
                }
                IconButton(close) { Icon(Icons.Outlined.Close, "Close filters", Modifier.size(21.dp)) }
            }
            when (tab) {
                FilterTab.CALENDARS -> FilterList(calendars.keys.toList(), filters.calendars, filters.active,
                    label = { calendars.getValue(it).name },
                    select = { update(filters.copy(calendars = it)) }, reset = { update(CalendarFilters()) }) { key ->
                    if (key.holidayKey != null) Icon(Icons.Outlined.Celebration, "Holiday", Modifier.size(16.dp))
                    else StorageIcon(key.storage)
                    val color = calendars.getValue(key).color
                    if (color != null) Swatch(color.takeUnless { it == 0 }?.let { it or 0xff000000.toInt() })
                }
                FilterTab.CATEGORIES -> FilterList(categories, filters.categories, filters.active,
                    label = { it.ifEmpty { "Uncategorized" } },
                    select = { update(filters.copy(categories = it)) }, reset = { update(CalendarFilters()) })
                FilterTab.EVENTS -> EventFilters(filters, update)
            }
        }
    }
}

@Composable
private fun <T> FilterList(
    values: List<T>, selection: Set<T>?, active: Boolean, label: (T) -> String,
    select: (Set<T>?) -> Unit, reset: () -> Unit, leading: @Composable (T) -> Unit = {},
) {
    val all = remember(values) { values.toSet() }
    val selected = selection ?: all
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton({ select(null) }, enabled = selection != null) { Text("All") }
        TextButton({ select(emptySet()) }, enabled = selected.isNotEmpty()) { Text("None") }
        Spacer(Modifier.weight(1f))
        TextButton(reset, enabled = active) { Text("Reset") }
    }
    if (values.isEmpty()) {
        Text("No visible calendars", Modifier.padding(horizontal = 18.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    LazyColumn {
        items(values) { value ->
            val checked = value in selected
            val name = label(value)
            Row(Modifier.fillMaxWidth().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterCheck(name, checked, Modifier.weight(1f), leading = { leading(value) }) {
                    val next = if (it) selected + value else selected - value
                    select(next.takeUnless { next == all })
                }
                TextButton({ select(setOf(value).takeUnless { all.size == 1 }) },
                    Modifier.semantics { contentDescription = "Only $name" }) { Text("Only") }
            }
        }
    }
}

@Composable
private fun EventFilters(filters: CalendarFilters, update: (CalendarFilters) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.weight(1f)) {
            InlineChoices(listOf(null, false, true), filters.allDay,
                { when (it) { null -> "All"; false -> "Timed"; true -> "All-day" } }) {
                update(filters.copy(allDay = it))
            }
        }
        TextButton({ update(CalendarFilters()) }, enabled = filters.active) { Text("Reset") }
    }
    LazyColumn {
        item { FilterCheck("Repeating", filters.repeating) { update(filters.copy(repeating = it)) } }
        item { FilterCheck("With reminders", filters.reminders) { update(filters.copy(reminders = it)) } }
        item { FilterCheck("With attachments", filters.attachments) { update(filters.copy(attachments = it)) } }
    }
}

@Composable
private fun FilterCheck(
    label: String, checked: Boolean, modifier: Modifier = Modifier, leading: @Composable () -> Unit = {},
    toggle: (Boolean) -> Unit,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox, onValueChange = toggle)
        .padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Checkbox(checked, onCheckedChange = null)
        leading()
        Text(label, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
