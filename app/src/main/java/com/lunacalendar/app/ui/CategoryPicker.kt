package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun CategoryPicker(counts: Map<String, Int>, initial: Set<String>, allowNew: Boolean = false,
    choosingScope: Boolean = false, close: () -> Unit, done: (Set<String>) -> Unit) {
    var checked by remember { mutableStateOf(initial) }
    var extra by remember { mutableStateOf(emptySet<String>()) }
    var query by remember { mutableStateOf("") }
    val names = remember(counts, extra) { (counts.keys + extra).sortedWith(String.CASE_INSENSITIVE_ORDER) }
    val matches = names.filter { it.ifEmpty { "Uncategorized" }.contains(query.trim(), ignoreCase = true) }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader(if (choosingScope) "Apply to" else "Categories", false, close) {
            FilledTonalButton({ done(checked) }, enabled = !choosingScope || checked.isNotEmpty()) { Text("Done") }
        }
        SelectionToolbar(search = if (!allowNew && names.size <= 8) null else ({
            OutlinedTextField(query, { if (it.length <= 120) query = it }, Modifier.fillMaxWidth(),
                label = { Text(if (allowNew) "Category" else "Search") }, singleLine = true,
                trailingIcon = {
                    if (allowNew) IconButton({
                        val label = query.trim()
                        extra = extra + label
                        checked = checked + label
                        query = ""
                    }, enabled = query.isNotBlank()) { Icon(Icons.Outlined.Add, "Add category") }
                })
        })) {
            if (names.isNotEmpty()) {
                TextButton({ checked = checked + matches }) { Text("All") }
                TextButton({ checked = checked - matches.toSet() }) { Text("None") }
            }
        }
        SettingsGrid(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp)) {
            items(matches, key = { it }) { label ->
                val selected = label in checked
                val name = label.ifEmpty { "Uncategorized" }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min = 52.dp)
                        .toggleable(selected, role = Role.Checkbox) { checked = if (it) checked + label else checked - label }
                        .padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Checkbox(selected, onCheckedChange = null)
                        Text(name, Modifier.weight(1f))
                        counts[label]?.takeIf { it > 0 }?.let {
                            Text(it.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (choosingScope) TextButton({ checked = setOf(label) },
                        Modifier.semantics { contentDescription = "Only $name" }) {
                        Text("Only")
                    }
                }
            }
        }
    }
}
