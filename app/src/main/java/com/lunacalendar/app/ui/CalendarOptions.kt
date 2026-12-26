package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.ImportedCalendar
import com.lunacalendar.core.categoryCounts
import com.lunacalendar.core.inCategories

@Composable
internal fun CalendarOptions(
    options: CalendarImportOptions, onChange: (CalendarImportOptions) -> Unit,
    calendar: DeviceCalendar? = null, imported: ImportedCalendar? = null,
    busy: Boolean = false, onBack: () -> Unit = {}, onRemove: () -> Unit = {},
    onMerge: (() -> Unit)? = null,
    onEditCategories: (() -> Unit)? = null,
    onMove: (() -> Unit)? = null,
    calendarAccess: Boolean = true, requestAccess: () -> Unit = {}, onSave: (CalendarImportOptions) -> Unit,
) {
    val rule = options.rule
    fun update(value: CalendarRule) = onChange(options.copy(rule = value))
    var color by remember { mutableStateOf(false) }
    var notification by remember { mutableStateOf<DefaultEdit?>(null) }
    val scroll = rememberScrollState()
    var remove by remember { mutableStateOf(false) }
    var categories by remember { mutableStateOf(false) }
    val choices = remember(imported, options.approvedPartials) { imported?.choices(options.approvedPartials) }
    val counts = remember(choices, calendar) {
        val available = choices?.map { it.value }?.categoryCounts() ?: calendar?.categoryCounts.orEmpty()
        // Keep a hidden label reachable even if its final event was edited or removed.
        rule.hiddenCategories.associateWith { 0 } + available
    }
    var choosingEvents by remember { mutableStateOf(false) }
    var reviewingSkipped by remember(imported) { mutableStateOf(choices?.isEmpty() == true) }
    if (imported != null && imported.skipped > 0 && reviewingSkipped) {
        SkippedEvents(imported, options.approvedPartials, close = {
            if (choices.isNullOrEmpty()) onBack() else reviewingSkipped = false
        }, approve = { approved ->
            onChange(options.copy(approvedPartials = approved,
                excludedEvents = options.excludedEvents.filterTo(mutableSetOf()) { it >= 0 || -it in approved }))
            reviewingSkipped = false
        })
        return
    }
    val eligible = remember(choices, rule.hiddenCategories) {
        choices?.mapNotNull { (index, event) ->
            if (event.inCategories(rule.hiddenCategories)) EventChoice(index, event.title, event.firstDay) else null
        }.orEmpty()
    }
    val selectedCount = eligible.count { it.index !in options.excludedEvents }
    val base = calendar?.baseColor() ?: imported?.color ?: DEFAULT_CALENDAR_COLOR
    BackHandler { if (!busy) onBack() }
    val edit = notification
    if (edit != null) {
        val group = edit.group
        ReminderPicker(group.offsets(rule), group == ReminderGroup.ALL_DAY, edit.minutes, { notification = null },
            shared = group == ReminderGroup.ALL, storage = options.storage, validate = { group.issue(rule, it) }) {
            update(group.replace(rule, it))
            notification = null
        }
        return
    }
    if (choosingEvents) {
        EventSelection(eligible, options.excludedEvents, { choosingEvents = false }) {
            onChange(options.copy(excludedEvents = it))
            choosingEvents = false
        }
        return
    }
    if (categories) {
        CategoryPicker(counts, counts.keys - rule.hiddenCategories, close = { categories = false }) {
            update(rule.copy(hiddenCategories = counts.keys - it))
            categories = false
        }
        return
    }
    if (color) {
        EventColorPicker(rule.color ?: base, { update(rule.copy(color = it)); color = false },
            { color = false }, title = "Calendar color")
        return
    }
    val needsAccess = imported != null && options.storage == EventStorage.SYSTEM && !calendarAccess
    val canRename = calendar?.writable != false
    val canSave = !busy && !needsAccess && (!canRename || options.name.isNotBlank()) && (calendar != null || selectedCount > 0)
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        val title = if (calendar == null) "Import calendar" else if (canRename) "Calendar" else calendar.name
        SettingsHeader(title, busy, onBack) {
            FilledTonalButton({ onSave(options) }, enabled = canSave) {
                Text(if (imported != null) "Import" else "Save")
            }
        }
        SettingsForm(scroll, spacing = 14.dp, singlePadding = 20.dp, primary = {
            if (canRename) {
                OutlinedTextField(options.name, {
                    if (it.length <= 120 && it.none(Char::isISOControl)) onChange(options.copy(name = it))
                }, Modifier.fillMaxWidth(), label = { Text("Calendar name") }, singleLine = true, enabled = !busy)
            }
            if (imported != null) {
                val count = selectedCount
                val remaining = imported.skipped - options.approvedPartials.size
                val summary = (if (count == 1) "1 event" else "$count events") + when {
                    remaining > 0 -> " · $remaining skipped"
                    imported.skipped > 0 -> " · ${options.approvedPartials.size} partial"
                    else -> ""
                }
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (imported.skipped == 0) Text(summary, style = MaterialTheme.typography.bodyMedium)
                        else TextButton({ reviewingSkipped = true }, enabled = !busy, contentPadding = PaddingValues(0.dp)) {
                            Text(summary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
                            Icon(Icons.Outlined.ChevronRight, "Review skipped events", Modifier.size(20.dp))
                        }
                    }
                    StorageSelector(options.storage, !busy, importing = true) { storage ->
                        onChange(options.copy(storage = storage))
                    }
                    if (needsAccess) TextButton(requestAccess, enabled = !busy) { Text("Allow calendar access") }
                }
            }
            else if (calendar?.isAccount == true) {
                StorageNote("Read-only account calendar. Color changes apply only in Luna Calendar.")
            } else StorageDescription(options.storage, calendar = options.storage.label, change = onMove)
            if (counts.isNotEmpty() || eligible.size > 1 || options.excludedEvents.isNotEmpty() || onEditCategories != null)
                Section(if (imported != null) "Include" else if (onEditCategories == null) "Visibility" else "Events") {
                if (counts.isNotEmpty()) Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clickable(!busy) { categories = true }
                    .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Categories", Modifier.weight(1f))
                    val n = (counts.keys - rule.hiddenCategories).size
                    val value = if (n == counts.size) "All" else "$n of ${counts.size}"
                    Text(if (onEditCategories != null) "$value visible" else value, color = MaterialTheme.colorScheme.primary)
                    Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (onEditCategories != null) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(!busy) { onEditCategories() }
                        .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Edit categories", Modifier.weight(1f))
                        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (imported != null && eligible.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(!busy) { choosingEvents = true }
                        .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Events", Modifier.weight(1f))
                        Text("$selectedCount of ${eligible.size}", color = MaterialTheme.colorScheme.primary)
                        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (canRename) CalendarAppearance(rule.color ?: base, busy) { color = true }
        }, secondary = {
            if (!canRename) CalendarAppearance(rule.color ?: base, busy) { color = true }
            else {
                DefaultNotifications(rule, busy, { notification = it }, ::update)
                StorageNote(options.storage.notificationNote)
            }
            if (onMerge != null || calendar?.imported == true) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    if (onMerge != null) TextButton(onMerge, enabled = !busy) { Text("Merge into…") }
                    if (calendar?.imported == true) TextButton({ remove = true }, enabled = !busy) {
                        Text("Remove calendar", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        })
    }
    if (remove) AlertDialog(onDismissRequest = { remove = false }, title = { Text("Remove calendar?") },
        text = { Text("This deletes the ${options.storage.label} calendar and all its events from this device.") },
        confirmButton = { TextButton({ remove = false; onRemove() }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ remove = false }) { Text("Cancel") } })
}

@Composable
private fun CalendarAppearance(color: Int, busy: Boolean, select: () -> Unit) {
    Section("Appearance") {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(!busy, onClick = select)
            .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Color", Modifier.weight(1f))
            Swatch(color)
        }
    }
}
