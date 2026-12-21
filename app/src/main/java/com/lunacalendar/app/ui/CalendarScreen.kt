package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.model.CalendarView
import com.lunacalendar.app.model.Prompt
import com.lunacalendar.core.Event
import com.lunacalendar.core.weekStart
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager

@Composable
internal fun Event.displayColor(): Color = color?.let { Color(it) } ?: MaterialTheme.colorScheme.primary

@Composable
internal fun CalendarScreen(state: CalendarState, model: CalendarViewModel) {
    var filtering by remember(state.unlocked, state.query != null) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    BackHandler(enabled = filtering) { filtering = false }
    val schedule = remember(state.schedule, state.filters) { state.filters.applyTo(state.schedule) }
    val visible = if (schedule === state.schedule) state else state.copy(schedule = schedule)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = maxWidth >= 840.dp || (maxWidth >= 620.dp && maxWidth > maxHeight * 1.2f)
        val panelHeight = (maxHeight * .39f).coerceIn(188.dp, 312.dp)
        val panelWidth = (maxWidth * .4f).coerceIn(288.dp, 360.dp)
        val width = maxWidth
        Column(Modifier.fillMaxSize()) {
            Header(state, model, width, filtering) {
                if (!filtering) focus.clearFocus()
                filtering = !filtering
            }
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                HorizontalDivider()
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxSize())
            }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    if (state.query != null) Agenda(visible, model)
                    else CalendarPager(visible, model::browse) { CalendarPage(it, model, filtering) }
                }
                if (filtering && side) {
                    VerticalDivider()
                    CalendarFilterPanel(state, Modifier.width(panelWidth).fillMaxHeight(), model::filter) { filtering = false }
                }
            }
            if (filtering && !side) {
                HorizontalDivider()
                CalendarFilterPanel(state, Modifier.fillMaxWidth().height(panelHeight), model::filter) { filtering = false }
            }
        }
    }
}

@Composable
private fun CalendarPage(state: CalendarState, model: CalendarViewModel, filtering: Boolean) {
    val view = state.preferences.view
    if (view == CalendarView.FULL_MONTH) {
        FullMonth(state, model)
        return
    }
    val month = view == CalendarView.MONTH
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (month && (maxWidth >= 720.dp || maxWidth > maxHeight * 1.2f && maxWidth >= 540.dp)) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Dates(state, model, (this@BoxWithConstraints.maxHeight / 7).coerceIn(46.dp, 76.dp))
                }
                VerticalDivider()
                Box(Modifier.weight(1f)) { Agenda(state, model) }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                if (month || view == CalendarView.WEEK) {
                    val rows = if (month) (state.window.until.toEpochDay() - state.window.from.toEpochDay()).toInt() / 7 else 1
                    val available = this@BoxWithConstraints.maxHeight
                    // Keep the last week and a live agenda in view when the panel shares a short screen.
                    val compact = filtering && month && available < 44.dp * rows + 156.dp
                    val cell = if (compact) ((available - 146.dp) / rows).coerceIn(36.dp, 44.dp)
                        else ((available - 178.dp) / rows).coerceIn(44.dp, 58.dp)
                    val dateHeight = if (compact) available - 56.dp else available - 115.dp
                    Column(Modifier.heightIn(max = dateHeight.coerceAtLeast(60.dp))
                        .verticalScroll(rememberScrollState())) { Dates(state, model, cell) }
                    HorizontalDivider()
                }
                Box(Modifier.weight(1f)) { Agenda(state, model) }
            }
        }
    }
}

@Composable
private fun Header(state: CalendarState, model: CalendarViewModel, width: Dp,
    filtering: Boolean, toggleFilters: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
        .heightIn(min = 54.dp).padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (state.query != null) {
            Tool(Icons.AutoMirrored.Outlined.ArrowBack, "Back") { model.search(null) }
            val focus = remember { FocusRequester() }
            TextField(state.query, { model.search(it) }, Modifier.weight(1f).focusRequester(focus),
                singleLine = true, placeholder = { Text("Search events") },
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent))
            LaunchedEffect(Unit) { focus.requestFocus() }
            FilterButton(filtering, state.filters.active, toggleFilters)
            Tool(Icons.Outlined.ChevronLeft, "Previous year") { model.step(-1) }
            Text(state.date.year.toString(), style = MaterialTheme.typography.titleMedium)
            Tool(Icons.Outlined.ChevronRight, "Next year") { model.step(1) }
            return@Row
        }

        val full = state.preferences.view == CalendarView.FULL_MONTH
        val controls = 4 + (if (state.vaultExists) 1 else 0) + (if (full) 1 else 0)
        val showToday = width >= 44.dp * controls + 100.dp
        BoxWithConstraints(Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClickLabel = "Go to date") {
            model.prompt(Prompt.DATE)
        }, contentAlignment = Alignment.CenterStart) {
            val compact = maxWidth < 192.dp
            val fullName = maxWidth >= 158.dp
            val pattern = if (fullName) "MMMM yyyy" else "MMM yyyy"
            Row(Modifier.padding(start = if (compact) 8.dp else 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(state.date.format(DateTimeFormatter.ofPattern(pattern)), Modifier.weight(1f, fill = false),
                    style = when {
                        !compact -> MaterialTheme.typography.titleLarge
                        fullName -> MaterialTheme.typography.titleLarge.copy(fontSize = 17.sp)
                        else -> MaterialTheme.typography.titleMedium
                    },
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(19.dp))
            }
        }
        if (showToday) Tool(Icons.Outlined.Today, "Today") { model.select(state.today) }
        FilterButton(filtering, state.filters.active, toggleFilters)
        ViewMenu(state, model)
        if (state.vaultExists) {
            if (state.unlocked) Tool(Icons.Outlined.LockOpen, "Lock encrypted events", model::lock)
            else Tool(Icons.Outlined.Lock, "Unlock encrypted events", model::unlock)
        }
        if (full) {
            FilledIconButton({ model.new() }, Modifier.size(44.dp).padding(3.dp)) {
                Icon(Icons.Outlined.Add, "New event")
            }
        }
        var more by remember { mutableStateOf(false) }
        Box {
            Tool(Icons.Outlined.MoreVert, "More") { more = true }
            ChoiceMenu(more, { more = false }) {
                if (!showToday) ChoiceItem("Today", icon = Icons.Outlined.Today) { more = false; model.select(state.today) }
                ChoiceItem("Search", icon = Icons.Outlined.Search) { more = false; model.search("") }
                ChoiceItem("Settings", icon = Icons.Outlined.Settings) { more = false; model.settings(true) }
            }
        }
    }
}

@Composable
private fun FilterButton(open: Boolean, active: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    IconButton(toggle, Modifier.size(44.dp, 48.dp).semantics {
        stateDescription = if (active) "Filters active" else "No filters"
        selected = open
    }) {
        Box(Modifier.size(36.dp).background(if (open || active) colors.primaryContainer else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center) {
            val tint = if (open || active) colors.onPrimaryContainer else colors.onSurface
            Icon(Icons.Outlined.FilterList, "Filter events", Modifier.size(22.dp), tint = tint)
            if (active) Box(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(6.dp).background(tint, CircleShape))
        }
    }
}

@Composable
private fun Tool(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(44.dp, 48.dp)) { Icon(icon, description, Modifier.size(22.dp)) }
}

@Composable
private fun ViewMenu(state: CalendarState, model: CalendarViewModel) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Tool(state.preferences.view.icon(), "Change view") { menu = true }
        ChoiceMenu(menu, { menu = false }) {
            CalendarView.entries.forEach { option ->
                ChoiceItem(option.label, option == state.preferences.view, icon = option.icon()) {
                    menu = false
                    model.setPreferences(state.preferences.copy(view = option))
                }
            }
        }
    }
}

internal fun CalendarView.icon() = when (this) {
    CalendarView.MONTH -> Icons.Outlined.CalendarMonth
    CalendarView.FULL_MONTH -> Icons.Outlined.CalendarViewMonth
    CalendarView.WEEK -> Icons.Outlined.ViewWeek
    CalendarView.DAY -> Icons.Outlined.ViewDay
    CalendarView.AGENDA -> Icons.Outlined.ViewAgenda
}

internal val WeekColumnWidth = 26.dp

@Composable
internal fun WeekNumber(start: LocalDate?, height: Dp, labelHeight: Dp = height) {
    val number = start?.let { it.get(WeekFields.of(it.dayOfWeek, 4).weekOfWeekBasedYear()) }
    val accent = MaterialTheme.colorScheme.primary
    Box(Modifier.width(WeekColumnWidth).height(height).background(accent.copy(alpha = .10f))
        .clearAndSetSemantics {
            contentDescription = if (number == null) "Week number" else "Week $number"
        }) {
        Box(Modifier.fillMaxWidth().height(labelHeight), contentAlignment = Alignment.Center) {
            Text(number?.toString() ?: "Wk", style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold, color = accent, maxLines = 1)
        }
        VerticalDivider(Modifier.align(Alignment.CenterEnd), color = accent.copy(alpha = .3f))
    }
}

@Composable
internal fun Weekdays(first: java.time.DayOfWeek, weekNumbers: Boolean) {
    val locale = LocalConfiguration.current.locales[0]
    Row(Modifier.heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
        if (weekNumbers) WeekNumber(null, 28.dp)
        for (i in 0..6) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(first.plus(i.toLong()).getDisplayName(TextStyle.SHORT, locale),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                    maxLines = 1)
            }
        }
    }
}

@Composable
private fun Dates(state: CalendarState, model: CalendarViewModel, cell: Dp) {
    val first = state.preferences.firstDay
    val selectedDay = state.selectedDay
    val today = state.visibleToday
    val showWeeks = state.preferences.weekNumbers
    val start = if (state.preferences.view == CalendarView.MONTH) state.window.from else state.date.weekStart(first)
    val padding = if (showWeeks) PaddingValues(end = 8.dp)
        else PaddingValues(horizontal = 8.dp, vertical = if (cell < 44.dp) 0.dp else 6.dp)
    Column(Modifier.fillMaxWidth().padding(padding)) {
        Weekdays(first, showWeeks)
        var day = start
        while (day < state.window.until) {
            Row(Modifier.fillMaxWidth()) {
                if (showWeeks) WeekNumber(day, cell, labelHeight = cell - 12.dp)
                repeat(7) {
                    val date = day
                    val selected = date == selectedDay
                    DayCell(Modifier.weight(1f).height(cell), (cell - 12.dp).coerceAtMost(32.dp), date, selected, date == today,
                        date.month == state.date.month || state.preferences.view != CalendarView.MONTH,
                        state.schedule[date].orEmpty(), state.preferences.eventMarkers, onClick = { model.select(date) },
                        onLongClick = { model.new(date) })
                    day = day.plusDays(1)
                }
            }
        }
    }
}

@Composable
private fun DayCell(modifier: Modifier, numberSize: Dp, date: LocalDate, chosen: Boolean, today: Boolean, inMonth: Boolean,
    events: List<Event>, markers: EventMarkers, onClick: () -> Unit, onLongClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val encrypted = events.any { it.encrypted }
    val local = events.any { it.isPrivate }
    val description = buildList {
        add(date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)))
        if (today) add("Today")
        if (encrypted) add("Encrypted")
        if (local) add("Private")
        if (events.any { it.holidayKey != null }) add("Holiday")
        if (events.isNotEmpty()) add("${events.size} events")
    }.joinToString(", ")
    Column(modifier.clip(RoundedCornerShape(8.dp))
        .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Add event")
        .semantics { selected = chosen; contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        val mark = when {
            chosen -> Modifier.background(colors.primary, CircleShape)
            today -> Modifier.border(1.dp, colors.primary, CircleShape)
            else -> Modifier
        }
        Box(Modifier.size(numberSize).then(mark), contentAlignment = Alignment.Center) {
            Text(date.dayOfMonth.toString(), style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (chosen || today) FontWeight.Bold else FontWeight.Normal,
                color = when {
                    chosen -> colors.onPrimary
                    today -> colors.primary
                    inMonth -> colors.onSurface
                    else -> colors.onSurfaceVariant.copy(alpha = .62f)
                })
        }
        DateMarkers(events, markers)
    }
}
