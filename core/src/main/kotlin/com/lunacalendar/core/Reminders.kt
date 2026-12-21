package com.lunacalendar.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TreeSet

// Series with different titles or owners can still have identical trigger instants.
private data class AlarmSeries(
    val start: LocalDateTime, val zone: ZoneId, val allDay: Boolean, val repeat: Repeat,
    val rule: RepeatRule, val until: LocalDate?, val offsets: List<Int>, val excluded: List<LocalDate>,
)

// Timed leads measure elapsed minutes. All-day leads name a local clock time relative
// to midnight, so resolve the zone only after moving to that day and time.
fun Event.reminderInstants(zone: ZoneId, offsets: List<Int> = reminders): LongArray {
    val times = if (allDay) {
        val midnight = firstDay.atStartOfDay()
        LongArray(offsets.size) { midnight.minusMinutes(offsets[it].toLong()).atZone(zone).toInstant().toEpochMilli() }
    } else {
        val instant = start.atZone(zone).toInstant().toEpochMilli()
        LongArray(offsets.size) { instant - offsets[it] * 60_000L }
    }
    // Local times in a spring gap move forward and can cross a later reminder.
    times.sort()
    return times
}

// Only the trigger instant crosses the vault boundary. Equal alarms share a notification.
fun nextReminders(events: List<Event>, now: Instant, zone: ZoneId, limit: Int): List<Long> {
    if (limit <= 0) return emptyList()
    val after = now.toEpochMilli()
    val times = TreeSet<Long>()
    val series = mutableSetOf<AlarmSeries>()
    for (event in events) {
        if (event.reminders.isEmpty()) continue
        val localZone = if (event.allDay) zone else ZoneId.of(event.zoneId)
        if (event.repeat != Repeat.NONE && !series.add(AlarmSeries(event.start, localZone,
                event.allDay, event.repeat, event.repeatRule, event.repeatUntil, event.reminders.sorted(),
                event.excludedDates))) continue
        val start = now.atZone(localZone).toLocalDate()
        // Scale the horizon with the interval, keeping the number of recurrence steps bounded.
        // Eight yearly steps cover leap days across a non-leap century.
        val years = 8L * event.repeatRule.interval
        val window = DateWindow(start, maxOf(start, event.firstDay).plusYears(years).plusDays(1))
        for (entry in event.occurrences(window, localZone)) {
            val alarms = entry.reminderInstants(localZone)
            if (times.size == limit && alarms.first() >= times.last()) break
            for (alarm in alarms) {
                if (times.size == limit && alarm >= times.last()) break
                if (alarm > after) {
                    times.add(alarm)
                    if (times.size > limit) times.pollLast()
                }
            }
        }
    }
    return times.toList()
}
