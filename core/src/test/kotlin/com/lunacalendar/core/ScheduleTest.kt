package com.lunacalendar.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ScheduleTest {
    private val utc = ZoneId.of("UTC")
    private val newYork = ZoneId.of("America/New_York")
    private val march = LocalDate.of(2026, 3, 7)

    @Test fun `month covers whole weeks across a year boundary`() {
        val january = LocalDate.of(2023, 1, 18)
        val monday = january.monthGrid(DayOfWeek.MONDAY)
        assertEquals(LocalDate.of(2022, 12, 26), monday.from)
        assertEquals(LocalDate.of(2023, 2, 5), monday.days().last())
        assertEquals(42, monday.days().count())
        val sunday = january.monthGrid(DayOfWeek.SUNDAY)
        assertEquals(LocalDate.of(2023, 1, 1), sunday.from)
        assertEquals(35, sunday.days().count())
        assertFalse(sunday.until in sunday)
    }

    @Test fun `day lists mix sources and clip midnight endpoints without dropping overlapping events`() {
        val second = march.plusDays(1)
        val window = DateWindow(march, second.plusDays(1))
        val encrypted = Event(id = 1, title = "Late", start = march.atTime(22, 0), end = second.atStartOfDay())
        val shared = Event(id = 1, calendarId = 7, title = "Travel", allDay = true,
            start = march.minusDays(1).atStartOfDay(), end = window.until.plusDays(1).atStartOfDay())
        val overnight = encrypted.copy(id = 2, start = march.atTime(23, 30), end = second.atTime(1, 0))
        val earlier = encrypted.copy(id = 3, start = march.minusDays(1).atTime(19, 0), end = march.atStartOfDay())
        val days = window.byDay(listOf(overnight, earlier, encrypted, shared))
        assertEquals(listOf(march, second), days.keys.toList())
        assertEquals(listOf(shared, encrypted, overnight), days[march])
        assertEquals(listOf(shared, overnight), days[second])
    }

    @Test fun `timed events cross the date line but all day events keep the specified dates`() {
        val hawaii = ZoneId.of("Pacific/Honolulu")
        val day = LocalDate.of(2026, 1, 2)
        val timed = Event(title = "Call", zoneId = "Pacific/Kiritimati",
            start = day.atTime(0, 30), end = day.atTime(1, 0))
        val allDay = timed.copy(allDay = true, start = day.atStartOfDay(), end = day.plusDays(1).atStartOfDay())
        val previous = DateWindow(day.minusDays(1), day)
        val current = DateWindow(day, day.plusDays(1))
        assertEquals(day.minusDays(1), timed.displayDate(hawaii))
        assertEquals(day.minusDays(1).atTime(0, 30), timed.occurrences(previous, hawaii).single().start)
        assertTrue(timed.occurrences(current, hawaii).none())
        assertEquals(day, allDay.displayDate(hawaii))
        assertEquals(allDay, allDay.occurrences(current, hawaii).single())
        assertTrue(allDay.occurrences(previous, hawaii).none())
    }

    @Test fun `daily series keeps elapsed duration across a spring gap and skips nonexistent starts`() {
        val window = DateWindow(march, march.plusWeeks(1))
        val series = Event(title = "Shift", zoneId = newYork.id, start = march.atTime(1, 30),
            end = march.atTime(2, 30), repeat = Repeat.DAILY, repeatUntil = march.plusDays(2))
        val occurrences = series.occurrences(window, newYork).toList()
        assertEquals(3, occurrences.size)
        assertEquals(march.plusDays(1).atTime(1, 30), occurrences[1].start)
        assertEquals(march.plusDays(1).atTime(3, 30), occurrences[1].end)
        val later = series.copy(start = march.atTime(2, 30), end = march.atTime(3, 30))
        assertEquals(listOf(march.atTime(7, 30), march.plusDays(2).atTime(6, 30)),
            later.occurrences(window, utc).map { it.start }.toList())
    }

    @Test fun `a weekly occurrence may start before the window and finish after the final repeat date`() {
        val earlier = march.minusWeeks(300)
        val series = Event(title = "Trip", allDay = true, start = earlier.atStartOfDay(),
            end = earlier.plusDays(3).atStartOfDay(), repeat = Repeat.WEEKLY, repeatUntil = march)
        val window = DateWindow(march.plusDays(1), march.plusWeeks(2))
        val last = series.occurrences(window, newYork).single()
        assertEquals(march, last.firstDay)
        assertEquals(march.plusDays(2), last.lastDay)
    }

    @Test fun `monthly and leap day series skip missing dates instead of shifting subsequent starts`() {
        val jan = LocalDate.of(2024, 1, 31)
        val monthly = Event(title = "Closing", zoneId = utc.id, start = jan.atTime(9, 0),
            end = jan.atTime(10, 0), repeat = Repeat.MONTHLY)
        assertEquals(listOf(1, 3, 5, 7), monthly.occurrences(DateWindow(jan, jan.plusMonths(7)), utc)
            .map { it.start.monthValue }.toList())
        val leap = LocalDate.of(2024, 2, 29)
        val yearly = monthly.copy(start = leap.atTime(9, 0), end = leap.atTime(10, 0), repeat = Repeat.YEARLY)
        val century = DateWindow(LocalDate.of(2095, 1, 1), LocalDate.of(2105, 1, 1))
        assertEquals(listOf(2096, 2104), yearly.occurrences(century, utc).map { it.start.year }.toList())
    }
}
