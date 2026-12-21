package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal data class EventChoice(val index: Int, val title: String, val date: LocalDate)

@Composable
internal fun EventSelection(
    items: List<EventChoice>, initiallyExcluded: Set<Int>, close: () -> Unit, apply: (Set<Int>) -> Unit,
) {
    var excluded by remember { mutableStateOf(initiallyExcluded) }
    var search by remember { mutableStateOf("") }
    val sorted = remember(items) { items.sortedBy { it.date } }
    val matches = remember(sorted, search) { sorted.filter { it.title.contains(search.trim(), ignoreCase = true) } }
    val selected = remember(sorted, excluded) { sorted.count { it.index !in excluded } }
    val date = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Events", false, close) {
            FilledTonalButton({ apply(excluded) }) { Text("Done") }
        }
        Column(Modifier.widthIn(max = 620.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            if (items.size > 6) OutlinedTextField(search, { search = it.take(180) },
                Modifier.fillMaxWidth().padding(top = 12.dp), label = { Text("Search events") }, singleLine = true)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("$selected of ${items.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton({ excluded = excluded - matches.map { it.index }.toSet() }) { Text("All") }
                TextButton({ excluded = excluded + matches.map { it.index } }) { Text("None") }
            }
            LazyColumn(Modifier.weight(1f)) {
                items(matches, key = { it.index }) { item ->
                    val checked = item.index !in excluded
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, role = Role.Checkbox) {
                        excluded = if (it) excluded - item.index else excluded + item.index
                    }.padding(vertical = 6.dp, horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Checkbox(checked, null)
                        Column(Modifier.weight(1f)) {
                            Text(item.title.ifBlank { "Untitled" }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(item.date.format(date), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (matches.isEmpty()) item { Text("No matches", Modifier.padding(12.dp)) }
            }
        }
    }
}
