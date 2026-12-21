package com.lunacalendar.app.data

import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.app.storage.SystemCalendars
import com.lunacalendar.core.*
import com.lunacalendar.core.vault.VaultCalendar
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZoneId
import kotlinx.coroutines.*

internal data class Listing(
    val calendars: List<DeviceCalendar>,
    val accountCalendars: List<DeviceCalendar>,
    val accountsUnavailable: Boolean,
    val privateCalendars: List<DeviceCalendar>,
    val encryptedCalendars: List<VaultCalendar>,
    val encryptedCategoryCounts: Map<Long, Map<String, Int>>,
    val days: Map<LocalDate, List<Event>>,
    val failure: String?,
    val holidayCountries: Set<String>,
)

internal suspend fun AppGraph.readSchedule(request: CalendarState): Listing = withContext(Dispatchers.IO) {
    val window = request.loadedWindow
    val zone = ZoneId.systemDefault()
    var calendars = emptyList<DeviceCalendar>()
    var accounts = emptyList<DeviceCalendar>()
    var accountsUnavailable = false
    val entries = mutableListOf<Event>()
    var failure: String? = null
    if (request.calendarAccess) {
        try {
            calendars = system.calendars()
            if (calendars.none { it.writable && !it.imported }) {
                system.ensureCalendar()
                calendars = system.calendars()
            }
            ensureActive()
            val visible = calendars.map { it.id }.toSet() - request.preferences.hiddenCalendars
            if (visible.isNotEmpty()) {
                val shared = system.occurrences(window.from, window.until, zone)
                ensureActive()
                val colors = calendars.associate { it.id to (request.preferences.calendarRules[it.id]?.color ?: it.color) }
                for (entry in shared) {
                    if (entry.calendarId !in visible || !request.preferences.includes(entry)) continue
                    entries.add(entry.copy(
                        color = entry.color ?: colors[entry.calendarId]?.takeUnless { it == 0 }?.let { it or 0xff000000.toInt() },
                        reminders = request.preferences.extraReminders[entry.reminderKey] ?: entry.reminders,
                    ))
                }
            }
        } catch (_: Exception) {
            ensureActive()
            failure = "Calendar unavailable"
        }
    }
    ensureActive()
    // Query separately so a provider that rejects account reads cannot hide
    // local events. Account reminders and event metadata belong to their app.
    if (request.calendarAccess && request.preferences.showAccountCalendars) {
        try {
            accounts = system.accountCalendars()
            ensureActive()
            val visible = accounts.filterNot { it.id in request.preferences.hiddenCalendars }.associateBy { it.id }
            if (visible.isNotEmpty()) {
                val rows = system.accountOccurrences(window.from, window.until, zone, visible.keys)
                ensureActive()
                for (event in rows) {
                    val calendar = visible[event.calendarId] ?: continue
                    val color = request.preferences.calendarRules[calendar.id]?.color ?: calendar.color
                    entries.add(event.copy(color = event.color ?: color.takeUnless { it == 0 }?.let { it or 0xff000000.toInt() }))
                }
            }
        } catch (_: Exception) {
            ensureActive()
            accountsUnavailable = true
        }
    }
    ensureActive()
    var local = emptyList<DeviceCalendar>()
    try {
        local = privateCalendars.calendars()
        val colors = local.filterNot { it.id in request.preferences.hiddenCalendars }
            .associate { it.id to (request.preferences.calendarRules[it.id]?.color ?: it.color) }
        if (colors.isNotEmpty()) {
            for (event in privateCalendars.occurrences(window.from, window.until, zone)) {
                ensureActive()
                if (event.calendarId in colors && request.preferences.includes(event)) {
                    entries.add(event.copy(color = event.color ?: colors[event.calendarId]))
                }
            }
        }
    } catch (_: Exception) {
        ensureActive()
        failure = "Private calendars unavailable"
    }
    ensureActive()
    var encryptedCalendars = emptyList<VaultCalendar>()
    var categoryCounts = emptyMap<Long, Map<String, Int>>()
    if (request.unlocked) {
        encryptedCalendars = vault.calendars()
        // Include hidden entries so a category can always be turned back on.
        categoryCounts = vault.events().groupBy { it.importId ?: 0L }.mapValues { it.value.categoryCounts() }
        for (event in vault.visibleEvents()) {
            ensureActive()
            entries.addAll(event.occurrences(window, zone))
        }
    }
    ensureActive()
    var countries = emptySet<String>()
    try {
        // Hidden and removed calendars can still have saved details to export.
        countries = holidayDetails.countries()
        if (request.preferences.holidays.any { it.visible }) {
            entries += holidayEvents(window, preferences = request.preferences)
        }
    } catch (_: Exception) {
        ensureActive()
        failure = failure ?: "Holidays unavailable"
    }
    val query = request.query
    val filtered = if (query.isNullOrBlank()) entries else entries.filter { it.matches(query) }
    Listing(calendars, accounts, accountsUnavailable, local, encryptedCalendars, categoryCounts, window.byDay(filtered), failure, countries)
}

// A read-only repeat may have provider-specific exceptions. Use Android’s
// occurrence times instead of expanding the recurrence or opening the first date.
internal fun SystemCalendars.accountEditor(id: Long, instance: Event?, widgetDay: LocalDate?, begin: Long?): Editor? {
    val master = accountEvent(id) ?: return null
    val zone = if (master.allDay) ZoneOffset.UTC else ZoneId.systemDefault()
    val selected = when {
        instance != null -> instance.takeIf { it.id == id && it.calendarId == master.calendarId } ?: return null
        master.repeat == Repeat.NONE || (widgetDay == null && begin == null) -> master
        else -> {
            val day = widgetDay ?: Instant.ofEpochMilli(checkNotNull(begin)).atZone(zone).toLocalDate()
            if (day.year !in 1..9999) return null
            accountOccurrences(day, day.plusDays(1), zone, setOf(master.calendarId)).firstOrNull {
                it.id == id && (begin == null || it.start.atZone(zone).toInstant().toEpochMilli() == begin)
            } ?: return null
        }
    }
    return Editor(master.copy(start = selected.start, end = selected.end, zoneId = selected.zoneId), isAccount = true)
}
