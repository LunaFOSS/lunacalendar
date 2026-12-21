package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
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
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text(if (choosingScope) "Apply to" else "Categories", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
            FilledTonalButton({ done(checked) }, enabled = !choosingScope || checked.isNotEmpty()) { Text("Done") }
        }
        HorizontalDivider()
        Column(Modifier.widthIn(max = 620.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            if (allowNew || names.size > 8) {
                OutlinedTextField(query, { if (it.length <= 120) query = it }, Modifier.fillMaxWidth().padding(top = 12.dp),
                    label = { Text(if (allowNew) "Category" else "Search") }, singleLine = true,
                    trailingIcon = {
                        if (allowNew) IconButton({
                            val label = query.trim()
                            extra = extra + label
                            checked = checked + label
                            query = ""
                        }, enabled = query.isNotBlank()) { Icon(Icons.Outlined.Add, "Add category") }
                    })
            }
            if (names.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton({ checked = checked + matches }) { Text("All") }
                TextButton({ checked = checked - matches.toSet() }) { Text("None") }
            }
            LazyColumn(Modifier.weight(1f)) {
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
}
