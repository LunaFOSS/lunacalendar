package com.lunacalendar.core

import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

enum class SeriesScope { THIS, FUTURE, PAST, ALL }

private val lastDate = LocalDate.of(9999, 12, 31)

// Project the selected start in the series' own zone, keeping the master duration across DST.
fun Event.atSeriesDate(date: LocalDate): Event {
    if (date == firstDay) return this
    val local = date.atTime(start.toLocalTime())
    val finish = if (allDay) local.plus(Duration.between(start, end)) else {
        val zone = ZoneId.of(zoneId)
        local.atZone(zone).plus(Duration.between(start.atZone(zone), end.atZone(zone))).toLocalDateTime()
    }
    return copy(start = local, end = finish)
}

// Moving one weekday in a multi-day rule leaves the other weekdays in their own slots.
// Moving a monthly start follows its new position in the month, including last weekdays.
private fun Event.shiftDate(day: LocalDate, selected: LocalDate, previous: Repeat): LocalDate? {
    if (day == selected) return firstDay
    if (repeat == previous) when (repeat) {
        Repeat.WEEKLY -> if (repeatRule.weekdays and day.dayOfWeek.dayBit != 0 && day.dayOfWeek != selected.dayOfWeek) {
            return day.plusWeeks(ChronoUnit.WEEKS.between(selected, firstDay))
        }
        Repeat.MONTHLY -> {
            val shift = ChronoUnit.MONTHS.between(YearMonth.from(selected), YearMonth.from(firstDay))
            val month = YearMonth.from(day).plusMonths(shift)
            val ordinal = repeatRule.monthOrdinal
            if (ordinal == 0) return if (month.isValidDay(firstDay.dayOfMonth)) month.atDay(firstDay.dayOfMonth) else null
            val candidate = month.atDay(1).with(TemporalAdjusters.dayOfWeekInMonth(ordinal, firstDay.dayOfWeek))
            return candidate.takeIf { YearMonth.from(it) == month }
        }
        Repeat.YEARLY -> {
            val year = day.year + firstDay.year - selected.year
            return firstDay.withYear(year).takeIf { it.dayOfMonth == firstDay.dayOfMonth }
        }
        else -> Unit
    }
    return day.plusDays(ChronoUnit.DAYS.between(selected, firstDay))
}

/**
 * Null edits delete the selected range. The first result keeps the master ID. Single edits
 * create exceptions, and range edits separate the two sides into independent rules.
 */
fun Event.changeSeries(selected: LocalDate, edit: Event?, scope: SeriesScope): List<Event> {
    require(editable && repeat != Repeat.NONE && validRepeat())
    require(selected !in excludedDates && ruleDates(selected, selected).any())
    if (edit != null) {
        require(edit.id == id && edit.calendarId == calendarId && edit.importId == importId)
        require(edit.validRepeat() && edit.end > edit.start)
    }
    val excluded = excludedDates.toSet()
    fun hasStartBefore(cut: LocalDate) = firstDay < cut &&
        ruleDates(firstDay, cut.minusDays(1)).any { it !in excluded }

    fun prefix(cut: LocalDate): Event? {
        if (!hasStartBefore(cut)) return null
        return copy(repeatUntil = cut.minusDays(1), repeatRule = repeatRule.copy(count = null),
            excludedDates = excludedDates.filter { it < cut })
    }

    fun suffix(cut: LocalDate): Event? {
        val count = repeatRule.count
        // Find the actual next start, even for fifth weekdays, leap days and alternate weeks.
        val (index, first) = ruleDates(if (count == null) cut else firstDay, lastDate)
            .withIndex().firstOrNull { it.value >= cut && it.value !in excluded } ?: return null
        return atSeriesDate(first).copy(repeatRule = repeatRule.copy(count = count?.minus(index)),
            excludedDates = excludedDates.filter { it >= first })
    }

    fun edited(base: Event, throughSelected: Boolean = false): Event? {
        val draft = edit ?: return null
        if (draft.repeat == Repeat.NONE) return draft.copy(excludedDates = emptyList())
        // Accommodate a move to the 31st or a leap day when the original first period
        // has no such date. The selected occurrence always supplies a valid fallback.
        val firstMatch = if (draft.repeat == repeat && repeat in listOf(Repeat.MONTHLY, Repeat.YEARLY)) {
            val unit = if (repeat == Repeat.MONTHLY) ChronoUnit.MONTHS else ChronoUnit.YEARS
            generateSequence(base.firstDay) { it.plus(repeatRule.interval.toLong(), unit) }
                .takeWhile { it < selected }.mapNotNull { draft.shiftDate(it, selected, repeat) }.firstOrNull()
                ?: draft.firstDay
        } else draft.shiftDate(base.firstDay, selected, repeat) ?: draft.firstDay
        var first = firstMatch
        val weekdays = draft.repeatRule.weekdays
        if (weekdays != 0) {
            while (weekdays and first.dayOfWeek.dayBit == 0) first = first.plusDays(1)
        }
        val anchored = draft.atSeriesDate(first)
        val count = if (draft.repeatRule.count == repeatRule.count) base.repeatRule.count else draft.repeatRule.count
        val end = if (throughSelected) minOf(draft.firstDay, draft.repeatUntil ?: draft.firstDay)
            else draft.repeatUntil
        return anchored.copy(
            repeatRule = draft.repeatRule.copy(count = count.takeIf { end == null }),
            repeatUntil = end,
            excludedDates = base.excludedDates.mapNotNull { draft.shiftDate(it, selected, repeat) }
                .filter { it >= first && (end == null || it <= end) }.distinct().sorted(),
        )
    }

    val records = when (scope) {
        SeriesScope.ALL -> listOfNotNull(edited(this))
        SeriesScope.THIS -> {
            val another = hasStartBefore(selected) ||
                ruleDates(selected.plusDays(1), lastDate).any { it !in excluded }
            val remaining = if (another) copy(excludedDates = (excludedDates + selected).sorted()) else null
            val single = edit?.copy(repeat = Repeat.NONE, repeatRule = RepeatRule(), repeatUntil = null,
                excludedDates = emptyList())
            listOfNotNull(remaining, single)
        }
        SeriesScope.PAST -> {
            val cut = selected.plusDays(1)
            listOfNotNull(if (edit == null) null else edited(checkNotNull(prefix(cut)), throughSelected = true),
                suffix(cut))
        }
        SeriesScope.FUTURE -> listOfNotNull(prefix(selected),
            if (edit == null) null else edited(checkNotNull(suffix(selected))))
    }
    return records.mapIndexed { index, record ->
        require(record.validRepeat() && record.end > record.start)
        record.copy(id = if (index == 0) id else 0)
    }
}
