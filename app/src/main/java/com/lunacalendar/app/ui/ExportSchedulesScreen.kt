package com.lunacalendar.app.ui

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.lunacalendar.app.model.*
import com.lunacalendar.core.EventStorage
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun ExportSchedulesScreen(
    state: CalendarState, model: CalendarViewModel, requestAccess: () -> Unit, pickFolder: () -> Unit,
) {
    val control = model.schedules
    val current by control.screen.collectAsState()
    val screen = current ?: return
    val draft = screen.draft
    BackHandler { if (!screen.busy) control.close() }
    if (draft == null) {
        ExportPlanList(state, screen.plans, screen.running, screen.busy, control::close, control::newPlan,
            control::edit, control::enabled, control::runNow, control::delete)
    } else {
        val original = screen.plans.find { it.id == draft.id }
        key(draft.id) {
            ExportPlanEditor(state, draft, original, screen.busy, control::close, control::change,
                requestAccess, model::unlock, pickFolder, control::save)
        }
    }
}

private fun ExportUnit.label(n: Int?) = name.lowercase().let { if (n == 1) it.dropLast(1) else it }

private fun ExportPlan.summary(state: CalendarState): String {
    val interval = if (every == 1) "Every ${unit.label(1)}" else "Every $every ${unit.label(every)}"
    if (format == TransferFile.SETTINGS) return interval
    val types = EventStorage.entries.filter { calendarIds(it).isNotEmpty() }
    if (types.isEmpty()) {
        val country = options.holidayCountries.singleOrNull()?.let(::holidayCountryName)
        return listOfNotNull(interval, "Holiday details", country).joinToString(" · ")
    }
    if (types.size > 1 || options.includesHolidays) {
        val labels = types.map { it.label } + listOfNotNull("Holiday details".takeIf { options.includesHolidays })
        return "$interval · " + labels.joinToString(", ")
    }
    val storage = types.single()
    val id = calendarIds(storage).singleOrNull()
    val calendar = when (storage) {
        EventStorage.SYSTEM -> if (state.calendarAccess) state.calendars.find { it.id == id }?.name else null
        EventStorage.PRIVATE -> state.privateCalendars.find { it.id == id }?.name
        EventStorage.ENCRYPTED -> when {
            !state.unlocked -> null
            id == 0L -> "Personal"
            else -> state.encryptedCalendars.find { it.id == id }?.name
        }
    }
    return listOfNotNull(interval, storage.label, calendar).joinToString(" · ")
}

@Composable
internal fun ExportPlanList(
    state: CalendarState, plans: List<ExportPlan>, running: Set<String>, busy: Boolean, back: () -> Unit, add: () -> Unit,
    edit: (ExportPlan) -> Unit, enable: (ExportPlan, Boolean) -> Unit, run: (ExportPlan) -> Unit,
    delete: (ExportPlan) -> Unit,
) {
    var removing by remember { mutableStateOf<String?>(null) }
    val clock24 = DateFormat.is24HourFormat(LocalContext.current)
    val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    val time = DateTimeFormatter.ofPattern(if (clock24) "HH:mm" else "h:mm a")
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Scheduled exports", busy, back) {
            if (plans.isNotEmpty()) IconButton(add, enabled = !busy) {
                Icon(Icons.Outlined.Add, "Add schedule", tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (plans.isEmpty()) {
            if (!busy) {
                Spacer(Modifier.height(36.dp))
                Text("No scheduled exports", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(add) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add schedule")
                }
            }
            return@Column
        }
        LazyColumn(Modifier.widthIn(max = 560.dp).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(plans, key = { it.id }) { plan ->
                val active = plan.id in running
                val enabled = !busy && !active
                val kind = when (plan.format) {
                    TransferFile.ICS -> ".ics"
                    TransferFile.PLAIN -> "Plaintext backup"
                    TransferFile.BACKUP -> "Encrypted backup"
                    else -> "Settings"
                }
                val scheme = MaterialTheme.colorScheme
                Surface(shape = MaterialTheme.shapes.medium, color = scheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(kind, style = MaterialTheme.typography.titleMedium)
                                Text(plan.summary(state), style = MaterialTheme.typography.bodyMedium,
                                    color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Switch(plan.enabled, { enable(plan, it) }, enabled = enabled, modifier = Modifier.semantics {
                                contentDescription = if (plan.enabled) "Pause schedule" else "Resume schedule"
                            })
                        }
                        Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.FolderOpen, null, Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
                            Spacer(Modifier.width(8.dp))
                            Text(plan.folderLabel(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        val due = plan.next <= LocalDateTime.now()
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                            if (plan.issue != null && !active) {
                                val waiting = due && plan.needsVault && !state.unlocked
                                Text(plan.issue, color = if (waiting) scheme.primary else scheme.error)
                            }
                            when {
                                active -> Text("Exporting…")
                                !plan.enabled -> Text("Paused")
                                else -> Row {
                                    Text(if (due) "Due" else "Next", Modifier.widthIn(min = 44.dp))
                                    Text("${plan.next.format(date)} · ${plan.next.format(time)}")
                                }
                            }
                            plan.last?.let {
                                val last = Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
                                Row {
                                    Text("Last", Modifier.widthIn(min = 44.dp), color = scheme.onSurfaceVariant)
                                    Text("${last.format(date)} · ${last.format(time)}", color = scheme.onSurfaceVariant)
                                }
                            }
                        }
                        HorizontalDivider(Modifier.padding(top = 12.dp, end = 6.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ run(plan) }, enabled = enabled) { Text("Run now") }
                            Spacer(Modifier.weight(1f))
                            IconButton({ edit(plan) }, enabled = enabled) {
                                Icon(Icons.Outlined.Edit, "Edit schedule", Modifier.size(20.dp))
                            }
                            IconButton({ removing = plan.id }, enabled = enabled) {
                                Icon(Icons.Outlined.DeleteOutline, "Delete schedule", Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }
    plans.find { it.id == removing }?.let { plan ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("Delete schedule?") },
            text = { Text("Previously exported files will stay in the folder.") },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton({ removing = null; delete(plan) }, enabled = !busy && plan.id !in running) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            })
    }
}

@Composable
internal fun ExportPlanEditor(
    state: CalendarState, plan: ExportPlan, original: ExportPlan?, busy: Boolean, back: () -> Unit,
    change: (ExportPlan) -> Unit, requestAccess: () -> Unit, unlock: () -> Unit, pickFolder: () -> Unit,
    save: (CharArray?, Boolean) -> Unit,
) {
    val enabled = !busy && !state.working
    val options = plan.options
    val backup = plan.format == TransferFile.BACKUP
    val kept = original?.format == TransferFile.BACKUP
    val locked = (plan.needsVault || original?.needsVault == true) && !state.unlocked
    val system = state.exportSystemIds
    val encrypted = state.exportEncryptedIds
    val privateIds = state.exportPrivateIds
    val selectedSystem = options.system ?: system
    val selectedEncrypted = options.encryptedCalendars ?: encrypted
    val selectedPrivate = options.privateCalendars ?: privateIds
    val settings = plan.format == TransferFile.SETTINGS
    val needsVault = plan.needsVault && (!state.unlocked || selectedEncrypted.isNotEmpty())
    val missing = !settings && !state.loading && (
        state.calendarAccess && !system.containsAll(selectedSystem) ||
            !privateIds.containsAll(selectedPrivate) ||
            !state.holidayCountries.containsAll(options.holidayCountries) ||
            state.unlocked && !encrypted.containsAll(selectedEncrypted))
    var every by remember { mutableStateOf(plan.every.toString()) }
    var password by remember(backup, locked) { mutableStateOf("") }
    var confirmation by remember(backup, locked) { mutableStateOf("") }
    var confirmPlain by remember(plan, locked, selectedSystem, selectedPrivate, selectedEncrypted) { mutableStateOf(false) }
    fun clearPassword() {
        password = ""
        confirmation = ""
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        clearPassword()
        confirmPlain = false
    }
    val issue = when {
        !backup || kept && password.isEmpty() && confirmation.isEmpty() -> null
        password.length < 8 -> "Use at least 8 characters"
        password != confirmation -> "Passwords differ"
        else -> null
    }
    val selected = options.copy(system = selectedSystem, privateCalendars = selectedPrivate, encryptedCalendars = selectedEncrypted)
    val sources = settings || (!missing && !state.loading && selected.hasSources &&
        (selectedSystem.isEmpty() || state.calendarAccess) && (selectedEncrypted.isEmpty() || state.vaultExists))
    val ready = enabled && every.toIntOrNull() in 1..999 && plan.folder.isNotBlank() && sources && !locked && issue == null
    fun submit() {
        if (!ready) return
        if (selected.confirmPlaintext) confirmPlain = true
        else {
            save(if (backup && password.isNotEmpty()) password.toCharArray() else null, false)
            clearPassword()
        }
    }

    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader(if (original == null) "Schedule export" else "Edit schedule", busy, back) {
            if (locked && state.vaultExists) {
                FilledTonalButton(unlock, enabled = enabled) { Text("Unlock") }
            } else FilledTonalButton(::submit, enabled = ready) { Text("Save") }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val wide = maxWidth >= 720.dp
            val modifier = Modifier.widthIn(max = if (wide) 1040.dp else 560.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(16.dp)
            val spacing = Arrangement.spacedBy(16.dp)
            val schedule: @Composable () -> Unit = {
                Section("Schedule") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            NumberField("Every", every, 999, Modifier.width(92.dp)) { text ->
                                if (enabled) {
                                    every = text
                                    text.toIntOrNull()?.takeIf { it in 1..999 }?.let { change(plan.copy(every = it)) }
                                }
                            }
                            Options(plan.unit, ExportUnit.entries, { it.label(every.toIntOrNull()) }, Modifier.weight(1f)) {
                                if (enabled) change(plan.copy(unit = it))
                            }
                        }
                        ScheduleDate("Start", plan.start.toLocalDate(), enabled, onDate = {
                            change(plan.copy(start = it.atTime(plan.start.toLocalTime())))
                        }) {
                            ScheduleTime("Start time", plan.start.toLocalTime(), enabled) {
                                change(plan.copy(start = plan.start.toLocalDate().atTime(it)))
                            }
                        }
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled, onClick = pickFolder),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Outlined.FolderOpen, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(if (plan.folder.isBlank()) "Choose folder" else plan.folderLabel(), Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.primary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.Outlined.ChevronRight, "Choose export folder", Modifier.size(20.dp))
                        }
                        if (needsVault) Text("If the vault is locked, this export runs when you unlock it.",
                            Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (missing) {
                            Text("A selected calendar is unavailable.", color = MaterialTheme.colorScheme.error)
                            TextButton({
                                change(plan.copy(options = options.copy(
                                    system = if (state.calendarAccess) options.system?.intersect(system) else options.system,
                                    privateCalendars = options.privateCalendars?.intersect(privateIds),
                                    holidayCountries = options.holidayCountries.intersect(state.holidayCountries),
                                    encryptedCalendars = if (state.unlocked) options.encryptedCalendars?.intersect(encrypted)
                                        else options.encryptedCalendars,
                                )))
                            }, enabled = enabled) { Text("Remove unavailable calendars") }
                        }
                    }
                }
                if (backup && plan.folder.isNotBlank() && !locked) {
                    Section("Encryption") {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Android Keystore protects the saved backup password." +
                                if (kept) " Leave both fields empty to keep it." else "",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            PasswordField(password, "Backup password", enabled, { password = it })
                            PasswordField(confirmation, "Confirm password", enabled, { confirmation = it },
                                imeAction = ImeAction.Done, onDone = ::submit)
                            if (issue != null && (password.isNotEmpty() || confirmation.isNotEmpty())) {
                                Text(issue, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
            val selection: @Composable () -> Unit = {
                ExportChoices(state.copy(exportOptions = options, calendarBusy = !enabled), requestAccess, unlock,
                    { change(plan.copy(options = it)) }, includeSettings = true)
            }
            if (wide) Row(modifier, horizontalArrangement = spacing) {
                Column(Modifier.weight(1f), verticalArrangement = spacing) { schedule() }
                Column(Modifier.weight(1f), verticalArrangement = spacing) { selection() }
            } else Column(modifier, verticalArrangement = spacing) {
                schedule()
                selection()
            }
        }
    }
    if (confirmPlain && ready) {
        AlertDialog(onDismissRequest = { confirmPlain = false }, title = { Text("Schedule plaintext exports?") },
            text = {
                Text("Anyone with access to this folder can read ${selected.plaintextContents()} in every export.")
            },
            dismissButton = { TextButton({ confirmPlain = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton({ confirmPlain = false; save(null, true) }) {
                    Text("Schedule plaintext exports", color = MaterialTheme.colorScheme.error)
                }
            })
    }
}
