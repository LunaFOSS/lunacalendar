package com.lunacalendar.app.data

import android.content.ContentResolver
import android.net.Uri
import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.HolidayDetails
import com.lunacalendar.app.storage.ProviderConversionUncertainException
import com.lunacalendar.core.*
import com.lunacalendar.core.vault.VaultCalendar
import com.lunacalendar.core.vault.VaultRestoreGroup
import java.io.FilterOutputStream
import java.io.OutputStream

internal fun AppGraph.systemEvents(id: Long, prefs: Preferences) = system.exportEvents(id).map { event ->
    prefs.extraReminders[event.reminderKey]?.let { event.copy(reminders = it) } ?: event
}

// Read source records, including hidden calendars and categories. Instances would duplicate series
// and only cover the dates shown in the current view.
private fun AppGraph.collectCalendars(
    prefs: Preferences, options: ExportOptions, active: () -> Boolean,
): List<BackupCalendar> = buildList {
    val systemCalendars = if (options.includesSystem) system.calendars() else emptyList()
    check(systemCalendars.map { it.id }.containsAll(options.system.orEmpty()))
    for (calendar in systemCalendars) {
        if (options.system != null && calendar.id !in options.system) continue
        check(active())
        val events = systemEvents(calendar.id, prefs)
        val color = prefs.calendarRules[calendar.id]?.color ?: calendar.color
        add(BackupCalendar(calendar.name, color, EventStorage.SYSTEM, events))
    }
    if (options.includesPrivate) {
        val sources = privateCalendars.calendars()
        check(sources.map { it.id }.containsAll(options.privateCalendars.orEmpty()))
        for (calendar in sources) {
            if (options.privateCalendars != null && calendar.id !in options.privateCalendars) continue
            check(active())
            val color = prefs.calendarRules[calendar.id]?.color ?: calendar.color
            add(BackupCalendar(calendar.name, color, EventStorage.PRIVATE, privateCalendars.exportEvents(calendar.id)))
        }
    }
    if (options.includesHolidays) {
        check(active())
        addAll(exportHolidayDetails(prefs, options.holidayCountries))
    }
    if (options.includesEncrypted) {
        check(active() && vault.isOpen)
        val groups = vault.events().groupBy { it.importId }
        val sources = vault.calendars()
        val selected = options.encryptedCalendars
        check((sources.map { it.id } + 0L).containsAll(selected.orEmpty()))
        if (selected == null || 0L in selected) {
            groups[null]?.let { add(BackupCalendar("Personal", 0xff3974c1.toInt(), EventStorage.ENCRYPTED, it)) }
        }
        for (source in sources) {
            if (selected != null && source.id !in selected) continue
            add(BackupCalendar(source.name, source.color, EventStorage.ENCRYPTED, groups[source.id].orEmpty(), source))
        }
    }
}

internal fun ContentResolver.writeDocument(uri: Uri, active: () -> Boolean, write: (OutputStream) -> Unit) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    check(active())
    checkNotNull(openOutputStream(uri, "wt")).use { destination ->
        val guarded = object : FilterOutputStream(destination) {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                check(active())
                out.write(bytes, offset, length)
            }

            override fun write(value: Int) {
                check(active())
                out.write(value)
            }
        }
        val buffer = guarded.buffered()
        write(buffer)
        buffer.flush()
    }
}

internal class NoEventsException : Exception()
internal class BackupFilesTooLarge : Exception()

internal fun AppGraph.exportCalendar(
    resolver: ContentResolver, uri: Uri, prefs: Preferences, options: ExportOptions,
    password: CharArray?, active: () -> Boolean,
) {
    val files = mutableMapOf<String, ByteArray>()
    try {
        require(options.format in listOf(TransferFile.BACKUP, TransferFile.PLAIN, TransferFile.ICS))
        require((options.format == TransferFile.BACKUP) == (password != null))
        val groups = collectCalendars(prefs, options, active)
        if (groups.isEmpty()) throw NoEventsException()
        if (options.format == TransferFile.ICS) {
            val events = groups.flatMap { calendar ->
                calendar.events.map { event ->
                    val color = event.color ?: calendar.color.takeUnless { it == 0 }
                    event.copy(color = color, editable = event.editable || calendar.holidayCountry != null)
                }
            }
            if (events.isEmpty()) throw NoEventsException()
            resolver.writeDocument(uri, active) { out ->
                writeICalendar(out, groups.singleOrNull()?.name ?: "Luna Calendar", events, groups.singleOrNull()?.color)
            }
            return
        }

        val exported = if (options.includesFiles) groups else groups.map { group ->
            group.copy(events = group.events.map { it.copy(attachments = emptyList()) })
        }
        var remaining = MAX_BACKUP_FILE_BYTES
        for (group in exported) for (event in group.events) for (file in event.attachments) {
            check(active() && file.id !in files)
            if (file.size > remaining) throw BackupFilesTooLarge()
            remaining -= file.size
            files[file.id] = attachments.read(file)
        }
        val backup = CalendarBackup(exported, files)
        resolver.writeDocument(uri, active) { out ->
            if (password != null) writeCalendarBackup(out, backup, password)
            else writePlainCalendarBackup(out, backup)
        }
    } finally {
        password?.fill('\u0000')
        files.values.forEach { it.fill(0) }
    }
}

internal fun CalendarBackup.clearFiles() = files.values.forEach { it.fill(0) }

internal data class RestoreResult(
    val preferences: Preferences, val scheduled: Boolean, val hasReminders: Boolean, val skippedEvents: Int,
)

internal fun AppGraph.restoreCalendar(
    backup: CalendarBackup, options: RestoreOptions, prefs: Preferences, active: () -> Boolean,
): RestoreResult {
    val holidayEvents = mutableListOf<Event>()
    var changes = emptyList<HolidayDetails.Change>()
    val undo = mutableListOf<() -> Unit>()
    var refreshPrivate = false
    val stored = mutableListOf<Attachment>()
    fun store(file: Attachment): Attachment {
        check(active())
        val data = backup.files.getValue(file.id)
        return attachments.store(file.name, file.type, data.inputStream()).also { stored.add(it) }
    }
    val vaultGroups = mutableListOf<VaultRestoreGroup>()
    val local = mutableMapOf<String, List<Int>>()
    var hasReminders = false
    val plan = planRestore(backup, options, prefs, active)
    var updated = prefs
    try {
        for ((group, destination, pending, device, vaultCalendar) in plan.calendars) {
            val encrypted = destination == EventStorage.ENCRYPTED
            check(active() && (!encrypted || vault.isOpen))
            if (group.holidayCountry != null && options.target == RestoreTarget.ORIGINAL) {
                holidayEvents += if (options.attachments) pending else pending.map { it.copy(attachments = emptyList()) }
                continue
            }
            val calendarId = device?.id ?: if (encrypted) 0L else -1L
            val events = pending.map { event ->
                if (event.reminders.isNotEmpty()) hasReminders = true
                val files = if (options.attachments) event.attachments.map(::store) else emptyList()
                event.copy(id = 0, calendarId = calendarId, editable = true,
                    importId = null, attachments = files, holidayKey = null, holidayDefaults = null)
            }
            if (encrypted) {
                val source = if (group.encrypted) group.vaultCalendar else VaultCalendar(group.name, group.color)
                vaultGroups.add(VaultRestoreGroup(source, events, vaultCalendar))
                continue
            }
            check(active())
            val isPrivate = destination == EventStorage.PRIVATE
            if (isPrivate) refreshPrivate = true
            if (device == null) {
                val id = if (isPrivate) privateCalendars.importCalendar(group.name, group.color, events)
                    else system.importCalendar(group.name, group.color, events) { local.putAll(it) }
                undo.add {
                    if (isPrivate) privateCalendars.deleteImportedCalendar(id) else system.deleteImportedCalendar(id)
                }
                updated = updated.withoutCalendar(id)
            } else {
                val saved = if (isPrivate) privateCalendars.insertConvertedEvents(events, device)
                    else system.insertRestoredEvents(device, events) { local.putAll(it) }
                undo.add {
                    if (isPrivate) privateCalendars.undoConvertedEvents(saved) else system.undoConvertedEvents(saved)
                }
            }
        }
        updated = updated.copy(extraReminders = updated.extraReminders + local)
        check(active())
        if (holidayEvents.isNotEmpty()) {
            changes = holidayDetails.restore(holidayEvents, options.replaceHolidayDetails, ::store)
            if (changes.any { !it.after.reminders.isNullOrEmpty() }) hasReminders = true
            check(active())
        }
        // Publish the vault groups together, last. A scheduler error after that commit is a warning only.
        val vaultScheduled = vaultGroups.isEmpty() || reminders.replace { limit ->
            check(active())
            vault.restoreAndPlanReminders(vaultGroups, limit)
        }
        val refresh = refreshPrivate || changes.isNotEmpty()
        val localScheduled = !refresh || runCatching { calendarAlarms.refresh() }.isSuccess
        for (change in changes) {
            for (file in change.before.attachments - change.after.attachments.toSet()) {
                runCatching { attachments.remove(file) }
            }
        }
        return RestoreResult(updated, vaultScheduled && localScheduled, hasReminders, plan.skippedEvents)
    } catch (error: Exception) {
        if (changes.isNotEmpty()) runCatching { holidayDetails.undo(changes) }.onFailure {
            error.addSuppressed(it)
            // A concurrent edit can retain files from this restore.
            stored.removeAll(changes.flatMap { change -> change.after.attachments }.toSet())
        }
        // An interrupted write or failed undo can leave live attachment references.
        var cleanupSafe = error !is ProviderConversionUncertainException
        for (rollback in undo.asReversed()) {
            runCatching(rollback).onFailure {
                error.addSuppressed(it)
                cleanupSafe = false
            }
        }
        if (cleanupSafe) stored.forEach { runCatching { attachments.remove(it) } }
        throw error
    }
}
