package com.lunacalendar.app.ui

import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class MonthBarsTest {
    private val sunday = LocalDate.of(2026, 12, 6)
    private val window = DateWindow(sunday, sunday.plusWeeks(1))
    private val week = window.days().toList()

    private fun event(id: Long, first: Int, last: Int) = Event(id, 5, "Test",
        week.first().plusDays(first.toLong()).atStartOfDay(),
        week.first().plusDays(last + 1L).atStartOfDay(), allDay = true)

    @Test fun clipsAtWeekBoundariesAndReusesFreeLanes() {
        val before = event(1, -2, 2)
        val after = event(2, 4, 8)
        val across = event(3, 2, 4)
        val schedule = window.byDay(listOf(after, across, before))
        val bars = weekBars(week, schedule).associateBy { it.event }
        assertEquals(0..2, bars.getValue(before).days)
        assertEquals(4..6, bars.getValue(after).days)
        assertEquals(bars.getValue(before).lane, bars.getValue(after).lane)
        assertNotEquals(bars.getValue(before).lane, bars.getValue(across).lane)
    }

    @Test fun separateOccurrencesAndEncryptedIdsNeverCollapseIntoOneBar() {
        val monday = event(4, 1, 1)
        val tuesday = event(4, 2, 2)
        val encrypted = monday.copy(calendarId = 0)
        val bars = weekBars(week, window.byDay(listOf(monday, tuesday, encrypted)))
        assertEquals(3, bars.size)
        assertEquals(setOf(0, 1), bars.filter { 1 in it.days }.map { it.lane }.toSet())
        assertEquals(0, bars.single { 2 in it.days }.lane)
    }
}
