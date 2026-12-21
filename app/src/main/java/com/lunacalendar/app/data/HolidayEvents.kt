package com.lunacalendar.app.data

import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.model.*
import com.lunacalendar.core.BackupCalendar
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import com.lunacalendar.core.MAX_REMINDERS
import java.time.LocalDate

internal fun AppGraph.hasHolidayReminders(preferences: Preferences, since: LocalDate = LocalDate.now().minusDays(1)): Boolean {
    val active = preferences.holidays.filter { it.visible }
    return active.any { it.hasReminders } ||
        (active.isNotEmpty() && holidayDetails.hasReminders(active.mapTo(hashSetOf()) { it.key.substringBefore('-') }, since))
}

// Keep one row per source until temporary filters are applied. For matching
// regional and national entries, the editor and scheduler use the same times.
internal fun AppGraph.holidayEvents(
    window: DateWindow,
    remindersOnly: Boolean = false,
    preferences: Preferences = settings.load(),
): List<Event> {
    val events = holidays.events(preferences.holidays, window)
    if (events.isEmpty()) return emptyList()
    val details = holidayDetails.read(window, remindersOnly)
    val defaults = events.defaultsByDate()
    return events.mapNotNull { event ->
        val id = event.holidayId
        val record = details[id]
        val inherited = defaults[id].orEmpty()
        val times = record?.reminders ?: inherited
        if (remindersOnly && times.isEmpty()) return@mapNotNull null
        event.copy(location = record?.location.orEmpty(), url = record?.url.orEmpty(),
            notes = record?.notes.orEmpty(), attachments = record?.attachments.orEmpty(),
            reminders = times, holidayDefaults = inherited.takeIf { record?.reminders != null })
    }
}

private fun List<Event>.defaultsByDate() =
    filter { it.reminders.isNotEmpty() }.groupBy { it.holidayId }.mapValues { (_, entries) ->
        entries.flatMap { it.reminders }.distinct().sorted().take(MAX_REMINDERS)
    }

// Start with the saved dates, not every year of the bundled catalog. A national
// calendar and its subdivisions can display the same personal record.
internal fun AppGraph.exportHolidayDetails(prefs: Preferences, countries: Set<String>): List<BackupCalendar> {
    val records = holidayDetails.export(countries)
    if (records.isEmpty()) return emptyList()
    val window = DateWindow(records.keys.minOf { it.day }, records.keys.maxOf { it.day }.plusDays(1))
    val selected = prefs.holidays.filter { it.key.substringBefore('-') in countries }
    val visible = holidays.events(selected, window, only = records.keys)
    val defaults = visible.defaultsByDate()
    val matching = visible.groupBy { it.holidayId }
    return records.keys.groupBy { it.country }.map { (country, ids) ->
        val color = selected.firstOrNull { it.key.substringBefore('-') == country }?.color ?: DEFAULT_HOLIDAY_COLOR
        val events = ids.map { id ->
            val details = records.getValue(id)
            val entries = matching[id].orEmpty()
            Event(calendarId = -1L, holidayKey = country, title = id.title, allDay = true, editable = false,
                start = id.day.atStartOfDay(), end = id.day.plusDays(1).atStartOfDay(),
                location = details.location, url = details.url, notes = details.notes, attachments = details.attachments,
                reminders = details.reminders ?: defaults[id].orEmpty(), holidayDefaults = details.reminders?.let { emptyList() },
                categories = entries.flatMap { it.categories }.distinct(), color = entries.firstOrNull()?.color ?: color)
        }
        BackupCalendar(holidayCountryName(country) + " holidays", color, EventStorage.PRIVATE, events, holidayCountry = country)
    }
}
