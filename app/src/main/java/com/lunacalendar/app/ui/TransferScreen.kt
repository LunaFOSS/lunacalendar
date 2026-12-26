package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.*
import com.lunacalendar.core.EventStorage

internal fun ExportOptions.plaintextContents(): String {
    val events = when {
        includesPrivate && includesEncrypted -> "private and encrypted events"
        includesPrivate -> "private events"
        includesEncrypted -> "encrypted events"
        else -> null
    }
    val details = if (includesHolidays) "holiday details" else null
    val content = listOfNotNull(events, details, "their attachments".takeIf { includesFiles })
    return "your " + when (content.size) {
        3 -> "${content[0]}, ${content[1]} and ${content[2]}"
        else -> content.joinToString(" and ")
    }
}

@Composable
internal fun TransferScreen(
    state: CalendarState, model: CalendarViewModel, requestAccess: () -> Unit, transferFile: (TransferFile) -> Unit,
) {
    val page = state.transfer ?: return
    val busy = state.calendarBusy
    val transfers = model.transfers
    BackHandler { transfers.cancelTransfer() }
    val title = when (page) {
        Transfer.Export -> "Export calendar"
        Transfer.SaveBackup -> "Encrypt backup"
        Transfer.OpenBackup -> "Open backup"
        Transfer.ConfirmPlaintext -> "Plaintext export"
        Transfer.ReadingSettings -> "Reading settings"
        is Transfer.Settings -> if (page.importing) "Import settings" else "Export settings"
        is Transfer.Restore -> {
            RestoreScreen(page, state, transfers, requestAccess)
            return
        }
    }
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader(title, busy, transfers::cancelTransfer,
            encrypted = page == Transfer.SaveBackup || page == Transfer.OpenBackup) {
            if (page is Transfer.Settings) {
                FilledTonalButton({
                    if (page.importing) transfers.importSettings() else transferFile(TransferFile.SETTINGS)
                }, enabled = !busy && page.selected.isNotEmpty()) { Text(if (page.importing) "Import" else "Export") }
            }
            if (page == Transfer.Export) {
                val options = state.exportOptions
                val valid = (options.includesSystem && state.calendarAccess && state.calendars.isNotEmpty()) ||
                    (options.includesPrivate && state.privateCalendars.isNotEmpty()) ||
                    (options.includesHolidays && state.holidayCountries.containsAll(options.holidayCountries)) ||
                    (options.includesEncrypted && state.vaultExists && (!state.unlocked ||
                        state.encryptedCalendars.isNotEmpty() || 0L in state.encryptedCategoryCounts))
                FilledTonalButton({ transferFile(options.format) }, enabled = valid && !busy && !state.loading) { Text("Export") }
            }
        }
        if (page is Transfer.Settings) {
            SettingsReview(page, busy, transfers::selectSettings)
            return@Column
        }
        if (page == Transfer.Export) {
            SettingsForm(maxSingleWidth = 560.dp, primary = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton({ model.schedules.open(state.exportOptions) }, Modifier.fillMaxWidth(), enabled = !busy && !state.loading) {
                        Text("Schedule export")
                    }
                    if (state.vaultExists && state.exportOptions.includesEncrypted &&
                        (!state.unlocked || state.exportEncryptedIds.isNotEmpty())) {
                        StorageNote("Scheduled exports with encrypted events wait for you to unlock the vault.")
                    }
                }
                ExportFormat(state, transfers::setExportOptions)
            }, secondary = {
                ExportSources(state, requestAccess, model::unlock, transfers::setExportOptions)
            })
            return@Column
        }
        key(page) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (page) {
                    Transfer.OpenBackup, Transfer.SaveBackup -> BackupPassword(page == Transfer.SaveBackup,
                        busy, state.error, transfers::backupPassword)
                    Transfer.ConfirmPlaintext -> {
                        val options = state.exportOptions
                        Text("Anyone with this file can read ${options.plaintextContents()}." +
                            if (options.includesFiles) "" else " Attachments are excluded.")
                        Button(transfers::exportPlaintext, Modifier.align(Alignment.End), enabled = !busy) {
                            Text("Export without encryption")
                        }
                    }
                    Transfer.Export, is Transfer.Settings, Transfer.ReadingSettings, is Transfer.Restore -> Unit
                }
            }
        }
    }
}

private data class Source<T>(val id: T, val name: String, val color: Int? = null)

@Composable
internal fun ExportChoices(state: CalendarState, requestAccess: () -> Unit, unlock: () -> Unit,
    change: (ExportOptions) -> Unit, includeSettings: Boolean = false) {
    ExportFormat(state, change, includeSettings)
    if (state.exportOptions.format != TransferFile.SETTINGS) ExportSources(state, requestAccess, unlock, change)
}

@Composable
private fun ExportFormat(state: CalendarState, change: (ExportOptions) -> Unit, includeSettings: Boolean = false) {
    val options = state.exportOptions
    val enabled = !state.calendarBusy
    val formats = listOf(TransferFile.BACKUP, TransferFile.PLAIN, TransferFile.ICS) +
        if (includeSettings) listOf(TransferFile.SETTINGS) else emptyList()
    Section("Format") {
        Column(Modifier.selectableGroup()) {
            formats.forEach { format ->
                val selected = options.format == format
                Row(Modifier.fillMaxWidth().heightIn(min = 50.dp)
                    .selectable(selected, enabled, role = Role.RadioButton) {
                        // A switch to a shareable file starts with system entries only.
                        if (selected) return@selectable
                        val systemOnly = format == TransferFile.ICS && options.includesSystem && state.calendars.isNotEmpty()
                        change(options.copy(format = format,
                            privateCalendars = if (systemOnly) emptySet() else options.privateCalendars,
                            holidayCountries = if (systemOnly) emptySet() else options.holidayCountries,
                            encryptedCalendars = if (systemOnly || !state.vaultExists) emptySet() else options.encryptedCalendars))
                    }.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RadioButton(selected, null, enabled = enabled)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val (label, detail) = when (format) {
                            TransferFile.BACKUP -> "Encrypted backup" to "A password protects all selected events and included attachments."
                            TransferFile.SETTINGS -> "Settings" to "Plaintext preferences and calendar rules. Excludes personal holiday details."
                            TransferFile.PLAIN -> "Plaintext backup" to "Anyone with the file can read all selected events and included attachments."
                            else -> ".ics" to "One plaintext calendar without attachments or storage types."
                        }
                        Text(label, style = MaterialTheme.typography.titleMedium)
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (options.format == TransferFile.PLAIN || options.format == TransferFile.BACKUP) {
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            CheckRow("Include attachments", options.attachments, enabled) { change(options.copy(attachments = it)) }
        }
    }
}

@Composable
private fun ExportSources(state: CalendarState, requestAccess: () -> Unit, unlock: () -> Unit,
    change: (ExportOptions) -> Unit) {
    val options = state.exportOptions
    val enabled = !state.calendarBusy
    if (state.calendarAccess) {
        val sources = state.calendars.map { Source(it.id, it.name, state.preferences.calendarRules[it.id]?.color ?: it.color) }
        SourceSection("System calendars", sources, options.system, enabled) { change(options.copy(system = it)) }
    } else TextButton(requestAccess, enabled = enabled) { Text("Allow calendar access") }
    if (state.privateCalendars.isNotEmpty()) {
        val sources = state.privateCalendars.map { Source(it.id, it.name, state.preferences.calendarRules[it.id]?.color ?: it.color) }
        SourceSection("Private calendars", sources, options.privateCalendars, enabled) {
            change(options.copy(privateCalendars = it))
        }
    }
    if (state.vaultExists) {
        if (state.unlocked) {
            val sources = buildList {
                if (0L in state.encryptedCategoryCounts) add(Source(0L, "Personal", 0xff3974c1.toInt()))
                state.encryptedCalendars.forEach { add(Source(it.id, it.name, it.color)) }
            }
            SourceSection("Encrypted events", sources, options.encryptedCalendars, enabled) {
                change(options.copy(encryptedCalendars = it))
            }
        } else Section("Encrypted events") {
            val label = if (options.encryptedCalendars.isNullOrEmpty()) "All encrypted events" else "Selected calendars"
            CheckRow(label, options.includesEncrypted, enabled, end = {
                TextButton(unlock, enabled = enabled) { Text("Unlock") }
            }) { change(options.copy(encryptedCalendars = if (it) null else emptySet())) }
        }
    }
    if (state.holidayCountries.isNotEmpty()) {
        val sources = remember(state.holidayCountries) {
            state.holidayCountries.map { Source(it, holidayCountryName(it)) }.sortedBy { it.name }
        }
        SourceSection("Holiday details", sources, options.holidayCountries, enabled,
            note = "Only holidays with personal details, including hidden dates.") {
            change(options.copy(holidayCountries = it))
        }
    }
}

@Composable
private fun <T> SourceSection(title: String, sources: List<Source<T>>, selected: Set<T>?, enabled: Boolean,
    note: String? = null, change: (Set<T>) -> Unit) {
    val all = sources.mapTo(linkedSetOf()) { it.id }
    val checked = selected ?: all
    Section(title) {
        if (note != null) Text(note, Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (sources.isEmpty()) Text("No calendars", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (sources.size > 1) {
            CheckRow("All", checked.containsAll(all), enabled, partial = checked.isNotEmpty()) { change(if (it) all else emptySet()) }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        }
        sources.forEach { source ->
            CheckRow(source.name, source.id in checked, enabled, source.color) {
                change(if (it) checked + source.id else checked - source.id)
            }
        }
    }
}

@Composable
private fun CheckRow(
    label: String, checked: Boolean, enabled: Boolean, color: Int? = null, storage: EventStorage? = null,
    holiday: Boolean = false, partial: Boolean = false, detail: String? = null,
    end: @Composable () -> Unit = {}, update: (Boolean) -> Unit,
) {
    val state = when {
        checked -> ToggleableState.On
        partial -> ToggleableState.Indeterminate
        else -> ToggleableState.Off
    }
    Row(Modifier.fillMaxWidth().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 50.dp).triStateToggleable(state, enabled, Role.Checkbox) { update(!checked) }
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TriStateCheckbox(state, null, enabled = enabled)
            if (color != null) {
                val fill = if (color == 0) MaterialTheme.colorScheme.primary else Color(color or 0xff000000.toInt())
                Spacer(Modifier.size(12.dp).background(fill, CircleShape))
            }
            Column(Modifier.weight(1f)) {
                Text(label, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (detail != null) StorageNote(detail)
                if (storage != null) Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(if (holiday) Icons.Outlined.Celebration else storage.icon, null, Modifier.size(14.dp))
                    Text(if (holiday) "Holiday details" else storage.label, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        end()
    }
}

@Composable
private fun RestoreScreen(
    page: Transfer.Restore, state: CalendarState, transfers: CalendarTransfers, requestAccess: () -> Unit,
) {
    val groups = page.groups
    // A holiday can be reattached to its date or imported as an ordinary Private event.
    val storage = if (groups.any { it.holidayCountry != null }) null else groups.map { it.storage }.distinct().singleOrNull()
    val all = remember(page) { groups.indices.toSet() }
    var options by remember(page) {
        val target = RestoreTarget.entries.single { it.storage == storage }
        mutableStateOf(RestoreOptions(all, target))
    }
    var choosing by remember(page) { mutableStateOf<Int?>(null) }
    val index = choosing
    if (index != null) {
        val items = remember(index) { transfers.eventChoices(index) }
        EventSelection(items, options.excludedEvents[index].orEmpty(), { choosing = null }) { excluded ->
            val calendars = if (excluded.size == items.size) options.calendars - index else options.calendars + index
            options = options.copy(calendars = calendars, excludedEvents = options.excludedEvents + (index to excluded))
            choosing = null
        }
        return
    }
    var confirming by remember(options) { mutableStateOf(false) }
    val selected = options.calendars.map { groups[it] }
    val holidays = selected.any { it.holidayCountry != null }
    val reducesProtection = selected.any { options.target.reducesProtection(it.storage) }
    val publishes = selected.any { options.target.destination(it.storage) == EventStorage.SYSTEM }
    val enabled = !state.calendarBusy
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Import backup", !enabled, transfers::cancelTransfer, encrypted = !page.plain) {
            FilledTonalButton({
                if (reducesProtection) confirming = true else transfers.restoreBackup(options)
            }, enabled = enabled && selected.isNotEmpty() && (!publishes || state.calendarAccess)) { Text("Import") }
        }
        SettingsForm(maxSingleWidth = 560.dp, primary = {
            Section("Destination") {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val targets = RestoreTarget.entries.filter { storage == null || it != RestoreTarget.ORIGINAL }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val columns = if (targets.size == 4 && maxWidth < 330.dp) 2 else targets.size
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (row in targets.chunked(columns)) {
                                InlineChoices(row, options.target, RestoreTarget::label, enabled) {
                                    if (it != options.target) options = options.copy(target = it, replaceHolidayDetails = false)
                                }
                            }
                        }
                    }
                    Text(when (options.target) {
                        RestoreTarget.ORIGINAL -> when {
                            !holidays -> "Keeps each calendar’s storage type."
                            selected.all { it.holidayCountry != null } -> "Restores details to matching holidays."
                            else -> "Keeps each calendar’s storage type and restores details to matching holidays."
                        } + if (publishes) " Apps with calendar access can read system events." else ""
                        RestoreTarget.SYSTEM -> "Apps with calendar access can read all imported events."
                        RestoreTarget.PRIVATE -> "Stores all imported events in Luna Calendar without vault encryption."
                        RestoreTarget.ENCRYPTED -> "Stores imported events in the encrypted vault."
                    }, style = MaterialTheme.typography.bodyMedium,
                        color = if (reducesProtection) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (holidays) StorageNote(if (options.target == RestoreTarget.ORIGINAL)
                        "Luna stores holiday details unencrypted. Choose which dates appear in Settings → Holidays."
                    else "Holidays become separate all-day events.")
                    if (publishes && !state.calendarAccess) {
                        TextButton(requestAccess, enabled = enabled) { Text("Allow calendar access") }
                    }
                }
                if (selected.any { it.holidayCountry == null && options.target.destination(it.storage) == it.storage }) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    CheckRow("Merge matching calendars", options.mergeMatchingCalendars, enabled,
                        detail = if (options.mergeMatchingCalendars)
                            "Matches by name and storage. Keeps existing settings and skips identical events."
                        else "Imports separate copies, including identical events.") {
                        options = options.copy(mergeMatchingCalendars = it)
                    }
                }
                if (holidays && options.target == RestoreTarget.ORIGINAL) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    CheckRow("Replace existing holiday details", options.replaceHolidayDetails, enabled) {
                        options = options.copy(replaceHolidayDetails = it)
                    }
                }
                if (groups.any { it.fileCount > 0 }) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    CheckRow("Include attachments", options.attachments, enabled) { options = options.copy(attachments = it) }
                }
            }
        }, secondary = {
            Section(if (page.plain) "Plaintext backup" else "Encrypted backup") {
                if (all.size > 1) {
                    CheckRow("All calendars", options.calendars == all && options.excludedEvents.values.all { it.isEmpty() },
                        enabled, partial = options.calendars.isNotEmpty()) { options = options.copy(calendars = if (it) all else emptySet(), excludedEvents = emptyMap()) }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                }
                groups.forEachIndexed { i, group ->
                    val checked = i in options.calendars
                    val included = group.count - options.excludedEvents[i].orEmpty().size
                    CheckRow(group.name, checked, enabled, group.color, group.storage, holiday = group.holidayCountry != null, end = {
                        TextButton({ choosing = i }, enabled = enabled && group.count > 0) {
                            Text(when {
                                included != group.count -> "$included of ${group.count}"
                                group.count == 1 -> "1 event"
                                else -> "${group.count} events"
                            })
                            Icon(Icons.Outlined.ChevronRight, "Choose events in ${group.name}", Modifier.size(18.dp))
                        }
                    }) {
                        options = options.copy(calendars = if (it) options.calendars + i else options.calendars - i,
                            excludedEvents = if (it && included == 0) options.excludedEvents - i else options.excludedEvents)
                    }
                }
            }
        })
    }
    if (confirming) AlertDialog(onDismissRequest = { confirming = false },
        title = { Text(if (publishes) "Import to system calendars?" else "Import without encryption?") },
        text = { Text(if (publishes) "Apps with calendar access can read the imported events, including those previously stored only in Luna Calendar."
            else "Anyone who opens Luna Calendar will be able to read the imported events, even while the vault is locked.") },
        dismissButton = { TextButton({ confirming = false }) { Text("Cancel") } },
        confirmButton = { TextButton({ confirming = false; transfers.restoreBackup(options, confirmLessProtection = true) }) {
            Text(if (publishes) "Import to system" else "Import as private", color = MaterialTheme.colorScheme.error)
        } })
}

@Composable
private fun ColumnScope.BackupPassword(save: Boolean, busy: Boolean, error: String?, onSubmit: (CharArray) -> Unit) {
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var issue by remember(error) { mutableStateOf(error) }
    fun submit() {
        if (password.isEmpty() || busy) return
        issue = when {
            save && password.length < 8 -> "Use at least 8 characters"
            save && password != confirmation -> "Passwords differ"
            else -> null
        }
        if (issue == null) {
            onSubmit(password.toCharArray())
            password = ""
            confirmation = ""
        }
    }
    if (save) Text("Choose a password for this file. You’ll need it to import the backup.")
    PasswordField(password, "Backup password", !busy, { password = it; issue = null },
        imeAction = if (save) ImeAction.Next else ImeAction.Done, onDone = ::submit)
    if (save) PasswordField(confirmation, "Confirm password", !busy, { confirmation = it; issue = null },
        imeAction = ImeAction.Done, onDone = ::submit)
    issue?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Button(::submit, Modifier.align(Alignment.End), enabled = password.isNotEmpty() && !busy) {
        Text(if (save) "Save backup" else "Open")
    }
}
