package com.lunacalendar.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event

@Composable
internal fun OpenUrl(value: String) {
    val context = LocalContext.current
    val uri = value.trim().toUri()
    if (uri.scheme?.lowercase() !in listOf("http", "https") || uri.host.isNullOrBlank()) return
    IconButton({
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
        }
    }) { Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Open URL") }
}

@Composable
internal fun EventFiles(event: Event, enabled: Boolean, busy: Boolean, onDocument: (Attachment?) -> Unit,
    update: (Event) -> Unit) {
    val context = LocalContext.current
    var export by remember { mutableStateOf<Attachment?>(null) }
    for (file in event.attachments) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(!busy) { export = file },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.Download, "Save a copy", Modifier.size(20.dp))
                Column {
                    Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Formatter.formatShortFileSize(context, file.size), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (enabled) IconButton({ update(event.copy(attachments = event.attachments - file)) }) {
                Icon(Icons.Outlined.Close, "Remove ${file.name}")
            }
        }
    }
    export?.let { file ->
        AlertDialog(onDismissRequest = { export = null },
            title = { Text(if (event.encrypted) "Save unencrypted copy?" else "Save a copy?") },
            text = { Text("${file.name}\n\nAnyone with access to the copy can read it.") },
            confirmButton = { TextButton({ export = null; onDocument(file) }) { Text("Save a copy") } },
            dismissButton = { TextButton({ export = null }) { Text("Cancel") } })
    }
}
