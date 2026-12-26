package com.lunacalendar.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.Transfer

@Composable
internal fun SettingsReview(page: Transfer.Settings, busy: Boolean, select: (Set<String>) -> Unit) {
    var changes by remember { mutableStateOf(false) }
    var warnings by remember { mutableStateOf(false) }
    val shown = remember(page.rows, changes, warnings) {
        page.rows.filter { (!changes || it.changed) && (!warnings || it.warning != null) }
    }
    val visible = remember(shown) { shown.filter { it.available }.mapTo(mutableSetOf()) { it.id } }
    val selected = page.selected
    val colors = MaterialTheme.colorScheme
    SettingsGrid(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item(span = { GridItemSpan(if (page.importing) maxLineSpan else 1) }) {
            StorageNote(if (page.importing) "Only checked settings and calendar rules will be replaced. Events and passwords stay unchanged."
                else "Selected settings, calendar names and rules are saved in plain text. Events, passwords and vault data are excluded.")
        }
        if (page.importing) item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(changes, { changes = !changes }, { Text("Changes (${page.rows.count { it.changed }})") })
                FilterChip(warnings, { warnings = !warnings }, { Text("Warnings (${page.rows.count { it.warning != null }})") })
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} selected", Modifier.weight(1f))
                TextButton({ select(selected + visible) }, enabled = !busy && !selected.containsAll(visible)) { Text("All") }
                TextButton({ select(selected - visible) }, enabled = !busy && selected.any { it in visible }) { Text("None") }
            }
        }
        if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text("No matching settings") }
        for ((section, rows) in shown.groupBy { it.section }) {
            val ids = rows.filter { it.available }.map { it.id }
            val checked = when (ids.count { it in selected }) {
                0 -> ToggleableState.Off
                ids.size -> ToggleableState.On
                else -> ToggleableState.Indeterminate
            }
            item(key = section, span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .triStateToggleable(checked, !busy && ids.isNotEmpty(), Role.Checkbox) {
                            select(if (checked == ToggleableState.On) selected - ids.toSet() else selected + ids)
                        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TriStateCheckbox(checked, null, enabled = !busy && ids.isNotEmpty())
                        Text(section, style = MaterialTheme.typography.titleSmall, color = colors.primary)
                    }
                    HorizontalDivider()
                }
            }
            items(rows, key = { it.id }) { row ->
                val enabled = !busy && row.available
                val included = row.id in selected
                Row(Modifier.fillMaxWidth().heightIn(min = 54.dp)
                    .toggleable(included, enabled, Role.Checkbox) { select(if (it) selected + row.id else selected - row.id) }
                    .padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Checkbox(included, null, enabled = enabled)
                    Column {
                        Text(row.title, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (row.detail.isNotEmpty()) StorageNote(row.detail)
                        row.warning?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error) }
                    }
                }
            }
        }
    }
}
