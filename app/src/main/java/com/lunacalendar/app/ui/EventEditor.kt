package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.asRule
import com.lunacalendar.app.model.forCalendar
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.MAX_REMINDERS
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.SeriesScope
import com.lunacalendar.core.vault.VaultCalendar
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private enum class Confirmation { DISCARD, DELETE, CHANGE_STORAGE, EXPORT }

@Composable
internal fun EventEditor(
    initial: Event,
    calendars: List<DeviceCalendar>,
    encryptedOpen: Boolean,
    busy: Boolean,
    error: String?,
    onStorage: (EventStorage) -> Unit,
    onCalendarAccess: () -> Unit,
    onSave: (Event, SeriesScope) -> Unit,
    onDelete: (Event, SeriesScope) -> Unit,
    onClose: () -> Unit,
    onDraft: (Event) -> Unit,
    draft: Event,
    rules: Map<Long, CalendarRule> = emptyMap(),
    encryptedCalendars: List<VaultCalendar> = emptyList(),
    encryptedCategoryCounts: Map<Long, Map<String, Int>> = emptyMap(),
    onDocument: (Attachment?) -> Unit = {},
    onExport: (() -> Unit)? = null,
    onMove: (() -> Unit)? = null,
    privateCalendars: List<DeviceCalendar> = emptyList(),
    hiddenCalendars: Set<Long> = emptySet(),
) {
    val sections = remember(initial) { EventSections(draft) }
    var notification by remember(initial) { mutableStateOf<NotificationEdit?>(null) }
    var otherTiming by remember(initial) { mutableStateOf<Event?>(null) }
    var pickingCategories by remember(initial) { mutableStateOf(false) }
    var pickingColor by remember(initial) { mutableStateOf(false) }
    var confirm by remember(initial) { mutableStateOf<Confirmation?>(null) }
    var pendingStorage by remember(initial) { mutableStateOf(EventStorage.SYSTEM) }
    var seriesAction by remember(initial) { mutableStateOf<SeriesAction?>(null) }
    val new = initial.id == 0L
    val series = !new && initial.repeat != Repeat.NONE
    val editable = initial.editable && initial.repeat != Repeat.CUSTOM
    val locked = draft.encrypted && !encryptedOpen
    val targets = if (draft.isPrivate) privateCalendars else calendars
    val device = if (draft.encrypted) null else targets.find { it.id == draft.calendarId }
    val imported = if (encryptedOpen && draft.importId != null) encryptedCalendars.find { it.id == draft.importId } else null
    val rule = if (draft.encrypted) imported?.asRule() else rules[draft.calendarId]
    val inheritedColor = rule?.color ?: device?.color?.takeUnless { it == 0 }?.let { it or 0xff000000.toInt() }
    val writable = targets.filter { it.writable }
    val available = if (draft.encrypted) encryptedOpen && (draft.importId == null || imported != null)
        else device?.writable == true
    val enabled = editable && !locked && !busy && (new || available)
    val issue = when {
        locked || !editable -> null
        draft.reminders.size > MAX_REMINDERS -> "Reminder limit exceeded"
        else -> draft.scheduleIssue()
    }
    val changed = draft != initial && (!new || draft != initial.copy(calendarId = draft.calendarId, importId = draft.importId))

    val toggleAllDay: () -> Unit = {
        val previous = otherTiming
        val next = if (draft.allDay) draft.asTimed(previous) else draft.asAllDay()
        val defaults = if (new && draft.encrypted && draft.importId == null) rules[initial.calendarId] else rule
        val times = previous?.takeIf { it.calendarId == draft.calendarId && it.importId == draft.importId }?.reminders ?: defaults?.remindersFor(next.allDay)
        otherTiming = draft
        onDraft(next.copy(reminders = times.orEmpty()))
    }

    fun switchCalendar(id: Long) {
        if (draft.calendarId == id) return
        // Keep the times when returning from all-day, but use the newly selected calendar's alerts.
        otherTiming = otherTiming?.forCalendar(id, rules)
        onDraft(draft.forCalendar(id, rules))
    }

    fun switchEncryptedCalendar(calendar: VaultCalendar?) {
        if (draft.importId == calendar?.id) return
        val defaults = calendar?.asRule() ?: rules[initial.calendarId]
        fun Event.assigned() = copy(calendarId = 0L, importId = calendar?.id,
            reminders = defaults?.remindersFor(allDay).orEmpty())
        otherTiming = otherTiming?.assigned()
        onDraft(draft.assigned())
    }

    fun close() {
        if (busy) return
        if (changed && editable && !locked) confirm = Confirmation.DISCARD else onClose()
    }
    val scroll = rememberScrollState()
    BackHandler { close() }
    val heading = when {
        !editable -> "Event"
        new -> "New event"
        else -> "Edit event"
    }
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        val edit = notification
        if (edit != null && enabled) {
            ReminderPicker(draft.reminders, draft.allDay, edit.minutes, { notification = null }, draft) { times ->
                notification = null
                sections.reminders = times.size <= 3
                onDraft(draft.copy(reminders = times))
            }
            return@CompositionLocalProvider
        }
        if (pickingCategories && enabled) {
            val counts = if (draft.encrypted) encryptedCategoryCounts[draft.importId ?: 0L] else device?.categoryCounts
            val labels = (counts.orEmpty().keys + draft.categories).filter { it.isNotEmpty() }
            CategoryPicker(labels.associateWith { 0 }, draft.categories.toSet(), allowNew = true,
                close = { pickingCategories = false }) {
                pickingCategories = false
                onDraft(draft.copy(categories = it.sorted()))
            }
            return@CompositionLocalProvider
        }
        if (pickingColor && enabled) {
            EventColorPicker(draft.color, onApply = {
                pickingColor = false
                onDraft(draft.copy(color = it))
            }, onDismiss = { pickingColor = false })
            return@CompositionLocalProvider
        }
        Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { close() }, enabled = !busy) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back")
                }
                Text(heading, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (editable) {
                    if (!new) IconButton(onClick = {
                        if (series) seriesAction = SeriesAction.DELETE else confirm = Confirmation.DELETE
                    }, enabled = enabled) {
                        Icon(Icons.Outlined.DeleteOutline, "Delete event")
                    }
                    if (new && draft.storage == EventStorage.SYSTEM && writable.isEmpty()) {
                        TextButton(onClick = onCalendarAccess, enabled = !busy) { Text("Allow calendar access") }
                    } else {
                        FilledTonalButton(onClick = {
                            if (series) seriesAction = SeriesAction.SAVE else onSave(draft, SeriesScope.ALL)
                        },
                            enabled = enabled && available && issue == null && draft.title.isNotBlank()) {
                            Text("Save")
                        }
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) else HorizontalDivider()
            (error ?: issue)?.let {
                Text(it, Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            if (!locked) EditorForm(scroll, essentials = {
                if (new) {
                    val onlyCalendar = writable.singleOrNull()?.takeIf { it.id == draft.calendarId }?.name
                    StorageSelector(draft.storage, enabled, calendar = onlyCalendar) { destination ->
                        if (destination != draft.storage) {
                            if ((draft.encrypted || destination == EventStorage.SYSTEM) && draft.hasContent()) {
                                pendingStorage = destination
                                confirm = Confirmation.CHANGE_STORAGE
                            } else onStorage(destination)
                        }
                    }
                    val choose = if (draft.encrypted) encryptedCalendars.isNotEmpty() else writable.isNotEmpty() && onlyCalendar == null
                    if (choose) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Calendar", style = MaterialTheme.typography.bodyMedium)
                        if (draft.encrypted && encryptedCalendars.isNotEmpty()) {
                            val options = listOf<VaultCalendar?>(null) + encryptedCalendars
                            CalendarSelector(options.indexOfFirst { it?.id == draft.importId }, options, enabled,
                                { it?.name ?: "Personal" }) { switchEncryptedCalendar(it) }
                        } else if (!draft.encrypted && writable.isNotEmpty()) {
                            CalendarSelector(writable.indexOfFirst { it.id == draft.calendarId }, writable, enabled, { it.name }) {
                                switchCalendar(it.id)
                            }
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            val name = if (draft.encrypted) imported?.name else device?.name
                            Text(name ?: draft.storage.label,
                                style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (name != null) StorageNote(if (device?.isAccount == true) "Account calendar" else draft.storage.label)
                            if (!editable) Text("Read only", style = MaterialTheme.typography.bodySmall)
                        }
                        if (onExport != null && device?.isAccount != true) {
                            TextButton({
                                if (initial.storage != EventStorage.SYSTEM || changed || initial.attachments.isNotEmpty()) confirm = Confirmation.EXPORT else onExport()
                            }, enabled = !busy) {
                                Icon(Icons.Outlined.FileUpload, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Export .ics")
                            }
                        }
                    }
                    if (device?.isAccount == true) StorageNote("The account manages changes and reminders.")
                    else StorageDescription(draft.storage, change = onMove?.takeIf { editable && enabled })
                }
                if (draft.calendarId in hiddenCalendars || imported?.visible == false) {
                    val notice = if (draft.storage == EventStorage.SYSTEM) "Hidden in Luna Calendar. Calendar alerts can still appear."
                        else "This calendar is hidden in Luna Calendar. Its reminders are off."
                    Text(notice, Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary)
                }
                EventField("Title", draft.title, editable, enabled, trailing = {
                    EventColorButton(draft.color ?: inheritedColor, enabled) { pickingColor = true }
                }) { onDraft(draft.copy(title = it)) }
                EventSchedule(sections, draft, enabled, toggleAllDay, onDraft)
            }) {
                if (editable || draft.reminders.isNotEmpty()) {
                    EventNotifications(sections, draft, enabled, { notification = NotificationEdit(draft.allDay, it) }, onDraft)
                }
                EventDetails(sections, draft, editable, enabled, busy, { pickingCategories = true }, onDocument, onDraft)
            }
        }
        if (!locked) seriesAction?.let { action ->
            SeriesDialog(initial.firstDay, action, { seriesAction = null }) { scope ->
                seriesAction = null
                if (action == SeriesAction.DELETE) onDelete(initial, scope) else onSave(draft, scope)
            }
        }
        if (!locked) confirm?.let { action ->
            val title = when (action) {
                Confirmation.DISCARD -> "Discard changes?"
                Confirmation.DELETE -> "Delete event?"
                Confirmation.CHANGE_STORAGE -> "Switch to ${pendingStorage.label}?"
                Confirmation.EXPORT -> if (series) "Export saved series?" else "Export saved event?"
            }
            val explanation = when (action) {
                Confirmation.CHANGE_STORAGE -> storageWarning(draft.storage, pendingStorage)
                Confirmation.EXPORT -> buildString {
                    if (initial.storage != EventStorage.SYSTEM) append("Anyone with the .ics file can read this event. ")
                    if (changed) append("Unsaved changes are excluded. ")
                    if (initial.attachments.isNotEmpty()) append("Attachments are excluded.")
                }.trim()
                else -> null
            }
            AlertDialog(onDismissRequest = { confirm = null }, title = { Text(title) },
                text = explanation?.let { { Text(it) } },
                confirmButton = {
                    TextButton(onClick = {
                        confirm = null
                        when (action) {
                            Confirmation.DISCARD -> onClose()
                            Confirmation.DELETE -> onDelete(initial, SeriesScope.ALL)
                            Confirmation.CHANGE_STORAGE -> onStorage(pendingStorage)
                            Confirmation.EXPORT -> onExport?.invoke()
                        }
                    }, enabled = !busy) {
                        Text(when (action) {
                            Confirmation.DISCARD -> "Discard"
                            Confirmation.DELETE -> "Delete"
                            Confirmation.CHANGE_STORAGE -> "Switch"
                            Confirmation.EXPORT -> "Export"
                        })
                    }
                },
                dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } })
        }
    }
}

internal val SeriesScope.label get() = when (this) {
    SeriesScope.THIS -> "This event only"
    SeriesScope.FUTURE -> "This and future events"
    SeriesScope.PAST -> "This and past events"
    SeriesScope.ALL -> "Entire series"
}

private enum class SeriesAction { SAVE, DELETE }

@Composable
private fun SeriesDialog(day: LocalDate, action: SeriesAction, close: () -> Unit, apply: (SeriesScope) -> Unit) {
    val deleting = action == SeriesAction.DELETE
    var scope by remember { mutableStateOf(SeriesScope.THIS) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (deleting) "Delete repeating event?" else "Apply changes to") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)),
                    Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.primary)
                for (option in SeriesScope.entries) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(option == scope, role = Role.RadioButton) { scope = option },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        RadioButton(option == scope, onClick = null)
                        Text(option.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({ apply(scope) }) {
                if (deleting) Text("Delete", color = MaterialTheme.colorScheme.error) else Text("Apply")
            }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

@Composable
private fun ColumnScope.EditorForm(
    scroll: ScrollState, essentials: @Composable () -> Unit, details: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val split = maxWidth >= 700.dp
        Column(Modifier.widthIn(max = if (split) 1040.dp else 620.dp).fillMaxWidth().verticalScroll(scroll)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp)) {
            if (split) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f)) { essentials() }
                    Column(Modifier.weight(1f)) { details() }
                }
            } else {
                essentials()
                details()
            }
        }
    }
}

private fun Event.hasContent() = title.isNotEmpty() || notes.isNotEmpty() || location.isNotEmpty() ||
    url.isNotEmpty() || attachments.isNotEmpty() || categories.isNotEmpty()

@Composable
internal fun <T> RowScope.CalendarSelector(
    index: Int,
    options: List<T>,
    enabled: Boolean,
    label: (T) -> String,
    action: String = "Choose calendar",
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val choose = index < 0 || options.size > 1
    Box(Modifier.weight(1f).wrapContentWidth(Alignment.End)) {
        Row(Modifier.heightIn(min = 48.dp).clickable(enabled && choose, onClickLabel = action) { open = true },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (index < 0) "Select calendar" else label(options[index]), Modifier.weight(1f, fill = false), maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (choose) Icon(Icons.Outlined.ExpandMore, null, Modifier.size(20.dp))
        }
        ChoiceMenu(open, { open = false }) {
            options.forEachIndexed { position, item ->
                ChoiceItem(label(item), position == index) { open = false; onSelect(item) }
            }
        }
    }
}
