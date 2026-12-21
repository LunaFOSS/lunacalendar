package com.lunacalendar.app.model

import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.MAX_REMINDERS
import com.lunacalendar.core.SeriesScope

// The confirmation UI retains only identifiers. The reviewed records never go
// into saved instance state, an intent or an export schedule.
data class StorageChange(
    val source: CalendarSource,
    val wholeCalendar: Boolean,
    val scope: SeriesScope,
    val target: EventStorage? = null,
    val destination: Long? = null,
    val count: Int? = null,
    val pausesExports: Boolean = false,
    val scheduledDestinations: Set<CalendarSource> = emptySet(),
    val plaintextDestinations: Set<CalendarSource> = emptySet(),
    val error: String? = null,
)

internal data class StorageCalendar(
    val key: CalendarSource,
    val name: String,
    val rule: CalendarRule,
    val visible: Boolean,
    val removable: Boolean,
    val maxReminders: Int = MAX_REMINDERS,
)

internal val Event.source get() = CalendarSource(importId ?: calendarId, encrypted)

internal fun CalendarState.storageCalendars(storage: EventStorage): List<StorageCalendar> {
    if (storage == EventStorage.ENCRYPTED) {
        if (!unlocked) return emptyList()
        return buildList {
            add(StorageCalendar(CalendarSource(0L, true), "Personal", CalendarRule(), true, false))
            for (calendar in encryptedCalendars) {
                add(StorageCalendar(CalendarSource(calendar.id, true), calendar.name, calendar.asRule(),
                    calendar.visible, true))
            }
        }
    }
    val entries = if (storage == EventStorage.PRIVATE) privateCalendars else calendars.takeIf { calendarAccess }.orEmpty()
    return entries.filter { it.writable }.map {
        val rule = preferences.calendarRules[it.id] ?: CalendarRule()
        val color = it.color.takeIf { base -> base != 0 }?.let { base -> base or 0xff000000.toInt() }
        StorageCalendar(CalendarSource(it.id, false), it.name, rule.copy(color = rule.color ?: color),
            it.id !in preferences.hiddenCalendars, it.imported, it.maxReminders)
    }
}

internal fun CalendarState.storageCalendar(key: CalendarSource) =
    storageCalendars(key.storage).singleOrNull { it.key == key }

internal fun CalendarState.moveDestination(change: StorageChange): StorageCalendar? {
    val target = change.target ?: return null
    if (change.wholeCalendar) return null
    val choices = storageCalendars(target)
    return if (change.destination != null) choices.find { it.key.id == change.destination }
        else choices.firstOrNull { it.visible } ?: choices.firstOrNull()
}

// Whole-calendar moves create a distinct destination, even if both stores have
// a built-in Personal collection. Never merge into an identically named calendar.
internal fun CalendarState.destinationName(change: StorageChange, name: String): String {
    val target = change.target ?: return name
    val names = storageCalendars(target).mapTo(hashSetOf()) { it.name.lowercase() }
    if (name.lowercase() !in names) return name
    var index = 2
    while (true) {
        val suffix = " ($index)"
        val candidate = name.take(120 - suffix.length) + suffix
        if (candidate.lowercase() !in names) return candidate
        index++
    }
}
