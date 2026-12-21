package com.lunacalendar.app.widget

import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.includes
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import com.lunacalendar.core.monthGrid
import java.time.LocalDate

internal fun WidgetKind.window(date: LocalDate, prefs: Preferences, config: WidgetConfig = WidgetConfig()): DateWindow {
    if (this == WidgetKind.MONTH) return date.monthGrid(prefs.firstDay)
    val days = config.agendaDays.coerceIn(1, AGENDA_MONTH)
    return DateWindow(date, minOf(date.plusDays(days.toLong()), date.plusMonths(1)))
}

// The signed-in projection covers browsing around the displayed month. A more distant
// page, or crossing a time zone, needs a new snapshot from an authenticated session.
internal fun projectionWindow(date: LocalDate) = date.withDayOfMonth(1).let {
    DateWindow(it.minusMonths(2), it.plusMonths(5))
}

// The launcher receives both orientations in one binder transaction. Use bounded
// scrollable pages so even a dense month with long titles and locations fits.
internal const val AGENDA_PAGE_SIZE = 64

internal data class AgendaSlice(val entries: List<Pair<LocalDate, WidgetEntry>>, val index: Int, val count: Int)

internal fun WidgetPage.agendaSlice(): AgendaSlice {
    val all = buildList {
        for ((day, items) in days) {
            if (day < date) continue
            // An event in progress when the range starts appears once, on the first day.
            for (item in items) if (day == date || item.firstDay == day) add(day to item)
        }
    }
    val pages = ((all.size - 1) / AGENDA_PAGE_SIZE) + 1
    val index = agendaPage.coerceIn(0, pages - 1)
    val start = index * AGENDA_PAGE_SIZE
    return AgendaSlice(all.subList(start, minOf(start + AGENDA_PAGE_SIZE, all.size)), index, pages)
}

internal fun WidgetKind.navigate(date: LocalDate, delta: Long, today: LocalDate): LocalDate? {
    val next = if (this == WidgetKind.MONTH) date.plusMonths(delta).withDayOfMonth(1) else date.plusDays(delta)
    if (next.year !in 1900..2100) return date
    return next.takeUnless { it == today || this == WidgetKind.MONTH && it == today.withDayOfMonth(1) }
}

internal fun WidgetConfig.visibleHolidays(prefs: Preferences) = prefs.holidays.filter {
    it.visible && holidayCalendars?.contains(it.key) != false
}

internal fun WidgetConfig.calendarEntries(
    prefs: Preferences, calendars: List<DeviceCalendar>, events: List<Event>,
): List<WidgetEntry> {
    val colors = calendars.filter { calendar ->
        calendar.id !in prefs.hiddenCalendars && when {
            calendar.isAccount -> prefs.showAccountCalendars && calendar.id in accountCalendars
            calendar.isPrivate -> privateCalendars?.contains(calendar.id) != false
            else -> system?.contains(calendar.id) != false
        }
    }.associate { it.id to (prefs.calendarRules[it.id]?.color ?: it.color) }
    return events.mapNotNull { event ->
        val color = colors[event.calendarId] ?: return@mapNotNull null
        if (event.encrypted || !prefs.includes(event)) return@mapNotNull null
        WidgetEntry(event.start, event.end, event.allDay, event.title.ifBlank { "Event" }.take(256),
            event.location.take(256), event.color ?: color.takeUnless { it == 0 }?.let { it or 0xff000000.toInt() },
            storage = event.storage, eventId = event.id)
    }
}

internal fun DateWindow.groupEntries(entries: List<WidgetEntry>): Map<LocalDate, List<WidgetEntry>> {
    val result = sortedMapOf<LocalDate, MutableList<WidgetEntry>>()
    val order = compareByDescending<WidgetEntry> { it.allDay }.thenBy { it.start }.thenBy { it.end }.thenBy { it.title }
    for (entry in entries.sortedWith(order)) {
        var day = maxOf(entry.firstDay, from)
        val last = minOf(entry.lastDay, until.minusDays(1))
        while (day <= last) {
            result.getOrPut(day) { mutableListOf() }.add(entry)
            day = day.plusDays(1)
        }
    }
    return result
}
