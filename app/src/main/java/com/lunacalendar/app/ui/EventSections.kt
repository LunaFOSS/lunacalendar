package com.lunacalendar.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event
import com.lunacalendar.core.MAX_REMINDERS

// Keep expansion choices while an editor picker replaces the form. Contents belong to the draft.
internal class EventSections(draft: Event) {
    var schedule by mutableStateOf(true)
    var reminders by mutableStateOf<Boolean?>(null)
    var location by mutableStateOf(draft.id != 0L && (draft.location.isNotBlank() || draft.url.isNotBlank()))
    var notes by mutableStateOf(draft.id != 0L && draft.notes.isNotBlank())
    var files by mutableStateOf(draft.attachments.size <= 3)
}

@Composable
internal fun EditorGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(top = 10.dp), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), content = content)
    }
}

@Composable
internal fun EditorHeading(
    icon: ImageVector, label: String, expanded: Boolean, summary: String,
    toggle: () -> Unit, trailing: @Composable () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f).heightIn(min = 50.dp).semantics {
            stateDescription = if (expanded) "Expanded" else "Collapsed"
        }.clickable(role = Role.Button, onClick = toggle), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(label)
                if (!expanded && summary.isNotBlank()) {
                    Text(summary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            val angle by animateFloatAsState(if (expanded) 180f else 0f, label = "Expand")
            Icon(Icons.Outlined.ExpandMore, null, Modifier.size(20.dp).rotate(angle),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

@Composable
private fun AddRow(icon: ImageVector, label: String, enabled: Boolean, add: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(enabled, role = Role.Button, onClick = add),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val tint = MaterialTheme.colorScheme.primary
        Icon(icon, null, Modifier.size(20.dp), tint = tint)
        Text(label, Modifier.weight(1f), color = tint)
        Icon(Icons.Outlined.Add, null, Modifier.size(20.dp), tint = tint)
    }
}

@Composable
internal fun EventNotifications(
    sections: EventSections, draft: Event, enabled: Boolean, onSelect: (Int?) -> Unit, onDraft: (Event) -> Unit,
) {
    val times = draft.reminders
    EditorGroup {
        if (times.isEmpty()) {
            AddRow(Icons.Outlined.NotificationsNone, "Add notification", enabled) { onSelect(null) }
        } else {
            val expanded = sections.reminders ?: (times.size <= 3)
            val count = if (times.size == 1) "1 notification" else "${times.size} notifications"
            EditorHeading(Icons.Outlined.NotificationsNone, "Notifications", expanded, count,
                { sections.reminders = !expanded }) {
                if (enabled && times.size < MAX_REMINDERS) IconButton({ onSelect(null) }) {
                    Icon(Icons.Outlined.Add, "Add notification", tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (expanded) {
                Box(Modifier.padding(bottom = 8.dp)) { StorageNote(draft.storage.notificationNote) }
                HorizontalDivider()
                ReminderRows(times, draft.allDay, enabled, onSelect = onSelect,
                    onRemove = { onDraft(draft.copy(reminders = times - it)) }, showAdd = false)
            }
        }
    }
}

@Composable
internal fun EventDetails(
    sections: EventSections, draft: Event, editable: Boolean, enabled: Boolean, busy: Boolean,
    onCategories: () -> Unit, onDocument: (Attachment?) -> Unit, onDraft: (Event) -> Unit,
) {
    val hasLocation = draft.location.isNotBlank() || draft.url.isNotBlank()
    val hasNotes = draft.notes.isNotBlank()
    if (!editable && !hasLocation && !hasNotes && draft.categories.isEmpty() && draft.attachments.isEmpty()) return
    EditorGroup {
        if (editable || hasLocation) {
            val expanded = sections.location
            val summary = if (expanded) "" else listOf(draft.location, draft.url)
                .filter { it.isNotBlank() }.joinToString(" · ")
            EditorHeading(Icons.Outlined.LocationOn, "Location & URL", expanded, summary,
                { sections.location = !expanded })
            if (expanded) {
                EventField("Location", draft.location, editable, enabled, focusEmpty = !hasLocation) {
                    onDraft(draft.copy(location = it))
                }
                if (editable || draft.url.isNotBlank()) EventField("URL", draft.url, editable, enabled,
                    uri = true, trailing = { OpenUrl(draft.url) }) { onDraft(draft.copy(url = it)) }
                Spacer(Modifier.height(12.dp))
            }
        }
        if (editable || hasNotes) {
            if (editable || hasLocation) HorizontalDivider()
            val expanded = sections.notes
            EditorHeading(Icons.AutoMirrored.Outlined.Notes, "Notes", expanded, draft.notes,
                { sections.notes = !expanded })
            if (expanded) {
                EventField("Notes", draft.notes, editable, enabled, multiline = true, focusEmpty = !hasNotes) {
                    onDraft(draft.copy(notes = it))
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        if (draft.holidayKey == null && (editable || draft.categories.isNotEmpty())) {
            if (editable || hasLocation || hasNotes) HorizontalDivider()
            ChoiceRow(Icons.AutoMirrored.Outlined.Label, "Categories", draft.categories.joinToString(), enabled, onCategories)
        }
        if (editable || draft.attachments.isNotEmpty()) {
            if (editable || hasLocation || hasNotes || draft.categories.isNotEmpty()) HorizontalDivider()
            if (draft.attachments.isEmpty()) {
                AddRow(Icons.Outlined.AttachFile, "Attach file", enabled) {
                    sections.files = true
                    onDocument(null)
                }
            } else {
                val names = if (sections.files) "" else draft.attachments.joinToString { it.name }
                EditorHeading(Icons.Outlined.AttachFile, "Attachments", sections.files, names,
                    { sections.files = !sections.files }) {
                    if (enabled) IconButton({ sections.files = true; onDocument(null) }) {
                        Icon(Icons.Outlined.Add, "Attach file", tint = MaterialTheme.colorScheme.primary)
                    }
                }
                if (sections.files) EventFiles(draft, enabled, busy, onDocument, onDraft)
            }
        }
    }
}

@Composable
internal fun EventField(
    label: String, value: String, editable: Boolean, enabled: Boolean, multiline: Boolean = false,
    uri: Boolean = false, focusEmpty: Boolean = false, trailing: (@Composable () -> Unit)? = null,
    onEdit: (String) -> Unit,
) {
    if (!editable && value.isBlank() && trailing == null) return
    val focus = remember { FocusRequester() }
    OutlinedTextField(value, onEdit, Modifier.fillMaxWidth().focusRequester(focus).padding(top = 4.dp),
        label = { Text(label) }, trailingIcon = trailing, readOnly = !editable, enabled = enabled || !editable,
        singleLine = !multiline, minLines = if (multiline) 3 else 1,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (uri) KeyboardType.Uri else KeyboardType.Text,
            capitalization = if (uri) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
            autoCorrectEnabled = false, imeAction = when {
                multiline -> ImeAction.Default
                uri || trailing != null -> ImeAction.Done
                else -> ImeAction.Next
            }))
    LaunchedEffect(Unit) { if (focusEmpty && enabled) focus.requestFocus() }
}
