package com.lunacalendar.app.data

import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.model.CalendarMerge
import com.lunacalendar.app.model.StorageCalendar
import com.lunacalendar.app.model.afterMerge
import com.lunacalendar.app.storage.UnsupportedCalendarMergeException
import com.lunacalendar.core.SeriesScope

internal suspend fun AppGraph.mergeIntoCalendar(
    merge: CalendarMerge, from: StorageCalendar, into: StorageCalendar, active: () -> Boolean,
): ConversionResult {
    require(merge.from == from.key && merge.into == into.key)
    require(!merge.removeSource || from.removable)
    check(active())
    if (merge.changesStorage) {
        val input = reviewConversion(from, null, settings.load())
        if (input.records.size != merge.count) {
            throw UnsupportedCalendarMergeException("Event count changed. Review the merge again.")
        }
        return convertStorage(input, SeriesScope.ALL, into.key.storage, into, into.name, merge, active)
    }

    // Reparent rows within a store. This preserves IDs and native provider
    // features such as attendees and exceptions that cannot leave that store.
    var remindersReady = true
    val exportsReady = exports.mergeCalendars(merge) {
        check(active())
        if (merge.from.encrypted) {
            val source = merge.from.id.takeUnless { it == 0L }
            val destination = merge.into.id.takeUnless { it == 0L }
            remindersReady = reminders.replace { limit ->
                check(active())
                vault.mergeCalendarsAndPlanReminders(source, destination, merge.removeSource, merge.count, limit)
            }
        } else {
            val moved = if (merge.from.isPrivate) privateCalendars.mergeCalendars(
                merge.from.id, merge.into.id, merge.removeSource, merge.count)
            else system.mergeCalendars(merge.from.id, merge.into.id, merge.removeSource, merge.count)
            settings.save(settings.load().afterMerge(merge, moved))
        }
    }
    if (!merge.from.encrypted) {
        widgets.refreshSoon()
        remindersReady = runCatching { calendarAlarms.refresh() }.isSuccess
    }
    val warning = when {
        !exportsReady -> "Calendars merged. Check scheduled exports."
        !remindersReady -> "Calendars merged. Could not schedule reminders."
        else -> null
    }
    return ConversionResult(merge.into, settings.load(), warning)
}
