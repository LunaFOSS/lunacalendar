package com.lunacalendar.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

internal data class NotificationEdit(val allDay: Boolean, val minutes: Int?)

@Composable
internal fun NumberField(label: String, text: String, maximum: Int, modifier: Modifier = Modifier, change: (String) -> Unit) {
    OutlinedTextField(text, { value ->
        if (value.length <= maximum.toString().length && value.all { it in '0'..'9' }) change(value)
    }, modifier, singleLine = true, label = { Text(label) },
        isError = text.isNotEmpty() && text.toInt() !in 1..maximum,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

@Composable
internal fun <T> Options(current: T, items: List<T>, label: (T) -> String, modifier: Modifier = Modifier, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(Modifier.heightIn(min = 48.dp).clickable { open = true },
            verticalAlignment = Alignment.CenterVertically) {
            Text(label(current), Modifier.weight(1f, fill = false), color = MaterialTheme.colorScheme.primary)
            Icon(Icons.Outlined.ExpandMore, null, Modifier.size(20.dp))
        }
        ChoiceMenu(open, { open = false }) {
            items.forEach { item ->
                ChoiceItem(label(item), item == current) { open = false; select(item) }
            }
        }
    }
}
