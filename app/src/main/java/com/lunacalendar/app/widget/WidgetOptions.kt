package com.lunacalendar.app.widget

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.app.ui.InlineChoices
import com.lunacalendar.app.ui.MarkerControls
import com.lunacalendar.app.ui.MarkerPreview
import com.lunacalendar.app.ui.MarkerSettingsLink
import com.lunacalendar.app.ui.Section
import com.lunacalendar.app.ui.StorageNote
import com.lunacalendar.app.ui.SettingsHeader
import com.lunacalendar.app.ui.StorageIcon
import com.lunacalendar.app.ui.Swatch
import com.lunacalendar.app.ui.label
import com.lunacalendar.core.EventStorage
import kotlin.math.roundToInt

// Kept with the widget draft across rotation. Widget setup disables Android's
// saved state registry so calendar selections never enter the saved UI bundle.
internal class WidgetMarkerEditor {
    var open by mutableStateOf(false)
    var previous: EventMarkers? = null
}

@Composable
internal fun WidgetOptions(
    kind: WidgetKind, state: CalendarState, config: WidgetConfig, change: (WidgetConfig) -> Unit,
    unlock: () -> Unit, requestAccess: () -> Unit, cancel: () -> Unit, save: () -> Unit,
    markerEditor: WidgetMarkerEditor,
) {
    val enabled = !state.calendarBusy
    val scroll = rememberScrollState()
    if (markerEditor.open) {
        WidgetMarkerOptions(kind, state.preferences.eventMarkers, config.eventMarkers, markerEditor) {
            change(config.copy(eventMarkers = it))
        }
        return
    }
    val showAccounts = state.calendarAccess && state.preferences.showAccountCalendars && state.accountCalendars.isNotEmpty()
    val title = when (kind) {
        WidgetKind.MONTH -> "Month widget"
        WidgetKind.AGENDA -> "Agenda widget"
    }
    val showEncrypted = state.vaultExists && (config.privacy != WidgetPrivacy.HIDDEN || config.revealMinutes > 0)
    BackHandler { if (enabled) cancel() }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader(title, !enabled, cancel) {
            FilledTonalButton(save, enabled = enabled) { Text("Save") }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            val wide = state.vaultExists && maxWidth >= 720.dp
            val content = Modifier.widthIn(max = if (wide) 1040.dp else 560.dp).fillMaxWidth()
                .verticalScroll(scroll).padding(16.dp)
            val spacing = Arrangement.spacedBy(18.dp)
            val calendars: @Composable () -> Unit = {
                DisplayOptions(kind, config, enabled, change) { markerEditor.open = true }
                val sources = if (showAccounts) "System, account and Private" else "System and Private"
                Text("Selected $sources events show times, titles and locations even when the vault is locked. " +
                    "Your launcher may keep a copy.", Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Section("System calendars") {
                    if (!state.calendarAccess) {
                        TextButton(requestAccess, Modifier.padding(horizontal = 4.dp), enabled = enabled) {
                            Text("Allow calendar access")
                        }
                    } else {
                        CalendarChecks(state, state.calendars, config.system, EventStorage.SYSTEM) {
                            change(config.copy(system = it))
                        }
                    }
                }
                if (showAccounts) Section("Account calendars") {
                    CalendarChecks(state, state.accountCalendars, config.accountCalendars, EventStorage.SYSTEM,
                        accounts = true) { change(config.copy(accountCalendars = it.orEmpty())) }
                }
                val holidays = state.preferences.holidays.filter { it.visible }.map { WidgetSource(it.key, it.name, it.color) }
                if (holidays.isNotEmpty()) Section("Holidays") {
                    CalendarChecks(holidays, config.holidayCalendars, enabled, storage = null) {
                        change(config.copy(holidayCalendars = it))
                    }
                }
                Section("Private calendars") {
                    CalendarChecks(state, state.privateCalendars, config.privateCalendars, EventStorage.PRIVATE) {
                        change(config.copy(privateCalendars = it))
                    }
                }
            }
            val encryptedCalendars: @Composable () -> Unit = {
                if (showEncrypted) Section("Encrypted calendars") {
                    if (state.unlocked) {
                        val sources = buildList {
                            add(WidgetSource(0L, "Personal", null))
                            state.encryptedCalendars.filter { it.visible }.forEach {
                                add(WidgetSource(it.id, it.name, it.color))
                            }
                        }
                        CalendarChecks(sources, config.encryptedCalendars, enabled, EventStorage.ENCRYPTED) {
                            change(config.copy(encryptedCalendars = it))
                        }
                    } else {
                        TextButton(unlock, Modifier.padding(horizontal = 4.dp), enabled = enabled) {
                            Icon(Icons.Outlined.Lock, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Unlock to choose calendars")
                        }
                    }
                }
            }
            if (wide) {
                Row(content, horizontalArrangement = spacing) {
                    Column(Modifier.weight(1f), verticalArrangement = spacing) {
                        calendars()
                        encryptedCalendars()
                    }
                    Column(Modifier.weight(1f)) { PrivacyOptions(config, enabled, change) }
                }
            } else {
                Column(content, verticalArrangement = spacing) {
                    calendars()
                    if (state.vaultExists) PrivacyOptions(config, enabled, change)
                    encryptedCalendars()
                }
            }
        }
    }
}

@Composable
private fun DisplayOptions(kind: WidgetKind, config: WidgetConfig, enabled: Boolean, change: (WidgetConfig) -> Unit,
    openMarkers: () -> Unit) {
    Section("Display") {
        if (kind == WidgetKind.AGENDA) {
            val days = config.agendaDays
            val duration = when {
                days == 1 -> "1 day"
                days == AGENDA_MONTH -> "1 month"
                days % 7 == 0 -> if (days == 7) "1 week" else "${days / 7} weeks"
                else -> "$days days"
            }
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
                Row {
                    Text("Starting today", Modifier.weight(1f))
                    Text(duration, color = MaterialTheme.colorScheme.primary)
                }
                Slider(value = days.toFloat(), onValueChange = { change(config.copy(agendaDays = it.roundToInt())) },
                    valueRange = 1f..AGENDA_MONTH.toFloat(), steps = AGENDA_MONTH - 2, enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = "Agenda range" })
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .toggleable(config.wrapTitles, enabled, Role.Switch) { change(config.copy(wrapTitles = it)) }
            .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Wrap titles to two lines", Modifier.weight(1f))
            Switch(config.wrapTitles, null, enabled = enabled)
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        MarkerSettingsLink(config.eventMarkers, enabled, openMarkers)
    }
}

@Composable
private fun WidgetMarkerOptions(kind: WidgetKind, app: EventMarkers, custom: EventMarkers?, editor: WidgetMarkerEditor,
    change: (EventMarkers?) -> Unit) {
    val back = { editor.open = false }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Event markers", false, back)
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            InlineChoices(listOf(false, true), custom != null, { if (it) "This widget" else "Follow app" }) { own ->
                if (own && custom == null) change(editor.previous ?: app)
                if (!own && custom != null) {
                    editor.previous = custom
                    change(null)
                }
            }
            MarkerPreview(custom ?: app, fullMonth = false, month = kind == WidgetKind.MONTH)
            if (custom == null) {
                StorageNote("Uses the styles in Settings → Display → Event markers.")
            } else {
                MarkerControls(custom, change)
                StorageNote("Hiding a marker leaves the event visible.")
            }
        }
    }
}

@Composable
private fun PrivacyOptions(config: WidgetConfig, enabled: Boolean, change: (WidgetConfig) -> Unit) {
    Section("Encrypted events") {
        Column(Modifier.selectableGroup()) {
            WidgetPrivacy.entries.forEach { mode ->
                val selected = config.privacy == mode
                Row(Modifier.fillMaxWidth().heightIn(min = 50.dp)
                    .selectable(selected, enabled, Role.RadioButton) {
                        change(config.copy(privacy = mode,
                            revealMinutes = if (mode == WidgetPrivacy.FULL) 0 else config.revealMinutes))
                    }.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RadioButton(selected, null, enabled = enabled)
                    Column(Modifier.weight(1f)) {
                        Text(mode.label, style = MaterialTheme.typography.titleSmall)
                        val details = when (mode) {
                            WidgetPrivacy.HIDDEN -> "No dates or details"
                            WidgetPrivacy.INDICATORS -> "Days with events, without times or counts"
                            WidgetPrivacy.BUSY -> "Start and end times"
                            WidgetPrivacy.TITLES -> "Times and titles"
                            WidgetPrivacy.FULL -> "Times, titles, locations and colors"
                        }
                        Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (config.privacy != WidgetPrivacy.HIDDEN) {
            Text("These details stay visible when the vault locks.", Modifier.padding(
                start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (config.privacy != WidgetPrivacy.FULL) {
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Temporary reveal", style = MaterialTheme.typography.titleSmall)
                InlineChoices(listOf(0, 1, 5, 15), config.revealMinutes, { if (it == 0) "Off" else "$it min" }, enabled) {
                    change(config.copy(revealMinutes = it))
                }
                if (config.revealMinutes > 0) {
                    Text("Tap the widget lock and authenticate to reveal full details. Your launcher may keep a copy after the reveal ends.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private data class WidgetSource<T>(val id: T, val name: String, val color: Int?)

@Composable
private fun CalendarChecks(
    state: CalendarState, calendars: List<DeviceCalendar>, selection: Set<Long>?, storage: EventStorage,
    accounts: Boolean = false, change: (Set<Long>?) -> Unit,
) {
    val sources = calendars.filter { it.id !in state.preferences.hiddenCalendars }.map {
        WidgetSource(it.id, it.name, state.preferences.calendarRules[it.id]?.color ?: it.color)
    }
    if (sources.isEmpty()) {
        Text(if (state.loading) "Loading…" else "No visible calendars", Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else CalendarChecks(sources, selection, !state.calendarBusy, storage, accounts, change)
}

@Composable
private fun <T> CalendarChecks(
    sources: List<WidgetSource<T>>, selection: Set<T>?, enabled: Boolean, storage: EventStorage?,
    accounts: Boolean = false, change: (Set<T>?) -> Unit,
) {
    val all = sources.mapTo(linkedSetOf()) { it.id }
    val selected = selection ?: all
    if (sources.size > 1) {
        val state = when {
            selected.containsAll(all) -> ToggleableState.On
            selected.none { it in all } -> ToggleableState.Off
            else -> ToggleableState.Indeterminate
        }
        // Do not automatically publish future accounts when the user selects all current ones.
        val selectAll = if (accounts) all else null
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .triStateToggleable(state, enabled, Role.Checkbox) { change(if (state == ToggleableState.On) emptySet() else selectAll) }
            .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TriStateCheckbox(state, null, enabled = enabled)
            Text(when {
                storage == null -> "All holiday calendars"
                accounts -> "All account calendars"
                else -> "All ${storage.label.lowercase()} calendars"
            })
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
    }
    sources.forEach { source ->
        val checked = source.id in selected
        Row(Modifier.fillMaxWidth().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp).toggleable(checked, enabled, Role.Checkbox) {
                change(if (it) selected + source.id else selected - source.id)
            }.padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Checkbox(checked, null, enabled = enabled)
                if (storage != null) StorageIcon(storage)
                else Icon(Icons.Outlined.Celebration, "Holiday", Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                if (source.color != null) Swatch(source.color.takeUnless { it == 0 }?.let { it or 0xff000000.toInt() })
                Text(source.name, Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (sources.size > 1) TextButton({ change(setOf(source.id)) },
                Modifier.semantics { contentDescription = "Only ${source.name}" }, enabled = enabled) { Text("Only") }
        }
    }
}
