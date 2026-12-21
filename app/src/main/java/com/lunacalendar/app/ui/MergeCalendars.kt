package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.*
import kotlinx.coroutines.CancellationException

internal data class MergePreview(val count: Int, val schedules: List<ExportPlan>)

@Composable
internal fun MergeCalendars(
    state: CalendarState, select: (MergeSelection?) -> Unit, preview: suspend (CalendarSource) -> MergePreview,
    unlock: () -> Unit, requestAccess: () -> Unit, move: (CalendarMerge) -> Unit,
) {
    val selection = state.mergeSelection ?: return
    val back = { select(null) }
    BackHandler(onBack = back)
    val choices = state.mergeChoices()
    val from = choices.find { it.source == selection.source && it.hasSource }
    var target by remember(from) { mutableStateOf<CalendarSource?>(null) }
    val destinations = choices.filter { it.source != selection.source }
    val into = destinations.find { it.source == target }
    val remove = from?.removable == true && !selection.keepSource
    var menu by remember { mutableStateOf(false) }
    var confirm by remember(from, into) { mutableStateOf(false) }
    var review by remember(from) { mutableStateOf<MergePreview?>(null) }
    var failed by remember(from) { mutableStateOf(false) }
    LaunchedEffect(from) {
        if (from != null) try {
            review = preview(from.source)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) { failed = true }
    }
    val count = review?.count ?: 0
    val size = if (count == 1) "1 event" else "$count events"
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Merge calendars", false, back) {
            FilledTonalButton({ confirm = true }, enabled = count > 0 && into != null && !state.loading) { Text("Merge") }
        }
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Section("From") {
                Box {
                    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable { menu = true }
                        .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (from == null) Text("Choose calendar", Modifier.weight(1f))
                        else {
                            CalendarIdentity(from.name, from.color, from.source.storage, !from.visible)
                            when {
                                failed -> Text("Unavailable", color = MaterialTheme.colorScheme.error)
                                review == null -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                else -> Text(size, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        Icon(Icons.Outlined.ExpandMore, "Source calendar")
                    }
                    ChoiceMenu(menu, { menu = false }) {
                        choices.filter { it.hasSource }.forEach { choice ->
                            ChoiceItem("${choice.name} · ${choice.source.storage.label}", choice == from,
                                choice.source.storage.icon) {
                                select(MergeSelection(choice.source))
                                menu = false
                            }
                        }
                        if (choices.none { it.hasSource }) {
                            Text("No events available", Modifier.padding(16.dp))
                        }
                    }
                }
            }
            if (from != null && count > 0) {
                if (destinations.isNotEmpty()) Section("Into") {
                    for (item in destinations) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp)
                            .selectable(item == into, role = Role.RadioButton) { target = item.source }
                            .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            RadioButton(item == into, null)
                            CalendarIdentity(item.name, item.color, item.source.storage, !item.visible)
                        }
                    }
                }
                if (from.removable) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(remove, role = Role.Checkbox) { select(selection.copy(keepSource = !it)) }
                        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Checkbox(remove, null)
                        Text("Remove the empty source calendar")
                    }
                }
            }
            if (!state.unlocked) TextButton(unlock, enabled = !state.loading) {
                Icon(Icons.Outlined.Lock, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (state.vaultExists) "Unlock encrypted calendars" else "Set up encrypted storage")
            }
            if (!state.calendarAccess) TextButton(requestAccess) { Text("Allow calendar access") }
        }
    }
    if (confirm && from != null && into != null && count > 0) {
        val request = CalendarMerge(from.source, into.source, remove, count)
        val plans = review?.schedules.orEmpty().filter { it.enabled }
        val targetPlans = plans.filter { into.source.id in it.calendarIds(into.source.storage) }
        val plaintext = targetPlans.any { it.format == TransferFile.ICS || it.format == TransferFile.PLAIN }
        val paused = plans.any { !it.afterMerge(request).enabled }
        AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Move $size?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val origin = from.description(request.changesStorage)
                    val destination = into.description(request.changesStorage)
                    Text("Move all events from $origin to $destination, including hidden events and entire series." +
                        if (remove) " The empty source calendar will be removed." else "")
                    if (request.changesStorage) StorageImpact(from.source.storage, into.source.storage)
                    if (!into.visible) StorageNote("The destination calendar is hidden in Luna Calendar.")
                    if (plaintext) Text("Scheduled exports of $destination will include these events in plain text.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    else if (targetPlans.isNotEmpty()) StorageNote("Scheduled backups of $destination will include these events.")
                    if (paused) StorageNote("Schedules for $origin that exclude $destination will pause.")
                }
            },
            dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
            confirmButton = { TextButton({ confirm = false; move(request) }) { Text("Move events") } })
    }
}

private fun MergeChoice.description(includeStorage: Boolean) =
    if (includeStorage) "$name (${source.storage.label})" else name
