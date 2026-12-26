package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.*
import com.lunacalendar.core.MAX_REMINDERS
import java.text.Normalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val accents = Regex("\\p{M}+")
private val separators = Regex("[^\\p{L}\\p{N}]+")
internal fun String.holidaySearchText() = Normalizer.normalize(lowercase(), Normalizer.Form.NFD)
    .replace(accents, "").replace(separators, " ").trim()

private data class HolidayChoice(
    val options: List<HolidayRegion>,
    val initial: HolidayRegion?,
    val saved: HolidayCalendar? = null,
)

@Composable
internal fun HolidaysScreen(
    calendars: List<HolidayCalendar>, load: suspend () -> List<HolidayRegion>, onBack: () -> Unit,
    loadHolidays: suspend (String, Set<String>) -> List<HolidayChoiceDates> = { _, _ -> emptyList() },
    requestNotifications: () -> Unit = {},
    onChange: (List<HolidayCalendar>) -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    var regions by remember(attempt) { mutableStateOf<List<HolidayRegion>?>(null) }
    LaunchedEffect(attempt) {
        regions = try {
            load()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) { emptyList() }
    }
    var query by remember { mutableStateOf("") }
    val list = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<HolidayChoice?>(null) }
    val edit = editing
    if (edit != null) {
        HolidayOptions(edit, loadHolidays, { editing = null }) { updated ->
            if (updated != null && updated.visible && updated.hasReminders) requestNotifications()
            val previous = edit.saved
            val next = when {
                updated == null -> calendars - checkNotNull(previous)
                previous == null -> calendars + updated
                else -> calendars.map { if (it.key == previous.key) updated else it }
            }
            onChange(next)
            editing = null
            query = ""
            scope.launch { list.scrollToItem(0) }
        }
        return
    }
    val device = LocalConfiguration.current.locales[0].country
    val all = remember(regions, device) {
        regions.orEmpty().sortedWith(compareBy({ it.countryCode != device }, { it.countryName }, { it.subdivisionName }))
    }
    val byKey = remember(all) { all.associateBy { it.key } }
    val terms = remember(all) { all.associate { it.key to "${it.key} ${it.name}".holidaySearchText() } }
    val available = remember(all, calendars) {
        val used = calendars.mapTo(hashSetOf()) { it.key }
        all.filterNot { it.key in used }.groupBy { it.countryCode }
    }
    val term = query.holidaySearchText()
    val words = term.split(' ')
    fun matches(key: String) = words.all { it in terms[key].orEmpty() }
    val selected = calendars.filter { matches(it.key) }
    var unavailable by remember { mutableStateOf<HolidayCalendar?>(null) }
    unavailable?.let { calendar ->
        ConfirmHolidayRemoval(calendar, { unavailable = null }) {
            onChange(calendars - calendar)
            unavailable = null
        }
    }
    // Browsing shows countries. Search can jump straight to a state or province.
    val rows = remember(available, term) {
        if (term.isEmpty()) available.values.map { it.first() }
        else available.values.flatten().filter { matches(it.key) }
            .sortedBy { !it.countryCode.equals(term, ignoreCase = true) }
    }
    fun search(value: String) {
        query = value
        scope.launch { list.scrollToItem(0) }
    }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        HolidayRegionsHeader(query, all.isNotEmpty(), ::search, onBack)
        if (regions == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        if (all.isEmpty()) {
            Text("Could not load holidays", Modifier.padding(16.dp))
            TextButton({ attempt++ }) { Text("Retry") }
            return@Column
        }
        SettingsGrid(Modifier.fillMaxSize(), state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            if (selected.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { HolidayHeading("Calendars") }
            items(selected, key = { it.key }) { calendar ->
                val region = byKey[calendar.key]
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(calendar.visible, { visible ->
                        val updated = calendar.copy(visible = visible)
                        if (updated.visible && updated.hasReminders) requestNotifications()
                        onChange(calendars.map { if (it == calendar) updated else it })
                    }, Modifier.semantics { contentDescription = "Show ${calendar.name}" })
                    Row(Modifier.weight(1f).heightIn(min = 56.dp).clickable {
                        if (region == null) unavailable = calendar else {
                            val options = (available[region.countryCode].orEmpty() + region).sortedBy { it.subdivisionName }
                            editing = HolidayChoice(options, region, calendar)
                        }
                    }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Swatch(calendar.color)
                        Column(Modifier.weight(1f)) {
                            Text(calendar.name)
                            val summary = if (region == null) "Unavailable" else
                                calendar.categories.joinToString(" · ", transform = ::holidayCategoryLabel)
                            Text(summary,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (calendars.size >= MAX_HOLIDAY_CALENDARS) item(span = { GridItemSpan(maxLineSpan) }) {
                Text("Limit of $MAX_HOLIDAY_CALENDARS holiday calendars", Modifier.padding(12.dp))
            } else if (rows.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { HolidayHeading("Add calendar") }
                items(rows, key = { it.key }) { region ->
                    val options = available.getValue(region.countryCode)
                    val pickRegion = term.isEmpty() && region.subdivisionName != null && options.size > 1
                    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable {
                        editing = HolidayChoice(options, region.takeUnless { pickRegion })
                    }.padding(start = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(if (pickRegion) region.countryName else region.name, Modifier.weight(1f))
                        StorageNote(if (pickRegion) "Regions" else region.countryCode)
                        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else if (selected.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Text("No matches", Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
private fun HolidayRegionsHeader(query: String, loaded: Boolean, search: (String) -> Unit, back: () -> Unit) {
    val field: @Composable (Modifier) -> Unit = { modifier ->
        OutlinedTextField(query, search, modifier, singleLine = true, label = { Text("Country or region") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton({ search("") }) { Icon(Icons.Outlined.Close, "Clear search") }
            })
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = useSettingsColumns()
        val searchWidth = minOf(maxWidth / 2, 460.dp)
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            SettingsHeader("Holidays", false, back) {
                if (loaded && wide) field(Modifier.width(searchWidth).padding(end = 16.dp, bottom = 6.dp))
                StorageNote("$HOLIDAY_FIRST_YEAR–$HOLIDAY_LAST_YEAR")
            }
            if (loaded && !wide) field(Modifier.widthIn(max = 620.dp).fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp))
        }
    }
}

@Composable
private fun HolidayHeading(text: String) {
    Text(text, Modifier.padding(start = 4.dp, top = 12.dp, bottom = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

private data class HolidayReminderEdit(val category: String?, val minutes: Int?)

@Composable
private fun HolidayOptions(
    choice: HolidayChoice, loadHolidays: suspend (String, Set<String>) -> List<HolidayChoiceDates>,
    back: () -> Unit, save: (HolidayCalendar?) -> Unit,
) {
    val options = choice.options
    val initial = choice.initial
    val saved = choice.saved
    var region by remember { mutableStateOf(initial) }
    val selected = region
    fun defaults(item: HolidayRegion) =
        setOf(if ("public" in item.categories) "public" else item.categories.first())
    var categories by remember {
        mutableStateOf(initial?.let { saved?.categories?.intersect(it.categories) ?: defaults(it) }.orEmpty())
    }
    var color by remember { mutableIntStateOf(saved?.color ?: DEFAULT_HOLIDAY_COLOR) }
    var visibility by remember(selected?.key) {
        mutableStateOf(if (saved != null && saved.key == selected?.key)
            HolidayVisibility(saved.hiddenTitles, saved.hiddenDates) else HolidayVisibility())
    }
    var choosingHolidays by remember { mutableStateOf(false) }
    var reminders by remember { mutableStateOf(saved?.reminders.orEmpty()) }
    var byCategory by remember { mutableStateOf(saved?.categoryReminders.orEmpty()) }
    var editReminder by remember { mutableStateOf<HolidayReminderEdit?>(null) }
    var pickingColor by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    if (choosingHolidays && selected != null) {
        HolidayChecklist(visibility, { loadHolidays(selected.key, categories) }, { choosingHolidays = false }) {
            visibility = it
            choosingHolidays = false
        }
        return
    }
    fun withTimes(type: String, times: List<Int>) =
        if (times.isEmpty()) byCategory - type else byCategory + (type to times)
    fun changeTimes(type: String?, times: List<Int>) {
        if (type == null) reminders = times else byCategory = withTimes(type, times)
    }
    editReminder?.let { edit ->
        val type = edit.category
        val times = if (type == null) reminders else byCategory[type].orEmpty()
        ReminderPicker(times, true, edit.minutes, { editReminder = null }, validate = { updated ->
            if (type == null) holidayReminderIssue(updated, byCategory, categories)
            else holidayReminderIssue(reminders, withTimes(type, updated), categories)
        }) {
            changeTimes(type, it)
            editReminder = null
        }
        return
    }
    if (pickingColor) {
        EventColorPicker(color, { color = it ?: DEFAULT_HOLIDAY_COLOR; pickingColor = false },
            { pickingColor = false }, title = "Calendar color")
        return
    }
    val issue = holidayReminderIssue(reminders, byCategory, categories)
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Holidays", false, back) {
            FilledTonalButton({
                if (selected != null) save(HolidayCalendar(selected.key, selected.name, categories, color, saved?.visible ?: true,
                    hiddenTitles = visibility.titles, hiddenDates = visibility.dates, reminders = reminders,
                    categoryReminders = byCategory.filterKeys { it in selected.categories }))
            }, enabled = selected != null && categories.isNotEmpty() && issue == null) {
                Text(if (saved == null) "Add" else "Save")
            }
        }
        SettingsForm(scroll, primary = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Outlined.Celebration, null, tint = MaterialTheme.colorScheme.primary)
                Text(options.first().countryName, style = MaterialTheme.typography.titleLarge)
            }
            if (options.size > 1 || selected?.subdivisionName != null) {
                var menu by remember { mutableStateOf(false) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(options.size > 1) { menu = true }
                            .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Region")
                            Box(Modifier.weight(1f).wrapContentWidth(Alignment.End)) {
                                Text(if (selected == null) "Select region" else selected.subdivisionName ?: "Nationwide",
                                    color = MaterialTheme.colorScheme.primary)
                                ChoiceMenu(menu, { menu = false }) {
                                    for (item in options) ChoiceItem(item.subdivisionName ?: "Nationwide", selected == item) {
                                        menu = false
                                        region = item
                                        categories = categories.intersect(item.categories).ifEmpty { defaults(item) }
                                    }
                                }
                            }
                            if (options.size > 1) Icon(Icons.Outlined.ExpandMore, null, Modifier.size(20.dp))
                        }
                    }
                    StorageNote("Regional calendars include national holidays.")
                }
            }
            if (selected != null) Section("Categories") {
                for (category in selected.categories.sortedWith(compareBy({ it != "public" }, { it }))) {
                    val checked = category in categories
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox) {
                        categories = if (it) categories + category else categories - category
                    }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Checkbox(checked, onCheckedChange = null)
                        Text(holidayCategoryLabel(category), Modifier.weight(1f))
                        val years = selected.coverage[category]
                        if (years != null && years != HOLIDAY_FIRST_YEAR..HOLIDAY_LAST_YEAR) {
                            StorageNote(if (years.first == years.last) years.first.toString() else "${years.first}–${years.last}")
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(enabled = categories.isNotEmpty()) {
                    choosingHolidays = true
                }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Choose holidays", Modifier.weight(1f), color = if (categories.isEmpty())
                        MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                    if (visibility.titles.isNotEmpty() || visibility.dates.isNotEmpty()) StorageNote("Custom")
                    Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }, secondary = {
            Section("Appearance") {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { pickingColor = true }
                    .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Color", Modifier.weight(1f))
                    Swatch(color)
                }
            }
            if (selected != null && categories.isNotEmpty()) {
                Section("Notifications") {
                    HolidayReminderGroup("All holidays", reminders, { editReminder = HolidayReminderEdit(null, it) }) {
                        reminders = reminders - it
                    }
                    for (type in categories.sortedWith(compareBy({ it != "public" }, { it }))) {
                        val times = byCategory[type].orEmpty()
                        val label = if (type == "workday") "Workdays" else "${holidayCategoryLabel(type)} holidays"
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        HolidayReminderGroup(label, times, { editReminder = HolidayReminderEdit(type, it) }) {
                            changeTimes(type, times - it)
                        }
                    }
                }
                if (issue != null) Text(issue, color = MaterialTheme.colorScheme.error)
                StorageNote("Category reminders add to All holidays. Tap a holiday to change one date.")
            }
            StorageNote("Alerts and widgets show the holiday name.")
            if (saved != null) TextButton({ removing = true }) {
                Text("Remove calendar", color = MaterialTheme.colorScheme.error)
            }
        })
    }
    if (removing && saved != null) ConfirmHolidayRemoval(saved, { removing = false }) { save(null) }
}

@Composable
private fun HolidayReminderGroup(label: String, times: List<Int>, edit: (Int?) -> Unit, remove: (Int) -> Unit) {
    val canAdd = times.size < MAX_REMINDERS
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(canAdd) { edit(null) }
        .padding(start = 16.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Icon(Icons.Outlined.Add, "Add notification · $label", Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.primary.copy(alpha = if (canAdd) 1f else .38f))
    }
    if (times.isNotEmpty()) Box(Modifier.padding(start = 16.dp, end = 4.dp)) {
        ReminderRows(times, true, true, edit, remove, showAdd = false)
    }
}

@Composable
private fun ConfirmHolidayRemoval(calendar: HolidayCalendar, dismiss: () -> Unit, remove: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("Remove calendar?") }, text = {
            Text("${calendar.name}\n\nPersonal details stay on this device and reappear if you show the holiday again.")
        },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } },
        confirmButton = { TextButton(remove) { Text("Remove", color = MaterialTheme.colorScheme.error) } })
}
