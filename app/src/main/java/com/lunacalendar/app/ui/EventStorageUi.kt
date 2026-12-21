package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lunacalendar.core.EventStorage

internal val EventStorage.label get() = when (this) {
    EventStorage.SYSTEM -> "System"
    EventStorage.PRIVATE -> "Private"
    EventStorage.ENCRYPTED -> "Encrypted"
}

internal val EventStorage.icon get() = when (this) {
    EventStorage.SYSTEM -> Icons.Outlined.CalendarToday
    EventStorage.PRIVATE -> Icons.Outlined.PersonOutline
    EventStorage.ENCRYPTED -> Icons.Outlined.Lock
}

internal val EventStorage.accessNote get() = when (this) {
    EventStorage.SYSTEM -> "Apps with calendar access can read these events."
    EventStorage.PRIVATE -> "Stored only in Luna Calendar, without vault encryption."
    EventStorage.ENCRYPTED -> "Stored in Luna Calendar’s vault. Unlock to view or edit."
}

internal val EventStorage.notificationNote get() = when (this) {
    EventStorage.SYSTEM -> "Notifications show event titles. Other calendar apps may also send alerts."
    EventStorage.PRIVATE -> "Luna Calendar shows event titles in notifications, even with the vault locked."
    EventStorage.ENCRYPTED -> "Notifications say “Encrypted event”, even when the vault is unlocked."
}

@Composable
internal fun StorageIcon(storage: EventStorage) {
    Icon(storage.icon, storage.label, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun StorageNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun StorageSelector(storage: EventStorage, enabled: Boolean, importing: Boolean = false, calendar: String? = null,
    change: (EventStorage) -> Unit) {
    InlineChoices(EventStorage.entries, storage, { it.label }, enabled, change)
    StorageDescription(storage, importing, calendar)
}

@Composable
internal fun StorageDescription(storage: EventStorage, importing: Boolean = false, calendar: String? = null,
    change: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StorageIcon(storage)
        Column(Modifier.weight(1f)) {
            if (calendar != null) Text(calendar, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            StorageNote(storage.accessNote + if (importing && storage != EventStorage.SYSTEM)
                " The original file stays unchanged." else "")
        }
        if (change != null) TextButton(change) { Text("Change storage") }
    }
}

@Composable
internal fun StorageHelp(back: () -> Unit) {
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Event storage", false, back)
        Column(Modifier.widthIn(max = 620.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Section("Access") {
                for (storage in EventStorage.entries) {
                    if (storage != EventStorage.SYSTEM) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(storage.icon, null, Modifier.size(20.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(storage.label, style = MaterialTheme.typography.titleMedium)
                            Explanation(when (storage) {
                                EventStorage.SYSTEM -> "Android stores these events in its local calendar provider. Apps with calendar access can read them. URLs, categories and attachments added in Luna Calendar stay in the app."
                                EventStorage.PRIVATE -> "These events stay in the app without vault encryption. Anyone who opens Luna Calendar can read them. Other apps can’t access them through Android’s calendar provider."
                                EventStorage.ENCRYPTED -> "Luna Calendar encrypts events and attachments in the vault. Unlock with your password or a device credential if enabled. Locking hides them from the calendar and search."
                            })
                            if (storage == EventStorage.SYSTEM) {
                                Explanation("Account calendars are read only. Luna Calendar doesn’t export their events or send their reminders.")
                            }
                        }
                    }
                }
            }
            Section("Notifications and widgets") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Explanation("System and Private notifications show titles. Android controls lock screen visibility. Other calendar apps can also send System reminders.")
                    Explanation("Encrypted alerts say “Encrypted event.” Luna Calendar stores alert times outside the vault so they can fire while locked.")
                    Explanation("Hiding a Private or Encrypted calendar in Settings stops its reminders. Temporary view filters do not affect reminders.")
                    Explanation("Widgets show local System events by default. Choose account and Private calendars separately for each widget. Encrypted details you choose to show remain visible when the vault locks. The home screen app can read anything shown.")
                }
            }
            Section("Changing storage") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Explanation("Use Change storage on a saved event or in a calendar’s settings. For a repeating event, choose one occurrence, part of the series or the entire series.")
                    Explanation("Encryption can’t protect existing copies. Moving out of the vault makes events readable without unlocking. Check the destination’s widgets and scheduled exports.")
                }
            }
            Section("Files and backups") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Explanation("Luna Calendar keeps attachments in the app for all three types. Saving a copy creates a readable file. The original file stays unchanged.")
                    Explanation("Anyone with an .ics file or plaintext backup can read the included events. An encrypted backup protects all selected data. Scheduled exports that include Encrypted events wait for vault unlock.")
                    Explanation("Clearing app data or uninstalling Luna Calendar removes all attachments and all Private and Encrypted events. Deleting the vault removes only Encrypted data. Exported files remain.")
                }
            }
        }
    }
}

@Composable
private fun Explanation(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
