package com.lunacalendar.core

import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

data class DateWindow(val from: LocalDate, val until: LocalDate) {
    init { require(until > from) }

    operator fun contains(day: LocalDate) = day >= from && day < until

    fun days() = generateSequence(from) { it.plusDays(1) }.takeWhile { it < until }

    fun byDay(events: List<Event>): Map<LocalDate, List<Event>> {
        val days = sortedMapOf<LocalDate, MutableList<Event>>()
        for (event in events.sortedWith(eventOrder)) {
            var day = maxOf(from, event.firstDay)
            val last = minOf(event.lastDay, until.minusDays(1))
            while (day <= last) {
                days.getOrPut(day) { mutableListOf() }.add(event)
                day = day.plusDays(1)
            }
        }
        return days
    }
}

private val eventOrder = compareByDescending<Event> { it.allDay }
    .thenBy { it.start }.thenBy { it.end }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }

fun LocalDate.weekStart(first: DayOfWeek): LocalDate = with(TemporalAdjusters.previousOrSame(first))

fun LocalDate.monthGrid(first: DayOfWeek): DateWindow {
    val start = withDayOfMonth(1).weekStart(first)
    val lastWeek = withDayOfMonth(lengthOfMonth()).weekStart(first)
    return DateWindow(start, lastWeek.plusWeeks(1))
}

fun Event.matches(query: String): Boolean = title.contains(query, true) ||
    location.contains(query, true) || notes.contains(query, true)

private fun Event.repeatDates(earliest: LocalDate, latest: LocalDate): Sequence<LocalDate> = sequence {
    val rule = repeatRule
    val unit = when (repeat) {
        Repeat.NONE, Repeat.CUSTOM -> {
            yield(firstDay)
            return@sequence
        }
        Repeat.DAILY -> ChronoUnit.DAYS
        Repeat.WEEKLY -> ChronoUnit.WEEKS
        Repeat.MONTHLY -> ChronoUnit.MONTHS
        Repeat.YEARLY -> ChronoUnit.YEARS
    }
    val anchor = when (repeat) {
        Repeat.WEEKLY -> firstDay.weekStart(DayOfWeek.of(rule.weekStart))
        Repeat.MONTHLY -> firstDay.withDayOfMonth(1)
        else -> firstDay
    }
    val weekdays = if (rule.weekdays == 0) firstDay.dayOfWeek.dayBit else rule.weekdays
    val ordinal = if (rule.monthOrdinal == 0) null
        else TemporalAdjusters.dayOfWeekInMonth(rule.monthOrdinal, firstDay.dayOfWeek)
    // Counted rules must include earlier valid starts in their total. Other rules can seek directly.
    var index = if (rule.count == null) unit.between(anchor, earliest).coerceAtLeast(0) / rule.interval else 0L
    while (true) {
        val period = anchor.plus(index++ * rule.interval, unit)
        if (period > latest) break
        when (repeat) {
            Repeat.WEEKLY -> for (offset in 0L..6L) {
                val date = period.plusDays(offset)
                if (date >= firstDay && date <= latest && weekdays and date.dayOfWeek.dayBit != 0) yield(date)
            }
            Repeat.MONTHLY -> {
                // Missing month days and fifth weekdays are skipped rather than clamped.
                val date = if (ordinal == null) period.plusDays(firstDay.dayOfMonth - 1L) else period.with(ordinal)
                if (date.month == period.month && date >= firstDay && date <= latest) yield(date)
            }
            Repeat.YEARLY -> if (period.dayOfMonth == firstDay.dayOfMonth) yield(period)
            else -> yield(period)
        }
    }
}

// COUNT includes excluded dates. Nonexistent wall times, on the other hand, do not count.
internal fun Event.ruleDates(earliest: LocalDate, latest: LocalDate): Sequence<LocalDate> = sequence {
    val rules = if (allDay || repeat == Repeat.NONE) null else ZoneId.of(zoneId).rules
    var remaining = repeatRule.count ?: Int.MAX_VALUE
    for (date in repeatDates(earliest, minOf(latest, repeatUntil ?: LocalDate.MAX))) {
        if (remaining == 0) break
        if (rules != null && rules.getValidOffsets(date.atTime(start.toLocalTime())).isEmpty()) continue
        remaining--
        if (date >= earliest) yield(date)
    }
}

// Keep wall-clock starts in the original zone and timed durations in elapsed time.
fun Event.occurrences(window: DateWindow, zone: ZoneId): Sequence<Event> = sequence {
    val source = if (allDay) zone else ZoneId.of(zoneId)
    val duration = Duration.between(start.atZone(source), end.atZone(source))
    val span = ChronoUnit.DAYS.between(firstDay, end.toLocalDate())
    val excluded = excludedDates.toSet()
    for (date in ruleDates(window.from.minusDays(span + 2), window.until.plusDays(2))) {
        if (date in excluded) continue
        val local = date.atTime(start.toLocalTime())
        val occurrence = if (allDay) {
            copy(start = local, end = date.plusDays(span).atStartOfDay())
        } else {
            val time = local.atZone(source).withZoneSameInstant(zone)
            copy(start = time.toLocalDateTime(), end = time.plus(duration).toLocalDateTime(), zoneId = zone.id)
        }
        if (occurrence.firstDay < window.until && occurrence.lastDay >= window.from) yield(occurrence)
    }
}

fun Event.displayDate(zone: ZoneId): LocalDate = if (allDay) firstDay else
    start.atZone(ZoneId.of(zoneId)).withZoneSameInstant(zone).toLocalDate()

fun newEvent(day: LocalDate, now: java.time.LocalDateTime, calendarId: Long): Event {
    val hour = if (day == now.toLocalDate()) (now.hour + 1).coerceAtMost(23) else 9
    val time = day.atTime(hour, 0)
    return Event(calendarId = calendarId, title = "", start = time, end = time.plusHours(1))
}
