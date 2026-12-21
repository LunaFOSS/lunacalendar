package com.lunacalendar.app.model

import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.PRIVATE_CALENDAR_ID
import java.time.LocalDate

// Provider IDs and vault import IDs can overlap. Personal vault events have no import ID.
data class CalendarSource(val id: Long, val encrypted: Boolean, val holidayKey: String? = null) {
    val isPrivate get() = !encrypted && id <= PRIVATE_CALENDAR_ID
    val storage get() = when {
        encrypted -> EventStorage.ENCRYPTED
        isPrivate -> EventStorage.PRIVATE
        else -> EventStorage.SYSTEM
    }
}

// These selections live only in the current view model. Null includes future sources as well,
// whereas an empty set intentionally shows nothing until the next selection.
data class CalendarFilters(
    val calendars: Set<CalendarSource>? = null,
    val categories: Set<String>? = null,
    val allDay: Boolean? = null,
    val repeating: Boolean = false,
    val reminders: Boolean = false,
    val attachments: Boolean = false,
) {
    val active get() = calendars != null || categories != null || allDay != null || repeating || reminders || attachments

    fun matches(event: Event): Boolean {
        if (calendars != null && CalendarSource(event.importId ?: event.calendarId, event.encrypted, event.holidayKey) !in calendars)
            return false
        if (categories != null) {
            if (event.categories.isEmpty()) {
                if ("" !in categories) return false
            } else if (event.categories.none { it in categories }) return false
        }
        return (allDay == null || allDay == event.allDay) &&
            (!repeating || event.repeat != Repeat.NONE) &&
            (!reminders || event.reminders.isNotEmpty()) &&
            (!attachments || event.attachments.isNotEmpty())
    }

    fun applyTo(schedule: Map<LocalDate, List<Event>>): Map<LocalDate, List<Event>> {
        if (!active && schedule.values.none { rows -> rows.count { it.holidayKey != null } > 1 }) return schedule
        return buildMap {
            for ((day, events) in schedule) {
                val matches = distinctHolidays(if (active) events.filter(::matches) else events)
                if (matches.isNotEmpty()) put(day, matches)
            }
        }
    }
}

internal data class FilterCalendar(val key: CalendarSource, val name: String, val color: Int?, val categories: Set<String>)

// Build the choices from calendar metadata, independent of the page, search text and current filter.
// The saved visibility rules in Settings still control which events can appear in the first place.
internal fun CalendarState.filterCalendars(): List<FilterCalendar> = buildList {
    for (calendar in displayCalendars + privateCalendars) {
        if (calendar.id in preferences.hiddenCalendars) continue
        val rule = preferences.calendarRules[calendar.id]
        val label = if (calendar.isAccount) "${calendar.name} · Account" else calendar.name
        add(FilterCalendar(CalendarSource(calendar.id, false), label, rule?.color ?: calendar.color,
            calendar.categoryCounts.keys - rule?.hiddenCategories.orEmpty()))
    }
    for (holiday in preferences.holidays) {
        if (holiday.visible) add(FilterCalendar(CalendarSource(-1L, false, holiday.key), holiday.name, holiday.color,
            holiday.categories.mapTo(linkedSetOf(), ::holidayCategoryLabel)))
    }
    if (unlocked) {
        encryptedCategoryCounts[0L]?.let {
            add(FilterCalendar(CalendarSource(0L, true), "Personal", null, it.keys))
        }
        for (calendar in encryptedCalendars) {
            if (calendar.visible) add(FilterCalendar(CalendarSource(calendar.id, true), calendar.name,
                calendar.color, encryptedCategoryCounts[calendar.id].orEmpty().keys - calendar.hiddenCategories))
        }
    }
}
