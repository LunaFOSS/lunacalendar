package com.lunacalendar.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.*
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.SeriesScope
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal fun storageWarning(from: EventStorage, to: EventStorage): String = when {
    to == EventStorage.ENCRYPTED ->
        "Encryption can’t undo past access or protect existing copies in other apps, notifications or backups."
    from == EventStorage.ENCRYPTED -> {
        val access = if (to == EventStorage.PRIVATE) "Anyone who opens Luna Calendar can read them." else to.accessNote
        "Events and attachments will lose vault protection. $access Notifications can show titles."
    }
    to == EventStorage.SYSTEM -> to.accessNote + " Other calendar apps may send reminders."
    else -> to.accessNote + " Other apps may still have copies."
}

@Composable
internal fun StorageImpact(from: EventStorage, to: EventStorage) {
    if (to == EventStorage.ENCRYPTED) {
        Text("Luna Calendar encrypts events and attachments in the vault. Unlock to view or edit them.",
            style = MaterialTheme.typography.bodyMedium)
    }
    val warning = to == EventStorage.ENCRYPTED || from == EventStorage.ENCRYPTED
    Text(storageWarning(from, to), style = MaterialTheme.typography.bodyMedium,
        color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun StorageChangeDialog(state: CalendarState, model: CalendarViewModel, requestAccess: () -> Unit) {
    val change = state.storageChange ?: return
    val from = state.storageCalendar(change.source)
    val source = change.source.storage
    val target = change.target
    val unlock = target == EventStorage.ENCRYPTED && !state.unlocked
    val permission = target == EventStorage.SYSTEM && !state.calendarAccess
    val moves = model.moves
    val enabled = !state.calendarBusy && !state.working && change.error == null
    val destination = state.moveDestination(change)
    val ready = !state.loading && from != null && (change.count ?: 0) > 0
    val series = state.editor?.series != null
    AlertDialog(
        onDismissRequest = moves::cancel,
        title = { Text("Change storage") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (from != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StorageIcon(source)
                        Text("${source.label} · ${from.name}", style = MaterialTheme.typography.titleSmall)
                    }
                }
                if (state.calendarBusy || (change.count == null && change.error == null)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (change.error != null || from == null) {
                    Text(change.error ?: "Source calendar unavailable.", color = MaterialTheme.colorScheme.error)
                    return@Column
                }
                if (series) {
                    val day = checkNotNull(state.editor).original.firstDay
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StorageNote(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)))
                        CalendarSelector(change.scope.ordinal, SeriesScope.entries, enabled, { it.label },
                            "Choose occurrences", moves::scope)
                    }
                }
                InlineChoices<EventStorage?>(EventStorage.entries.filterNot { it == source }, target,
                    { checkNotNull(it).label }, enabled) { moves.select(checkNotNull(it)) }
                if (target == null) return@Column
                if (!unlock && !permission && !state.loading) {
                    if (change.wholeCalendar) {
                        val name = state.destinationName(change, from.name)
                        val number = if (change.count == 1) "1 event" else "${change.count ?: "All"} events"
                        val removal = if (from.removable) "The original calendar will be removed."
                            else "The original calendar will be empty."
                        Text("$number will move to a new calendar named “$name”. This includes hidden events and entire series. $removal",
                            style = MaterialTheme.typography.bodyMedium)
                    } else {
                        val choices = state.storageCalendars(target)
                        if (choices.isEmpty()) {
                            Text("No writable calendars available.", color = MaterialTheme.colorScheme.error)
                        } else key(target) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Calendar", style = MaterialTheme.typography.bodyMedium)
                                CalendarSelector(choices.indexOf(destination), choices, enabled, { it.name }) {
                                    moves.destination(it.key.id)
                                }
                            }
                        }
                        if (destination?.visible == false) StorageNote("This calendar is hidden in Luna Calendar.")
                    }
                }
                StorageImpact(source, target)
                if (change.pausesExports) StorageNote("Scheduled exports of the original calendar will pause for review.")
                if (destination?.key in change.plaintextDestinations)
                    Text("Scheduled exports of this calendar will include these events in plain text.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                else if (destination?.key in change.scheduledDestinations)
                    StorageNote("Scheduled backups of this calendar will include the moved events.")
            }
        },
        confirmButton = {
            if (target != null && change.error == null) {
                when {
                    unlock -> TextButton(model::unlock, enabled = enabled && ready) {
                        Text(if (state.vaultExists) "Unlock" else "Set password")
                    }
                    permission -> TextButton(requestAccess, enabled = enabled && ready) { Text("Allow calendar access") }
                    else -> TextButton(moves::confirm, enabled = enabled && ready && (change.wholeCalendar || destination != null)) {
                        Text("Move to ${target.label}")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(moves::cancel, enabled = !state.calendarBusy) {
                Text(if (change.error == null) "Cancel" else "Close")
            }
        },
    )
}
