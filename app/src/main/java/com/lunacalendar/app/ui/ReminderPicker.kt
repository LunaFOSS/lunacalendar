package com.lunacalendar.app.ui

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lunacalendar.core.Event
import com.lunacalendar.core.MAX_REMINDERS
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private const val DAY = 1440
private const val MAX_LEAD = 365 * DAY
private val timedPresets = listOf(0, 5, 10, 15, 30, 60, 120, 180, 720, DAY, 2 * DAY, 7 * DAY)
private val allDayPresets = listOf(0, 1, 2, 3, 4, 5, 6, 7, 14, 21, 28, 30)

private enum class Lead(val label: String, val minutes: Int) {
    MINUTES("minutes", 1), HOURS("hours", 60), DAYS("days", DAY), WEEKS("weeks", 7 * DAY)
}

private fun leadUnit(minutes: Long) = Lead.entries.last { minutes % it.minutes == 0L }

private fun before(minutes: Long): String {
    val unit = leadUnit(minutes)
    val count = minutes / unit.minutes
    val label = if (count == 1L) unit.label.dropLast(1) else unit.label
    return "$count $label before"
}

// A reminder at 09:00 on the event day is -540 minutes from midnight. The previous day is +900.
private fun daysBefore(offset: Int) = -Math.floorDiv(-offset, DAY)
private fun timeOfDay(offset: Int) = LocalTime.ofSecondOfDay(Math.floorMod(-offset, DAY) * 60L)

@Composable
internal fun reminderLabel(offset: Int, allDay: Boolean): String {
    if (!allDay) return if (offset == 0) "At start" else before(offset.toLong())
    val days = daysBefore(offset)
    val day = if (days == 0) "On the day" else before(days.toLong() * DAY)
    val clock24 = DateFormat.is24HourFormat(LocalContext.current)
    val format = remember(clock24) { DateTimeFormatter.ofPattern(if (clock24) "HH:mm" else "h:mm a") }
    return "$day at ${timeOfDay(offset).format(format)}"
}

@Composable
internal fun ReminderRows(
    times: List<Int>, allDay: Boolean, enabled: Boolean, onSelect: (Int?) -> Unit, onRemove: (Int) -> Unit,
    showAdd: Boolean = true,
) {
    if (!enabled && times.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        for (offset in times) {
            val label = reminderLabel(offset, allDay)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val edit = if (enabled) Modifier.clickable { onSelect(offset) } else Modifier
                Row(Modifier.weight(1f).heightIn(min = 48.dp).then(edit),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.NotificationsNone, null, Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(label, Modifier.padding(vertical = 4.dp))
                }
                if (enabled) IconButton({ onRemove(offset) }) {
                    Icon(Icons.Outlined.Close, "Remove $label", Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (enabled && showAdd && times.size < MAX_REMINDERS) {
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onSelect(null) }.padding(start = 28.dp),
                contentAlignment = Alignment.CenterStart) {
                Text("Add notification", color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

// Android stores a relative offset. Account for clock changes between the chosen time and DTSTART.
internal fun Event.minutesFrom(time: LocalDateTime): Int? {
    val zone = ZoneId.of(zoneId)
    if (zone.rules.getValidOffsets(time).isEmpty()) return null
    val selected = time.truncatedTo(ChronoUnit.MINUTES).atZone(zone)
    val lead = Duration.between(selected, start.truncatedTo(ChronoUnit.MINUTES).atZone(zone)).toMinutes()
    return lead.takeIf { it in 0..MAX_LEAD.toLong() }?.toInt()
}

private fun presetLabel(minutes: Int): String = when {
    minutes == 0 -> "At start"
    minutes < 60 -> "$minutes min"
    else -> before(minutes.toLong()).removeSuffix(" before")
}

private fun dayLabel(days: Int) = when (days) {
    0 -> "On the day"
    1 -> "1 day"
    else -> "$days days"
}

// All shortcuts keep the same hit area as they are selected. A fixed number of
// equal columns also makes it possible to scan the presets on a small screen.
@Composable
private fun ShortcutGrid(
    allDay: Boolean, clockMinutes: Int, selected: List<Int>, allowed: (Int) -> Boolean, toggle: (Int) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxWidth / LocalDensity.current.fontScale
        val columns = when {
            width >= 546.dp -> 6
            width >= 364.dp -> 4
            width >= 260.dp -> 3
            else -> 2
        }
        val colors = MaterialTheme.colorScheme
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            maxItemsInEachRow = columns) {
            for (value in if (allDay) allDayPresets else timedPresets) {
                val offset = if (allDay) value * DAY - clockMinutes else value
                val checked = offset in selected
                val enabled = checked || allowed(offset)
                val label = if (allDay) dayLabel(value) else presetLabel(value)
                Box(Modifier.weight(1f).heightIn(min = 48.dp)
                    .toggleable(checked, enabled, Role.Checkbox) { toggle(offset) },
                    contentAlignment = Alignment.Center) {
                    Surface(shape = MaterialTheme.shapes.small,
                        color = if (checked) colors.secondary else Color.Transparent,
                        contentColor = when {
                            checked -> colors.onSecondary
                            enabled -> colors.onSurface
                            else -> colors.onSurface.copy(alpha = .38f)
                        },
                        border = if (checked) null else BorderStroke(1.dp, colors.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(horizontal = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (checked) Icon(Icons.Outlined.Check, null, Modifier.size(14.dp))
                            Text(label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}

private fun Event.atLead(minutes: Int) =
    start.atZone(ZoneId.of(zoneId)).minusMinutes(minutes.toLong()).toLocalDateTime().truncatedTo(ChronoUnit.MINUTES)

// Keep all changes local until Done. Editing replaces just one offset on the first addition,
// then the same page accepts as many further presets or custom offsets as the user wants.
@Composable
internal fun ReminderPicker(
    times: List<Int>, allDay: Boolean, editing: Int?, onClose: () -> Unit,
    event: Event? = null, shared: Boolean = false, storage: com.lunacalendar.core.EventStorage? = event?.storage,
    validate: (List<Int>) -> String? = { null },
    onConfirm: (List<Int>) -> Unit,
) {
    var selected by remember { mutableStateOf(times.sorted()) }
    var replacing by remember { mutableStateOf(editing) }
    val units = if (allDay) listOf(Lead.DAYS, Lead.WEEKS) else Lead.entries
    val initial = replacing?.let { if (allDay) daysBefore(it).toLong() * DAY else it.toLong() }
    val initialUnit = if (initial == null || initial == 0L) units.first() else leadUnit(initial)
    var unit by remember(replacing) { mutableStateOf(initialUnit) }
    var amount by remember(replacing) { mutableStateOf(initial?.div(initialUnit.minutes)?.toString().orEmpty()) }
    var clock by remember {
        mutableStateOf((editing ?: times.firstOrNull())?.let(::timeOfDay) ?: LocalTime.of(9, 0))
    }
    var exact by remember(replacing) {
        mutableStateOf(if (allDay) null else event?.atLead(replacing ?: 60))
    }
    var exactPending by remember(replacing) { mutableStateOf(false) }
    val exactOffset = exact?.let { event?.minutesFrom(it) }
    fun changeExact(value: LocalDateTime) {
        exact = value
        exactPending = true
        amount = ""
    }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    fun others() = replacing?.let { selected - it } ?: selected
    val minutes = if (allDay) clock.toSecondOfDay() / 60 else 0
    val maximum = MAX_LEAD / unit.minutes
    val custom = amount.toIntOrNull()?.takeIf { it in 0..maximum }?.let { it * unit.minutes - minutes }
    fun issue(offset: Int): String? {
        val previous = others()
        return when {
            offset in previous -> "Already selected"
            previous.size >= MAX_REMINDERS -> "Notification limit reached"
            else -> validate(previous + offset)
        }
    }
    fun allowed(offset: Int) = issue(offset) == null
    fun add(offset: Int) {
        if (!allowed(offset)) return
        selected = (others() + offset).sorted()
        replacing = null
        exactPending = false
        amount = ""
    }
    fun remove(offset: Int) {
        selected = selected - offset
        if (offset == replacing) replacing = null
    }
    val customIssue = when {
        amount.isBlank() -> null
        custom == null -> "Use 0–$maximum"
        else -> issue(custom)
    }
    val exactIssue = when {
        !exactPending -> null
        exactOffset == null -> "Choose a valid time up to a year before the event"
        else -> issue(exactOffset)
    }
    val pending = if (exactPending) exactOffset else custom
    val canFinish = (customIssue == null && exactIssue == null) || (pending in others() && replacing == null)
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Notifications", false, onClose) {
            FilledTonalButton({
                // Done also commits a pending custom lead or date, so a final tap on + is optional.
                val result = if (pending != null && allowed(pending)) (others() + pending).sorted() else selected
                if (result == times.sorted()) onClose() else onConfirm(result)
            }, enabled = canFinish) { Text("Done") }
        }
        Column(Modifier.widthIn(max = 620.dp).fillMaxWidth().verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (storage != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StorageIcon(storage)
                    StorageNote(storage.notificationNote)
                }
            }
            Section(if (allDay) "Days before" else "Before start") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    if (allDay) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                            Text("Time", Modifier.weight(1f))
                            ScheduleTime("Time", clock, true) { clock = it }
                        }
                    }
                    if (shared) Text("Applies to both types. All-day events start at midnight.", Modifier.padding(start = 4.dp, top = 6.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ShortcutGrid(allDay, minutes, selected, ::allowed) { offset ->
                        if (offset in selected) remove(offset) else add(offset)
                    }
                }
            }
            Section("Custom") {
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(amount, { value ->
                            if (value.length <= 6 && value.all { it in '0'..'9' }) {
                                amount = value
                                exactPending = false
                            }
                        }, Modifier.weight(1f), singleLine = true, label = { Text("Before") },
                            isError = amount.isNotBlank() && custom == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { custom?.let(::add) }))
                        Options(unit, units, { it.label }, Modifier.weight(1f)) { unit = it }
                        FilledTonalIconButton({ custom?.let(::add) }, enabled = custom != null && customIssue == null) {
                            Icon(Icons.Outlined.Add, "Add custom notification")
                        }
                    }
                    if (customIssue != null) {
                        Text(customIssue, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error)
                    } else if (custom != null && custom != replacing) {
                        Text(reminderLabel(custom, allDay), Modifier.padding(top = 6.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            val dateTime = exact
            if (event != null && dateTime != null) Section("Date & time") {
                Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            ScheduleDate("Date", dateTime.toLocalDate(), true, onDate = {
                                changeExact(it.atTime(dateTime.toLocalTime()))
                            }) {
                                ScheduleTime("Time", dateTime.toLocalTime(), true) {
                                    changeExact(dateTime.toLocalDate().atTime(it))
                                }
                            }
                        }
                        FilledTonalIconButton({ exactOffset?.let(::add) }, enabled = exactOffset != null && allowed(exactOffset)) {
                            Icon(Icons.Outlined.Add, "Add exact notification")
                        }
                    }
                    Text(event.zoneId, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (exactIssue != null) Text(exactIssue, color = MaterialTheme.colorScheme.error)
                    else if (exactPending && exactOffset != null) Text(reminderLabel(exactOffset, false),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val count = if (event == null) "${selected.size}" else "${selected.size} / $MAX_REMINDERS"
            if (selected.isNotEmpty()) Section("Selected · $count") {
                Box(Modifier.padding(start = 16.dp, end = 4.dp)) {
                    ReminderRows(selected, allDay, true, onSelect = {
                        replacing = it
                        if (allDay && it != null) clock = timeOfDay(it)
                        scope.launch { scroll.animateScrollTo(0) }
                    }, onRemove = ::remove, showAdd = false)
                }
            }
        }
    }
}
