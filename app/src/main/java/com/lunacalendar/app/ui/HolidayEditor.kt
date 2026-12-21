package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private enum class HolidayConfirmation { DISCARD, CLEAR, EXPORT }

private fun Event.withoutPersonalDetails() = copy(location = "", url = "", notes = "", attachments = emptyList(),
    reminders = holidayDefaults ?: reminders, holidayDefaults = null)

@Composable
internal fun HolidayEditor(
    state: CalendarState, model: CalendarViewModel, onDocument: (Attachment?) -> Unit,
    requestNotifications: () -> Unit, onExport: () -> Unit,
) {
    val edit = checkNotNull(state.editor)
    val draft = edit.draft
    val initial = edit.original
    val changed = initial != draft
    val busy = edit.busy || state.calendarBusy
    val sections = remember(initial) {
        EventSections(initial).apply {
            location = initial.location.isNotBlank() || initial.url.isNotBlank()
            notes = initial.notes.isNotBlank()
        }
    }
    var picker by remember { mutableStateOf<NotificationEdit?>(null) }
    var confirmation by remember { mutableStateOf<HolidayConfirmation?>(null) }
    val scroll = rememberScrollState()
    fun close() {
        if (busy) return
        if (changed) confirmation = HolidayConfirmation.DISCARD else model.closeEditor()
    }
    fun overrideReminders(times: List<Int>) {
        model.draft(draft.copy(reminders = times, holidayDefaults = draft.holidayDefaults ?: draft.reminders))
    }
    fun save(event: Event) {
        if (event.reminders.isNotEmpty()) requestNotifications()
        model.saveHoliday()
    }

    BackHandler { close() }
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        picker?.let { selected ->
            ReminderPicker(draft.reminders, true, selected.minutes, { picker = null }, draft, storage = null) {
                picker = null
                overrideReminders(it)
            }
            return@CompositionLocalProvider
        }
        Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            SettingsHeader("Holiday", busy, ::close) {
                FilledTonalButton({ save(draft) }, enabled = !busy && changed) { Text("Save") }
            }
            Column(Modifier.widthIn(max = 620.dp).fillMaxWidth().verticalScroll(scroll).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(draft.title, style = MaterialTheme.typography.titleLarge)
                        Text(draft.firstDay.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)),
                            Modifier.padding(top = 4.dp, bottom = 6.dp), style = MaterialTheme.typography.bodyMedium)
                        val region = state.preferences.holidays.find { it.key == draft.holidayKey }?.name
                        StorageNote((listOfNotNull(region) + draft.categories).joinToString(" · "))
                    }
                    TextButton({ confirmation = HolidayConfirmation.EXPORT }, enabled = !busy) {
                        Icon(Icons.Outlined.FileUpload, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Export .ics")
                    }
                }
                edit.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

                EditorGroup {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Notifications", style = MaterialTheme.typography.titleSmall)
                            StorageNote(when {
                                draft.holidayDefaults == null && draft.reminders.isEmpty() -> "No default notifications"
                                draft.holidayDefaults == null -> "Calendar defaults"
                                draft.reminders.isEmpty() -> "Off for this date"
                                else -> "Custom for this date"
                            })
                        }
                        val defaults = draft.holidayDefaults
                        if (defaults == null && draft.reminders.isNotEmpty()) {
                            TextButton({ overrideReminders(emptyList()) }, enabled = !busy) { Text("Turn off") }
                        } else if (defaults != null) {
                            TextButton({ model.draft(draft.copy(reminders = defaults, holidayDefaults = null)) },
                                enabled = !busy) { Text("Use defaults") }
                        }
                    }
                    ReminderRows(draft.reminders, true, !busy, onSelect = { picker = NotificationEdit(true, it) },
                        onRemove = { overrideReminders(draft.reminders - it) })
                }
                EventDetails(sections, draft, true, !busy, busy, {}, onDocument, model::draft)
                Spacer(Modifier.height(12.dp))
                StorageNote("Details apply only to this date and are stored unencrypted on this device.")
                if (initial != initial.withoutPersonalDetails()) {
                    TextButton({ confirmation = HolidayConfirmation.CLEAR }, enabled = !busy) {
                        Text("Clear personal details", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        confirmation?.let { action ->
            val title = when (action) {
                HolidayConfirmation.DISCARD -> "Discard changes?"
                HolidayConfirmation.CLEAR -> "Clear personal details?"
                HolidayConfirmation.EXPORT -> "Export saved holiday?"
            }
            val explanation = when (action) {
                HolidayConfirmation.DISCARD -> null
                HolidayConfirmation.CLEAR -> "Remove this date’s location, URL, notes and attached files and restore its default notifications."
                HolidayConfirmation.EXPORT -> buildString {
                    append("Anyone with the .ics file can read this holiday and its saved details.")
                    if (changed) append(" Unsaved changes are excluded.")
                    if (initial.attachments.isNotEmpty()) append(" Attachments are excluded.")
                }
            }
            AlertDialog(onDismissRequest = { confirmation = null },
                title = { Text(title) },
                text = explanation?.let { { Text(it) } },
                confirmButton = {
                    TextButton({
                        confirmation = null
                        when (action) {
                            HolidayConfirmation.DISCARD -> model.closeEditor()
                            HolidayConfirmation.EXPORT -> onExport()
                            HolidayConfirmation.CLEAR -> {
                                val reset = draft.withoutPersonalDetails()
                                model.draft(reset)
                                save(reset)
                            }
                        }
                    }, enabled = !busy) {
                        when (action) {
                            HolidayConfirmation.DISCARD -> Text("Discard", color = MaterialTheme.colorScheme.error)
                            HolidayConfirmation.CLEAR -> Text("Clear", color = MaterialTheme.colorScheme.error)
                            HolidayConfirmation.EXPORT -> Text("Export")
                        }
                    }
                },
                dismissButton = { TextButton({ confirmation = null }) { Text("Cancel") } })
        }
    }
}
