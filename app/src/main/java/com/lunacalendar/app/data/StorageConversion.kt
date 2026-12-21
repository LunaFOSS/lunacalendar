package com.lunacalendar.app.data

import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.ProviderConversionUncertainException
import com.lunacalendar.app.storage.needsLocalReminders
import com.lunacalendar.core.*
import com.lunacalendar.core.vault.VaultCalendar
import java.time.LocalDate

internal data class ConversionPreview(
    val from: StorageCalendar, val records: List<Event>, val selected: LocalDate?,
) {
    val wholeCalendar get() = selected == null
}

internal data class ConversionResult(
    val destination: CalendarSource,
    val preferences: Preferences,
    val warning: String?,
    val hasReminders: Boolean = false,
)

internal class CheckBothCalendars(cause: Exception) : IllegalStateException(cause)

private fun Event.withAlerts(prefs: Preferences): Event {
    if (storage != EventStorage.SYSTEM) return this
    return prefs.extraReminders[reminderKey]?.let { copy(reminders = it) } ?: this
}

// Never convert the rows in the visible date range. They can be filtered,
// projected into the display zone, or expanded into hundreds of occurrences.
internal fun AppGraph.reviewConversion(
    from: StorageCalendar, editor: Editor?, prefs: Preferences,
): ConversionPreview {
    val source = from.key
    val master = editor?.let { it.series ?: it.original }
    val records = when (source.storage) {
        EventStorage.SYSTEM -> if (master == null) system.conversionEvents(source.id)
            else listOf(system.conversionEvent(master.id))
        EventStorage.PRIVATE -> if (master == null) privateCalendars.exportEvents(source.id)
            else listOf(checkNotNull(privateCalendars.event(master.id)))
        EventStorage.ENCRYPTED -> vault.events().filter { it.source == source && (master == null || master.id == it.id) }
    }
    if (master != null) check(records.single().withAlerts(prefs) == master)
    for (record in records) {
        check(record.source == source)
        record.withAlerts(prefs).validateForExchange()
    }
    return ConversionPreview(from, records, editor?.original?.firstDay)
}

private data class Parts(val moving: List<Event>, val remaining: Event? = null)

private fun ConversionPreview.parts(scope: SeriesScope): Parts {
    if (scope == SeriesScope.ALL) return Parts(records)
    val master = records.single()
    val day = checkNotNull(selected)
    val occurrence = master.atSeriesDate(day)
    val left = master.changeSeries(day, null, scope).singleOrNull()
    val split = master.changeSeries(day, occurrence, scope)
    val moving = if (scope == SeriesScope.PAST) split.first() else split.last()
    return Parts(listOf(moving.copy(id = master.id)), left)
}

// Capture an undo operation immediately after the destination commits. Nothing
// already in the destination calendar is ever removed by a failed conversion.
private class Destination {
    lateinit var key: CalendarSource
    var alerts: Map<String, List<Int>> = emptyMap()
    var scheduled = true
    var undo: (() -> Unit)? = null
}

private fun AppGraph.writeDestination(
    staged: Destination, target: EventStorage, calendar: StorageCalendar?, name: String,
    from: StorageCalendar, events: List<Event>,
) {
    val rule = from.rule
    val color = rule.color ?: 0xff3974c1.toInt()
    when (target) {
        EventStorage.ENCRYPTED -> {
            val create = if (calendar == null) VaultCalendar(name, color, timedReminders = rule.timedReminders,
                allDayReminders = rule.allDayReminders, hiddenCategories = rule.hiddenCategories, visible = from.visible)
                else null
            staged.scheduled = reminders.replace { limit ->
                vault.receiveConversion(create, events, limit) { saved ->
                    staged.key = saved.first().source
                    staged.undo = {
                        reminders.replace { capacity ->
                            if (calendar == null) vault.removeConverted(saved.first().importId, saved,
                                wholeCalendar = true, remaining = null, limit = capacity)
                            else vault.undoConvertedEvents(saved, capacity)
                        }
                    }
                }
            }
        }
        EventStorage.PRIVATE -> if (calendar == null) {
            val id = privateCalendars.importCalendar(name, color, events)
            staged.key = CalendarSource(id, false)
            staged.undo = { privateCalendars.deleteImportedCalendar(id) }
        } else {
            val saved = privateCalendars.insertConvertedEvents(events)
            staged.key = calendar.key
            staged.undo = { privateCalendars.undoConvertedEvents(saved) }
        }
        EventStorage.SYSTEM -> if (calendar == null) {
            val id = system.importConvertedCalendar(name, color, events) { staged.alerts = it }
            staged.key = CalendarSource(id, false)
            staged.undo = { system.deleteImportedCalendar(id) }
        } else {
            val native = events.map {
                if (it.needsLocalReminders(calendar.maxReminders)) it.copy(reminders = emptyList()) else it
            }
            val saved = system.insertConvertedEvents(native)
            staged.key = calendar.key
            staged.undo = { system.undoConvertedEvents(saved) }
            check(saved.size == events.size)
            staged.alerts = buildMap {
                events.forEachIndexed { index, event ->
                    if (native[index].reminders != event.reminders) put(saved[index].reminderKey, event.reminders)
                }
            }
        }
    }
}

private fun AppGraph.removeSource(input: ConversionPreview, remaining: Event?, removeCalendar: Boolean): Boolean {
    val source = input.from.key
    val events = input.records
    when (source.storage) {
        EventStorage.ENCRYPTED -> return reminders.replace { limit ->
            vault.removeConverted(source.id.takeUnless { it == 0L }, events, input.wholeCalendar, remaining, limit, removeCalendar)
        }
        EventStorage.SYSTEM -> if (input.wholeCalendar) {
            system.removeConvertedCalendar(source.id, events, removeCalendar)
        } else system.removeConvertedEvent(events.single(), remaining)
        EventStorage.PRIVATE -> when {
            input.wholeCalendar -> privateCalendars.removeConvertedCalendar(source.id, events, removeCalendar)
            remaining != null -> privateCalendars.replaceSeries(events.single(), listOf(remaining))
            else -> privateCalendars.delete(events.single().id, events.single())
        }
    }
    return true
}

private fun Preferences.afterConversion(
    input: ConversionPreview, parts: Parts, staged: Destination, removed: Boolean, merge: CalendarMerge?,
): Preferences {
    val from = input.from
    var next = this
    if (removed && !from.key.encrypted) {
        if (input.wholeCalendar && (merge?.removeSource ?: from.removable)) next = withoutCalendar(from.key.id)
        else if (parts.remaining == null) next = copy(extraReminders = extraReminders - input.records.map { it.reminderKey }.toSet())
    }
    // Only a newly created calendar inherits the source calendar’s settings.
    if (input.wholeCalendar && merge == null && !staged.key.encrypted) {
        val id = staged.key.id
        next = next.withoutCalendar(id).withRule(id, from.rule.copy(color = null))
        if (!from.visible) next = next.copy(hiddenCalendars = next.hiddenCalendars + id)
    }
    return next.copy(extraReminders = next.extraReminders + staged.alerts)
}

// Source and destination live in different databases. Always insert first,
// revalidate the source at removal and compensate on a rejected write. Rotate
// attachment keys so a previous unencrypted record cannot unlock the vault copy.
internal suspend fun AppGraph.convertStorage(
    input: ConversionPreview, scope: SeriesScope, target: EventStorage,
    calendar: StorageCalendar?, name: String, merge: CalendarMerge? = null, active: () -> Boolean,
): ConversionResult {
    val source = input.from.key
    require(source.storage != target && input.records.isNotEmpty())
    if (input.wholeCalendar) require(scope == SeriesScope.ALL)
    if (merge != null) {
        require(input.wholeCalendar && merge.from == source && merge.into == calendar?.key)
        require(!merge.removeSource || input.from.removable)
        check(input.records.size == merge.count)
    }
    if (calendar == null) require(input.wholeCalendar && name.isNotBlank() && merge == null)
    else require(calendar.key.storage == target && (merge != null || !input.wholeCalendar))
    val parts = input.parts(scope)
    val removedCalendar = source.takeIf { input.wholeCalendar && (merge?.removeSource ?: input.from.removable) }
    val staged = Destination()
    val created = mutableListOf<Attachment>()
    var uncertain = false
    var scheduled = true
    var hasReminders = false
    lateinit var updated: Preferences
    val move: () -> Unit = {
        check(active())
        val prefs = settings.load()
        val id = if (target == EventStorage.ENCRYPTED) 0L else calendar?.key?.id ?: -1L
        val group = calendar?.key?.id?.takeIf { target == EventStorage.ENCRYPTED && it != 0L }
        try {
            val drafts = parts.moving.map { record ->
                check(active())
                val files = record.attachments.map { file ->
                    check(active())
                    attachments.duplicate(file).also(created::add)
                }
                record.withAlerts(prefs).copy(id = 0, calendarId = id, importId = group, attachments = files)
                    .also { it.validateForExchange() }
            }
            check(active())
            hasReminders = drafts.any { it.reminders.isNotEmpty() }
            writeDestination(staged, target, calendar, name, input.from, drafts)
            // Once encrypted data is committed, finish the already authorized
            // removal even if the vault locks while the provider replies.
            if (target != EventStorage.ENCRYPTED) check(active())
            try {
                scheduled = removeSource(input, parts.remaining, removedCalendar != null)
            } catch (_: ProviderConversionUncertainException) {
                // Deleting the destination could now lose the only surviving copy.
                uncertain = true
            }
        } catch (failure: Exception) {
            try {
                staged.undo?.invoke()
            } catch (rollback: Exception) {
                failure.addSuppressed(rollback)
                throw CheckBothCalendars(failure)
            }
            if (failure is ProviderConversionUncertainException) throw CheckBothCalendars(failure)
            created.forEach(attachments::remove)
            throw failure
        }
        updated = prefs.afterConversion(input, parts, staged, !uncertain, merge)
        settings.save(updated)
        if (!uncertain && parts.remaining == null) {
            for (event in input.records) event.attachments.forEach(attachments::remove)
        }
    }
    val exportsReady = if (merge == null) exports.convertStorage(removedCalendar, move)
        else exports.mergeCalendars(merge, move)
    widgets.refreshSoon()
    // Partial moves can leave the same series ID in place. Its posted alert
    // may link to a date now protected by a different storage type.
    runCatching { calendarAlarms.dismissMoved(input.records) }
    val alarmsReady = runCatching { calendarAlarms.refresh() }.isSuccess
    val warning = when {
        uncertain -> "Check both calendars. Android could not confirm removal."
        !exportsReady -> "Storage changed. Check scheduled exports."
        !scheduled || !staged.scheduled || !alarmsReady -> "Storage changed. Check reminders."
        else -> null
    }
    return ConversionResult(staged.key, updated, warning, hasReminders)
}
