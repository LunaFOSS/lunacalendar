package com.lunacalendar.app.model

import com.lunacalendar.core.BackupCalendar
import com.lunacalendar.core.EventStorage
import java.time.LocalDate

enum class TransferFile(val mimeType: String) {
    ICS("text/calendar"),
    PLAIN("application/octet-stream"),
    BACKUP("application/octet-stream"),
    SETTINGS("application/json"),
    READ_SETTINGS("*/*");

    fun nameHint(stamp: String = LocalDate.now().toString()): String? = when (this) {
        ICS -> "LunaCalendar-events-$stamp.ics"
        PLAIN -> "LunaCalendar-plain-$stamp.lunacal"
        BACKUP -> "LunaCalendar-encrypted-$stamp.lunacal"
        SETTINGS -> "LunaCalendar-settings-$stamp.json"
        READ_SETTINGS -> null
    }
}

data class SettingRow(
    val id: String, val section: String, val title: String, val detail: String,
    val changed: Boolean = false, val warning: String? = null, val available: Boolean = true,
)

sealed interface Transfer {
    data object Export : Transfer
    data object SaveBackup : Transfer
    data object OpenBackup : Transfer
    data object ConfirmPlaintext : Transfer
    data object ReadingSettings : Transfer
    data class Settings(val importing: Boolean, val rows: List<SettingRow>,
        val selected: Set<String> = rows.filter { it.available && (!importing || it.changed && it.warning == null) }
            .mapTo(linkedSetOf()) { it.id }) : Transfer
    data class Restore(val groups: List<RestoreGroup>, val plain: Boolean) : Transfer
}

// Null selects the entire source, including encrypted calendars that cannot be listed while locked.
// An empty set explicitly excludes that source. Zero is the ungrouped Personal vault collection.
data class ExportOptions(
    val format: TransferFile = TransferFile.BACKUP,
    val system: Set<Long>? = null,
    val encryptedCalendars: Set<Long>? = null,
    val attachments: Boolean = true,
    val privateCalendars: Set<Long>? = emptySet(),
    // National and regional calendars share personal details for the same holiday.
    val holidayCountries: Set<String> = emptySet(),
) {
    val includesSystem get() = system?.isNotEmpty() != false
    val includesEncrypted get() = encryptedCalendars?.isNotEmpty() != false
    val includesPrivate get() = privateCalendars?.isNotEmpty() != false
    val includesHolidays get() = holidayCountries.isNotEmpty()
    val hasSources get() = includesSystem || includesPrivate || includesEncrypted || includesHolidays
    val includesFiles get() = format != TransferFile.ICS && attachments
    val confirmPlaintext get() = (format == TransferFile.ICS || format == TransferFile.PLAIN) &&
        (includesPrivate || includesEncrypted || includesHolidays)
}

data class RestoreGroup(
    val name: String, val color: Int, val storage: EventStorage, val count: Int, val fileCount: Int,
    val holidayCountry: String? = null,
) {
    constructor(calendar: BackupCalendar) : this(calendar.name, calendar.color, calendar.storage,
        calendar.events.size, calendar.events.sumOf { it.attachments.size }, calendar.holidayCountry)
}

enum class RestoreTarget(val label: String, val storage: EventStorage?) {
    ORIGINAL("Original", null), SYSTEM("System", EventStorage.SYSTEM),
    PRIVATE("Private", EventStorage.PRIVATE), ENCRYPTED("Encrypted", EventStorage.ENCRYPTED);

    fun destination(source: EventStorage) = storage ?: source

    fun reducesProtection(source: EventStorage) = when (this) {
        SYSTEM -> source != EventStorage.SYSTEM
        PRIVATE -> source == EventStorage.ENCRYPTED
        else -> false
    }
}

// The keys refer to positions in the validated backup, never to live provider or vault IDs.
data class RestoreOptions(
    val calendars: Set<Int>,
    val target: RestoreTarget = RestoreTarget.ORIGINAL,
    val attachments: Boolean = true,
    val excludedEvents: Map<Int, Set<Int>> = emptyMap(),
    val replaceHolidayDetails: Boolean = false,
    val mergeMatchingCalendars: Boolean = true,
)
