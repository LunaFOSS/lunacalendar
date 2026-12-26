package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.CategoryCalendar
import com.lunacalendar.core.CategoryAction
import com.lunacalendar.core.CategoryEdit
import com.lunacalendar.core.CategoryPlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class CategoryRows(val events: Map<Long, List<String>>) {
    val counts = events.values.asSequence().flatMap { it.ifEmpty { listOf("") } }.groupingBy { it }.eachCount()
    val names = counts.keys.filter { it.isNotEmpty() }.sortedWith(String.CASE_INSENSITIVE_ORDER)
}

private fun Int.eventCount() = if (this == 1) "1 event" else "$this events"
private fun CategoryAction.label() = name.lowercase().replaceFirstChar { it.uppercase() }

@Composable
internal fun BulkCategories(
    calendar: CategoryCalendar, busy: Boolean, back: () -> Unit, load: suspend () -> Map<Long, List<String>>,
    save: (CategoryPlan) -> Unit,
) = key(calendar.source) {
    BackHandler { if (!busy) back() }
    var rows by remember { mutableStateOf<CategoryRows?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            val events = load()
            rows = withContext(Dispatchers.Default) { CategoryRows(events) }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) { failed = true }
    }
    val data = rows
    val loading = data == null && !failed
    if (data == null || data.events.isEmpty()) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            SettingsHeader("Edit categories", loading, back, calendar.source.encrypted)
            if (!loading) Text(if (failed) "Could not load categories" else "No events", Modifier.padding(24.dp))
        }
    } else CategoryForm(calendar, data, busy, back, save)
}

@Composable
private fun CategoryForm(
    calendar: CategoryCalendar, data: CategoryRows, busy: Boolean, back: () -> Unit, save: (CategoryPlan) -> Unit,
) {
    var action by remember { mutableStateOf(CategoryAction.ADD) }
    var matching by remember { mutableStateOf<Set<String>?>(null) }
    var choosingScope by remember { mutableStateOf(false) }
    var selected by remember(action) { mutableStateOf(emptySet<String>()) }
    var extra by remember(action) { mutableStateOf(emptySet<String>()) }
    var name by remember(action) { mutableStateOf("") }
    var search by remember(action) { mutableStateOf("") }
    var from by remember(action) { mutableStateOf<String?>(null) }
    val rename = action == CategoryAction.RENAME
    val canAdd = action == CategoryAction.ADD || action == CategoryAction.REPLACE
    val names = remember(extra) { extra.toList() + data.names }
    val matches = remember(names, search) {
        if (search.isBlank()) names else names.filter { it.contains(search.trim(), ignoreCase = true) }
    }
    val actions = if (data.names.isEmpty()) listOf(CategoryAction.ADD) else CategoryAction.entries
    val pending = name.trim()
    val labels = if (pending.isNotEmpty()) selected + pending else selected
    val edit = remember(action, labels, matching, from) {
        when {
            labels.isEmpty() || labels.size > 1_024 -> null
            rename && (from == null || pending == from) -> null
            else -> CategoryEdit(action, labels, matching.takeUnless { rename }, from)
        }
    }
    // Never submit the previous preview while a large calendar is being recomputed.
    var preview by remember(edit, calendar.hidden) { mutableStateOf<CategoryPlan?>(null) }
    var tooMany by remember(edit) { mutableStateOf(labels.size > 1_024) }
    LaunchedEffect(edit, calendar.hidden) {
        if (edit != null) try {
            preview = withContext(Dispatchers.Default) { edit.plan(data.events, calendar.hidden) }
        } catch (_: IllegalArgumentException) { tooMany = true }
    }
    var confirm by remember(edit, calendar.hidden) { mutableStateOf(false) }
    val plan = preview
    val changed = plan?.changes?.size ?: 0
    fun addLabel() {
        if (pending.isEmpty()) return
        if (pending !in data.counts) extra = extra + pending
        selected = selected + pending
        name = ""
    }
    if (choosingScope) {
        CategoryPicker(data.counts, matching ?: data.counts.keys, choosingScope = true, close = { choosingScope = false }) {
            matching = it.takeUnless { it == data.counts.keys }
            choosingScope = false
        }
        return
    }
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Edit categories", busy, back, calendar.source.encrypted) {
            FilledTonalButton({ confirm = true }, enabled = !busy && changed > 0) { Text("Apply") }
        }
        val fields = canAdd || rename || data.names.size > 8
        SettingsGrid(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
            item(span = { GridItemSpan(if (fields) 1 else maxLineSpan) }) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (!calendar.source.encrypted) StorageIcon(calendar.source.storage)
                        Text(calendar.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(data.events.size.eventCount(), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (actions.size > 1) {
                        Spacer(Modifier.height(8.dp))
                        InlineChoices(actions, action, { it.label() }, !busy) { action = it }
                    }
                    if (!rename && data.counts.size > 1) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(!busy) { choosingScope = true },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Apply to", Modifier.weight(1f))
                            val scope = matching
                            val target = when {
                                scope == null -> "All events"
                                scope.isEmpty() -> "No events"
                                else -> scope.joinToString { it.ifEmpty { "Uncategorized" } }
                            }
                            Text(target, Modifier.widthIn(max = 200.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.primary)
                            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp))
                        }
                    }
                }
            }
            if (fields) item {
                Column {
                    if (canAdd || rename) {
                        OutlinedTextField(name, {
                            if (it.length <= 120 && it.none(Char::isISOControl)) name = it
                        }, Modifier.fillMaxWidth().padding(vertical = 8.dp), enabled = !busy, singleLine = true,
                            label = { Text(if (rename) "Rename to" else "New category") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = if (canAdd) KeyboardActions(onDone = { addLabel() }) else KeyboardActions.Default,
                            trailingIcon = if (!canAdd) null else ({
                                IconButton({ addLabel() }, enabled = !busy && pending.isNotEmpty()) {
                                    Icon(Icons.Outlined.Add, "Add category")
                                }
                            }))
                    }
                    if (data.names.size > 8) {
                        OutlinedTextField(search, { search = it.take(120) }, Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            enabled = !busy, label = { Text("Search categories") }, singleLine = true)
                    }
                }
            }
            if (names.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (rename) "Current name" else "Categories", Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        if (!rename) {
                            TextButton({ selected = selected + matches }, enabled = !busy) { Text("All") }
                            TextButton({
                                selected = selected - matches.toSet()
                                if (pending in matches || search.isBlank()) name = ""
                            }, enabled = !busy) { Text("None") }
                        }
                    }
                    HorizontalDivider()
                }
            }
            items(matches, key = { it }) { label ->
                val checked = if (rename) label == from else label in labels
                val toggle = if (rename) Modifier.selectable(checked, !busy, Role.RadioButton) { from = label }
                    else Modifier.toggleable(checked, !busy, Role.Checkbox) {
                        if (label == pending) name = ""
                        selected = if (it) selected + label else selected - label
                    }
                Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).then(toggle).padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (rename) RadioButton(checked, null, enabled = !busy) else Checkbox(checked, null, enabled = !busy)
                    Text(label, Modifier.weight(1f))
                    data.counts[label]?.let { Text(it.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            if (matches.isEmpty() && search.isNotBlank()) item { Text("No matches", Modifier.padding(12.dp)) }
        }
        if (tooMany || plan != null) {
            HorizontalDivider()
            Text(when {
                tooMany -> "Too many categories"
                changed == 0 -> "No changes"
                changed == data.events.size -> "${changed.eventCount()} will change"
                else -> "$changed of ${data.events.size} events will change"
            },
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                color = if (tooMany) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (confirm && plan != null) ConfirmCategories(calendar, plan, data.counts, { confirm = false }) {
        confirm = false
        save(plan)
    }
}

@Composable
private fun ConfirmCategories(
    calendar: CategoryCalendar, plan: CategoryPlan, counts: Map<String, Int>, close: () -> Unit, save: () -> Unit,
) {
    val edit = plan.edit
    val list = edit.labels.joinToString(", ")
    val summary = when (edit.action) {
        CategoryAction.ADD -> "Add $list"
        CategoryAction.REMOVE -> "Remove $list"
        CategoryAction.REPLACE -> "Replace all categories with $list"
        CategoryAction.RENAME -> if (list in counts) "Merge ${edit.renameFrom} into $list" else "Rename ${edit.renameFrom} to $list"
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Update ${plan.changes.size.eventCount()}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(calendar.name, style = MaterialTheme.typography.titleMedium)
                Text(summary)
                if (!calendar.visible) Text("This calendar is hidden.")
                else {
                    if (plan.revealed > 0) Text("${plan.revealed.eventCount()} will become visible.")
                    if (plan.concealed > 0) Text("${plan.concealed.eventCount()} will be hidden.")
                }
            }
        },
        confirmButton = { TextButton(save) { Text("Update") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}
