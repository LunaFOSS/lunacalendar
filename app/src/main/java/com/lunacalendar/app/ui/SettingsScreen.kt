package com.lunacalendar.app.ui

import android.app.NotificationManager
import android.content.Intent
import android.content.res.Configuration
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.categoryCounts
import java.time.DayOfWeek
import java.time.format.TextStyle

private val CalendarRule.hasNotifications get() = timedReminders.isNotEmpty() || allDayReminders.isNotEmpty()

@Composable
internal fun SettingsScreen(state: CalendarState, model: CalendarViewModel, requestAccess: () -> Unit,
    pickFile: () -> Unit, requestNotifications: () -> Unit, transferFile: (TransferFile) -> Unit = {}) {
    val prefs = state.preferences
    val update = model::setPreferences
    val scroll = rememberScrollState()
    var editing by remember(state.unlocked) { mutableStateOf<CalendarSource?>(null) }
    var markersOpen by rememberSaveable { mutableStateOf(false) }
    var holidaysOpen by rememberSaveable { mutableStateOf(false) }
    var storageHelp by remember { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }
    var licenses by rememberSaveable { mutableStateOf(false) }
    var searching by remember(state.unlocked) { mutableStateOf(false) }
    var query by remember(state.unlocked) { mutableStateOf("") }
    var deleteVault by remember(state.unlocked, state.vaultExists) { mutableStateOf(false) }
    if (state.transfer != null) {
        TransferScreen(state, model, requestAccess, transferFile)
        return
    }
    val imported = state.importing
    if (imported != null) {
        CalendarOptions(state.importOptions ?: CalendarImportOptions(imported.name.orEmpty()),
            onChange = model::setImportOptions, imported = imported, busy = state.calendarBusy,
            onBack = model::cancelImport, calendarAccess = state.calendarAccess, requestAccess = requestAccess,
            onSave = { options ->
                val rule = options.rule
                if (options.storage != EventStorage.ENCRYPTED &&
                    (rule.hasNotifications || options.selectedEvents(imported).any { it.reminders.isNotEmpty() })
                ) requestNotifications()
                model.importCalendar(options.name, rule.color ?: imported.color ?: DEFAULT_CALENDAR_COLOR, rule, options.storage)
            })
        return
    }
    val encrypted = if (state.unlocked) state.encryptedCalendars else emptyList()
    val selected = editing
    var editingCategories by remember(selected, state.unlocked) { mutableStateOf(false) }
    val categoryCalendar = selected?.let { state.categoryCalendar(it) }
    if (selected != null && categoryCalendar != null && selected.encrypted && selected.id == 0L) {
        BulkCategories(categoryCalendar, state.calendarBusy, back = { editing = null },
            load = { model.categorySnapshot(selected) }) { plan ->
            model.editCategories(selected, plan) { editing = null }
        }
        return
    }
    if (state.mergeSelection != null) {
        MergeCalendars(state, model::setMergeSelection, model::mergePreview, model::unlock, requestAccess) {
            editing = null
            model.mergeCalendars(it)
        }
        return
    }
    val mergeChoices = state.mergeChoices()
    val vaultCalendar = encrypted.find { selected?.encrypted == true && it.id == selected.id }
    val calendar = when {
        selected == null -> null
        selected.encrypted -> vaultCalendar?.let {
            DeviceCalendar(it.id, it.name, true, it.color, imported = true,
                categoryCounts = state.encryptedCategoryCounts[it.id].orEmpty())
        }
        selected.isPrivate -> state.privateCalendars.find { it.id == selected.id }
        state.calendarAccess -> state.displayCalendars.find { it.id == selected.id }
        else -> null
    }
    if (calendar != null) {
        val rule = vaultCalendar?.asRule() ?: prefs.calendarRules[calendar.id] ?: CalendarRule()
        val saved = CalendarImportOptions(calendar.name, rule, checkNotNull(selected).storage)
        var options by remember(selected) { mutableStateOf(saved) }
        if (editingCategories && categoryCalendar != null) {
            BulkCategories(categoryCalendar, state.calendarBusy, back = { editingCategories = false },
                load = { model.categorySnapshot(categoryCalendar.source) }) { plan ->
                model.editCategories(categoryCalendar.source, plan) {
                    options = options.copy(rule = options.rule.copy(
                        hiddenCategories = plan.updateVisibility(options.rule.hiddenCategories)))
                    editingCategories = false
                }
            }
            return
        }
        CalendarOptions(options, onChange = { options = it }, calendar = calendar, busy = state.calendarBusy,
            onMove = if (!calendar.writable || state.calendarBusy) null else ({
                if (options != saved) model.message("Save calendar changes before changing storage.")
                else model.moves.open(selected)
            }),
            onEditCategories = if (categoryCalendar == null) null else ({ editingCategories = true }),
            onMerge = if (mergeChoices.any { it.source == selected && it.hasSource }) ({
                if (options != saved) model.message("Save calendar changes before merging.")
                else model.setMergeSelection(MergeSelection(selected))
            }) else null,
            onBack = { editing = null }, onRemove = {
                editing = null
                if (vaultCalendar != null) model.removeEncryptedCalendar(vaultCalendar.id)
                else model.removeCalendar(calendar.id)
            }, onSave = { value ->
                if (value.rule.hasNotifications) requestNotifications()
                if (vaultCalendar != null) {
                    model.updateEncryptedCalendar(vaultCalendar.id, value.rule, vaultCalendar.visible, value.name)
                } else if (calendar.writable && calendar.name != value.name) {
                    model.updateCalendar(calendar.id, value.rule, value.name)
                } else update(prefs.withRule(calendar.id, value.rule))
                editing = null
            })
        return
    }
    if (markersOpen) {
        MarkerSettings(prefs.eventMarkers, { markersOpen = false }) { update(prefs.copy(eventMarkers = it)) }
        return
    }
    if (holidaysOpen) {
        HolidaysScreen(prefs.holidays, model::holidayRegions, { holidaysOpen = false },
            model::holidayChoices, requestNotifications) {
            update(prefs.copy(holidays = it))
        }
        return
    }
    if (storageHelp) {
        StorageHelp { storageHelp = false }
        return
    }
    if (licenses) {
        LunaLicenses { licenses = false }
        return
    }
    if (about) {
        AboutScreen({ about = false }, { licenses = true })
        return
    }
    fun closeSearch() { searching = false; query = "" }
    BackHandler(searching) { closeSearch() }
    val words = remember(query) { query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() } }
    fun matches(keywords: String) = words.all { keywords.contains(it, ignoreCase = true) }
    val display = matches("Display view month agenda day week numbers starts on wrap titles in full month")
    val markers = matches("Display event markers calendar widget icons compact corners backgrounds hidden system private encrypted holiday")
    val calendars = matches("Calendars calendar access system private encrypted merge import export scheduled exports backup restore events ics lunacal notifications categories")
    val accounts = matches("Calendars show account calendars synced Google Exchange read only")
    val holidays = matches("Calendars holidays country region public state province bank school " +
        prefs.holidays.joinToString(" ") { it.name })
    val storage = matches("Calendars event storage system private encrypted help")
    val security = state.vaultExists && matches("Encrypted events lock unlock vault personal storage password categories device credential delete")
    val appearance = matches("Appearance theme accent custom colors background cards text interface size scale zoom " +
        ThemeMode.entries.joinToString(" ") + " " + Accent.entries.joinToString(" "))
    val reminders = matches("Reminders enable notifications") &&
        !LocalContext.current.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    val screenshots = matches("App settings block screenshots")
    val transfer = matches("Export and import settings backup restore json")
    val aboutLink = matches("About Luna Calendar app version release build number source github")
    val licenseLink = query.isNotBlank() && matches("About open source licenses licences third-party third party notices GPL copyright libraries legal dependencies")
    val system = state.displayCalendars.takeIf { state.calendarAccess }.orEmpty()
    val devices = (system + state.privateCalendars).filter { calendars || (accounts && it.isAccount) || matches(it.name) }
    val vaults = encrypted.filter { calendars || matches(it.name) }
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (searching) {
            val focus = remember { FocusRequester() }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(::closeSearch) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                OutlinedTextField(query, { query = it }, Modifier.weight(1f).focusRequester(focus), singleLine = true,
                    label = { Text("Search settings") }, trailingIcon = {
                        if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Outlined.Close, "Clear settings search") }
                    })
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        } else SettingsHeader("Settings", state.calendarBusy, { model.settings(false) }) {
            IconButton({ searching = true }) { Icon(Icons.Outlined.Search, "Search settings") }
        }
        val searchScroll = rememberScrollState()
        LaunchedEffect(query) { searchScroll.scrollTo(0) }
        SettingsSections(if (searching) searchScroll else scroll, spacing = 22.dp) {
            if (listOf(display, markers, calendars, accounts, holidays, storage, security, appearance, reminders, screenshots, transfer, aboutLink,
                    licenseLink, devices.isNotEmpty(), vaults.isNotEmpty()).none { it }) Text("No settings found")
            if (display || markers) Section("Display") {
                if (display) DisplaySettings(prefs, update)
                if (markers) MarkerSettingsLink(prefs.eventMarkers) { markersOpen = true }
            }
            if (calendars || accounts || holidays || storage || devices.isNotEmpty() || vaults.isNotEmpty()) Section("Calendars") {
                if ((calendars || accounts) && !state.calendarAccess) Action("Allow calendar access", requestAccess)
                else if (calendars && state.calendars.isEmpty() && !state.loading) Action("Retry", requestAccess)
                if (accounts) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp)
                        .toggleable(prefs.showAccountCalendars, enabled = !state.calendarBusy, role = Role.Switch) {
                            update(prefs.copy(showAccountCalendars = it))
                        }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("Show account calendars")
                            StorageNote("Read-only events available through Android.")
                        }
                        Switch(prefs.showAccountCalendars, onCheckedChange = null, enabled = !state.calendarBusy)
                    }
                    if (state.accountsUnavailable && prefs.showAccountCalendars && !state.loading)
                        Action("Retry account calendars", model::retryCalendars)
                }
                for (item in devices) {
                    CalendarRow(item.name, prefs.calendarRules[item.id]?.color ?: item.baseColor(),
                        visible = item.id !in prefs.hiddenCalendars, enabled = !state.calendarBusy,
                        writable = item.writable, account = item.isAccount, storage = if (item.isPrivate) EventStorage.PRIVATE else EventStorage.SYSTEM,
                        show = { show ->
                            val ids = if (show) prefs.hiddenCalendars - item.id else prefs.hiddenCalendars + item.id
                            update(prefs.copy(hiddenCalendars = ids))
                        }) { editing = CalendarSource(item.id, false) }
                }
                for (item in vaults) {
                    CalendarRow(item.name, item.color, visible = item.visible, enabled = !state.calendarBusy,
                        writable = true, storage = EventStorage.ENCRYPTED, show = { show ->
                            model.updateEncryptedCalendar(item.id, item.asRule(), show)
                        }) { editing = CalendarSource(item.id, true) }
                }
                if (holidays) SettingsLink("Holidays", Icons.Outlined.Celebration) { holidaysOpen = true }
                if (storage) SettingsLink("Event storage", Icons.Outlined.Info) { storageHelp = true }
                if (!calendars) return@Section
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                if (mergeChoices.any { it.hasSource } || state.vaultExists && !state.unlocked) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(!state.calendarBusy) { model.setMergeSelection(MergeSelection()) }
                        .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Outlined.Merge, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("Merge calendars", color = MaterialTheme.colorScheme.primary)
                    }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(!state.calendarBusy, onClick = pickFile)
                    .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.FileOpen, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("Import calendar", Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
                    Text(".ics · .lunacal", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(!state.calendarBusy && !state.loading) { model.transfers.exportMenu() }
                    .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.FileUpload, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("Export calendar", color = MaterialTheme.colorScheme.primary)
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(!state.calendarBusy) { model.schedules.open() }
                    .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.Schedule, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("Scheduled exports", color = MaterialTheme.colorScheme.primary)
                }
            }
            if (security) {
                Section("Encrypted events") {
                    if (state.unlocked) {
                        Action("Lock", model::lock)
                        if (0L in state.encryptedCategoryCounts) Action("Change Personal storage") {
                            model.moves.open(CalendarSource(0L, true))
                        }
                        if (0L in state.encryptedCategoryCounts) Action("Edit Personal categories") {
                            if (!state.calendarBusy) editing = CalendarSource(0L, true)
                        }
                        Action("Change password") { model.prompt(Prompt.CHANGE) }
                    } else Action("Unlock", model::unlock)
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .toggleable(state.passwordSaved, !state.working && !state.calendarBusy, Role.Switch,
                            onValueChange = model::useDeviceCredential).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Use device credential", Modifier.weight(1f))
                        Switch(state.passwordSaved, onCheckedChange = null)
                    }
                    TextButton({ deleteVault = true }, enabled = !state.working && !state.calendarBusy,
                        modifier = Modifier.padding(horizontal = 4.dp)) {
                        Text("Delete encrypted vault", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (appearance) Section("Appearance") {
                AppearanceOptions(prefs, update)
            }
            val context = LocalContext.current
            if (reminders) {
                Section("Reminders") {
                    Action("Enable notifications") {
                        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }
                }
            }
            if (screenshots || aboutLink || licenseLink) Section("App settings") {
                if (screenshots) Row(Modifier.fillMaxWidth().heightIn(min = 50.dp)
                    .toggleable(prefs.blockScreenshots, role = Role.Switch) { update(prefs.copy(blockScreenshots = it)) }
                    .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Block screenshots", Modifier.weight(1f))
                    Switch(prefs.blockScreenshots, onCheckedChange = null)
                }
                if (aboutLink) SettingsLink("About", Icons.Outlined.Info) { about = true }
                if (licenseLink) SettingsLink("Open source licenses", Icons.Outlined.Description) { licenses = true }
            }
            if (transfer) Section("Export and import") {
                Action("Export settings", model.transfers::exportSettings)
                Action("Import settings") { transferFile(TransferFile.READ_SETTINGS) }
                Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    StorageNote("Settings files include System and Private calendar names and rules in plain text. Events and vault data are excluded.")
                }
            }
        }
    }
    if (deleteVault && state.vaultExists) AlertDialog(
        onDismissRequest = { deleteVault = false },
        title = { Text("Delete encrypted vault?") },
        text = { Text("Permanently delete all encrypted calendars, events, attachments and the saved password? System and Private events stay unchanged.") },
        dismissButton = { TextButton({ deleteVault = false }) { Text("Cancel") } },
        confirmButton = {
            TextButton({ deleteVault = false; model.deleteVault() }) {
                Text("Delete vault", color = MaterialTheme.colorScheme.error)
            }
        })
}

internal val DEFAULT_CALENDAR_COLOR = 0xff3974c1.toInt()
internal fun DeviceCalendar.baseColor(): Int = if (color == 0) DEFAULT_CALENDAR_COLOR else color or 0xff000000.toInt()

@Composable
internal fun RowScope.CalendarIdentity(name: String, color: Int?, storage: EventStorage, hidden: Boolean = false, account: Boolean = false) {
    Swatch(color)
    Column(Modifier.weight(1f)) {
        Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(storage.icon, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            StorageNote((if (account) "Account" else storage.label) + if (hidden) " · Hidden" else "")
        }
    }
}

@Composable
private fun CalendarRow(name: String, color: Int, visible: Boolean, enabled: Boolean, writable: Boolean,
    storage: EventStorage, account: Boolean = false, show: (Boolean) -> Unit, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(visible, show, Modifier.semantics {
            contentDescription = when (storage) {
                EventStorage.SYSTEM -> if (account) "Show account calendar $name" else "Show $name"
                EventStorage.PRIVATE -> "Show private calendar $name"
                EventStorage.ENCRYPTED -> "Show encrypted calendar $name"
            }
        }, enabled = enabled)
        Row(Modifier.weight(1f).heightIn(min = 56.dp).clickable(enabled, onClick = open).padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CalendarIdentity(name, color, storage, account = account)
            if (!writable) Text("Read only", style = MaterialTheme.typography.bodySmall)
            Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun SettingsHeader(title: String, busy: Boolean, back: () -> Unit, encrypted: Boolean = false,
    action: @Composable () -> Unit = {}) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Row(Modifier.fillMaxWidth().heightIn(min = if (landscape) 48.dp else 56.dp).padding(start = 4.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back, enabled = !busy) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
        if (encrypted) Icon(Icons.Outlined.Lock, "Encrypted", Modifier.size(18.dp))
        Text(title, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        action()
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) else HorizontalDivider()
}

@Composable
private fun DisplaySettings(prefs: Preferences, update: (Preferences) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    Option("View", CalendarView.entries, prefs.view, CalendarView::label) { update(prefs.copy(view = it)) }
    Option("Month agenda", MonthAgenda.entries, prefs.monthAgenda, MonthAgenda::label) {
        update(prefs.copy(monthAgenda = it))
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp)
        .toggleable(prefs.wrapMonthTitles, role = Role.Switch) { update(prefs.copy(wrapMonthTitles = it)) }
        .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Wrap titles in Full month", Modifier.weight(1f))
        Switch(prefs.wrapMonthTitles, onCheckedChange = null)
    }
    Option("Week starts on", DayOfWeek.entries, prefs.firstDay,
        { it.getDisplayName(TextStyle.FULL, locale) }) { update(prefs.copy(firstDay = it)) }
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp)
        .toggleable(prefs.weekNumbers, role = Role.Switch) { update(prefs.copy(weekNumbers = it)) }.padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Week numbers", Modifier.weight(1f))
        Switch(prefs.weekNumbers, onCheckedChange = null)
    }
}

@Composable
internal fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.semantics { isTraversalGroup = true }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.padding(start = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary)
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), content = content)
        }
    }
}

@Composable
private fun Action(label: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.CenterStart) { Text(label) }
}

@Composable
internal fun <T> Option(label: String, options: List<T>, value: T, title: (T) -> String, select: (T) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable { menu = true }.padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title(value), color = MaterialTheme.colorScheme.primary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(20.dp))
            }
            ChoiceMenu(menu, onDismiss = { menu = false }) {
                options.forEach { option ->
                    ChoiceItem(title(option), option == value, icon = (option as? CalendarView)?.icon()) {
                        menu = false
                        select(option)
                    }
                }
            }
        }
    }
}
