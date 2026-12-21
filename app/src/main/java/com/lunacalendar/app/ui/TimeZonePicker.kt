package com.lunacalendar.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lunacalendar.core.Event
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun ZoneId.offsetAt(time: LocalDateTime): String {
    val offset = rules.getOffset(time)
    return if (offset == ZoneOffset.UTC) "UTC" else "UTC" + offset.id
}

private data class ZoneOption(val id: String, val name: String, val details: String)

@Composable
internal fun TimeZoneRow(event: Event, enabled: Boolean, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val zone = ZoneId.of(event.zoneId)
    val city = zone.id.substringAfterLast('/').replace('_', ' ')
    val offset = zone.offsetAt(event.start)
    val label = if (city == offset) offset else "$city · $offset"
    ChoiceRow(Icons.Outlined.Public, "Time zone", label, enabled) { open = true }
    if (open) TimeZonePicker(zone, event.start, { open = false }) { open = false; select(it) }
}

@Composable
private fun TimeZonePicker(selected: ZoneId, start: LocalDateTime, dismiss: () -> Unit, select: (String) -> Unit) {
    val local = ZoneId.systemDefault().id
    val options by produceState<List<ZoneOption>?>(null, selected, start, local) {
        value = withContext(Dispatchers.Default) {
            val format = DateTimeFormatter.ofPattern("z", Locale.getDefault())
            val zones = linkedSetOf(selected.id, local, "UTC") + ZoneId.getAvailableZoneIds().sorted()
            zones.map { id ->
                val zone = ZoneId.of(id)
                val offset = zone.offsetAt(start)
                val abbreviation = start.atZone(zone).format(format)
                val details = listOfNotNull(if (id == local) "Device" else null, abbreviation, offset)
                    .distinct().joinToString(" · ")
                ZoneOption(id, id.replace('_', ' '), details)
            }
        }
    }
    var query by remember { mutableStateOf("") }
    val results = remember(query, options) {
        val term = query.trim().replace('_', ' ')
        options?.filter { it.name.contains(term, true) || it.details.contains(term, true) }
    }
    Dialog(onDismissRequest = dismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).imePadding().padding(vertical = 12.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    label = { Text("Search time zones") }, singleLine = true)
                when {
                    results == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    results.isEmpty() -> Text("No matches", Modifier.padding(16.dp))
                    else -> key(query) {
                        LazyColumn(Modifier.weight(1f, fill = false)) {
                            items(results, key = { it.id }) { option ->
                                Row(Modifier.fillMaxWidth().clickable { select(option.id) }.padding(16.dp, 10.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(option.name)
                                        Text(option.details, style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (option.id == selected.id) Icon(Icons.Outlined.Check, "Selected")
                                }
                            }
                        }
                    }
                }
                TextButton(dismiss, Modifier.align(Alignment.End).padding(horizontal = 12.dp)) { Text("Cancel") }
            }
        }
    }
}
