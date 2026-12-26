package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.HolidayChoiceDates
import com.lunacalendar.app.model.holidayDateKey
import com.lunacalendar.app.model.holidayCategoryLabel
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException

// Each category has its own choice, even when the holiday name and dates match.
// An excluded title stays excluded when a future release adds more years.
// Date exclusions apply only to the specific occurrences the user unchecked.
internal data class HolidayVisibility(val titles: Set<String> = emptySet(), val dates: Set<String> = emptySet()) {
    fun visible(key: String, day: LocalDate) = key !in titles && holidayDateKey(day, key) !in dates

    fun set(rows: List<HolidayChoiceDates>, shown: Boolean): HolidayVisibility {
        val hidden = titles.toMutableSet()
        val exceptions = dates.toMutableSet()
        for (row in rows) {
            if (shown) hidden.remove(row.key) else hidden.add(row.key)
            row.dates.forEach { exceptions.remove(holidayDateKey(it, row.key)) }
        }
        return HolidayVisibility(hidden, exceptions)
    }

    fun setDate(row: HolidayChoiceDates, day: LocalDate, shown: Boolean): HolidayVisibility {
        val exceptions = dates.toMutableSet()
        if (row.key in titles) row.dates.forEach { exceptions.add(holidayDateKey(it, row.key)) }
        val key = holidayDateKey(day, row.key)
        if (shown) exceptions.remove(key) else exceptions.add(key)
        return HolidayVisibility(titles - row.key, exceptions)
    }
}

@Composable
internal fun HolidayChecklist(
    initial: HolidayVisibility, load: suspend () -> List<HolidayChoiceDates>,
    back: () -> Unit, apply: (HolidayVisibility) -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    var choices by remember(attempt) { mutableStateOf<List<HolidayChoiceDates>?>(null) }
    var failed by remember(attempt) { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        try {
            choices = load()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        }
    }
    var selection by remember { mutableStateOf(initial) }
    var query by remember { mutableStateOf("") }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Choose holidays", false, back) {
            FilledTonalButton({ apply(selection) }, enabled = choices != null) { Text("Done") }
        }
        val loaded = choices
        when {
            failed -> {
                Text("Could not load holidays", Modifier.padding(16.dp))
                TextButton({ attempt++ }) { Text("Retry") }
            }
            loaded == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            loaded.isEmpty() -> Text("No holidays in these categories", Modifier.padding(16.dp))
            else -> {
                val words = query.holidaySearchText().split(' ')
                val categories = remember(loaded) {
                    loaded.mapNotNull { it.category }.distinct().sortedWith(compareBy({ it != "public" }, { it }))
                }
                var category by remember(loaded) { mutableStateOf<String?>(null) }
                val names = remember(loaded) { loaded.associate { it.key to it.title.holidaySearchText() } }
                val rows = remember(loaded, words, category) {
                    loaded.filter { row ->
                        (category == null || row.category == category) && words.all { it in names.getValue(row.key) }
                    }
                }
                val counts = remember(rows, selection) {
                    rows.associate { row -> row.key to row.dates.count { selection.visible(row.key, it) } }
                }
                val shown = counts.values.sum()
                val total = rows.sumOf { it.dates.size }
                val scroll = rememberLazyGridState()
                LaunchedEffect(query, category) { scroll.scrollToItem(0) }
                var expanded by remember(query, category) { mutableStateOf<String?>(null) }
                val format = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
                SelectionToolbar(search = {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text("Search holidays") },
                        leadingIcon = { Icon(Icons.Outlined.Search, null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Outlined.Close, "Clear search") }
                        })
                }) {
                    if (categories.size > 1) {
                        Options(category, listOf<String?>(null) + categories,
                            { it?.let(::holidayCategoryLabel) ?: "All categories" }, Modifier.weight(1f)) {
                            category = it
                        }
                    } else Box(Modifier.weight(1f)) { StorageNote("$shown of $total dates") }
                    TextButton({ selection = selection.set(rows, true) }, enabled = shown < total,
                        contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Select all") }
                    TextButton({ selection = selection.set(rows, false) }, enabled = shown > 0,
                        contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Deselect all") }
                }
                SettingsGrid(Modifier.fillMaxSize(), state = scroll,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    if (rows.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("No matches", Modifier.padding(16.dp))
                    }
                    for (row in rows) {
                        val open = row.key == expanded
                        item(key = "title:${row.key}", span = { GridItemSpan(if (open) maxLineSpan else 1) }) {
                            HolidayCheckRow(row, counts.getValue(row.key), open, format,
                                showCategory = category == null && categories.size > 1,
                                expand = { expanded = if (open) null else row.key },
                                toggle = { selection = selection.set(listOf(row), it) })
                        }
                        if (open) itemsIndexed(row.dates, key = { _, date -> holidayDateKey(date, row.key) },
                            span = { index, _ ->
                                // Keep the next holiday on its own line after an odd number of dates.
                                GridItemSpan(if (index == row.dates.lastIndex && index % 2 == 0) maxLineSpan else 1)
                            }) { _, date ->
                            val checked = selection.visible(row.key, date)
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(checked, role = Role.Checkbox) {
                                    selection = selection.setDate(row, date, it)
                                }.padding(start = 40.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Checkbox(checked, null)
                                Text(date.format(format))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HolidayCheckRow(
    row: HolidayChoiceDates, shown: Int, open: Boolean, format: DateTimeFormatter,
    showCategory: Boolean, expand: () -> Unit, toggle: (Boolean) -> Unit,
) {
    val type = if (showCategory) row.category?.let(::holidayCategoryLabel) else null
    val state = when (shown) {
        0 -> ToggleableState.Off
        row.dates.size -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 56.dp)
            .triStateToggleable(state, role = Role.Checkbox) { toggle(state != ToggleableState.On) }
            .padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TriStateCheckbox(state, null)
            Column(Modifier.weight(1f)) {
                Text(row.title)
                val dates = if (row.dates.size == 1) row.dates.single().format(format)
                    else "$shown of ${row.dates.size} dates"
                StorageNote(if (type == null) dates else "$type · $dates")
            }
        }
        if (row.dates.size > 1) IconButton(expand) {
            val name = if (type == null) row.title else "${row.title} · $type"
            if (open) Icon(Icons.Outlined.ExpandLess, "Collapse dates for $name")
            else Icon(Icons.Outlined.ExpandMore, "Show dates for $name")
        }
    }
}
