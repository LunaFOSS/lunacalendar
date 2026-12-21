package com.lunacalendar.app.data

import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.reminderKey
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class CalendarAlarmsTest {
    private val zone = ZoneId.of("America/New_York")
    private val at = LocalDate.of(2026, 12, 14).atTime(9, 0)
    private val event = Event(1, 3, "Class", at, at.plusHours(1), reminders = listOf(15))
    private fun before(minutes: Long) = at.minusMinutes(minutes).atZone(zone).toInstant().toEpochMilli()

    @Test fun onlyFallbackEventsAreScheduledAndDefaultsDoNotChangeTheirAlarms() {
        val local = Preferences(calendarRules = mapOf(3L to CalendarRule(timedReminders = listOf(30))),
            extraReminders = mapOf(event.reminderKey to listOf(10, 60)))
        val rows = listOf(event, event.copy(id = 2), event.copy(calendarId = 4), event.copy(calendarId = 0))
        val beforeAny = planCalendarAlarms(rows, local, before(61), zone, null)
        assertEquals(CalendarAlarms(emptyList(), before(60)), beforeAny)
        val fired = planCalendarAlarms(rows, local, before(59), zone, before(60))
        assertEquals(CalendarAlarms(listOf(event), before(10)), fired)
        assertEquals(CalendarAlarms(emptyList(), null), planCalendarAlarms(rows, local, before(0), zone, null))
        assertEquals(CalendarAlarms(listOf(event), null), planCalendarAlarms(rows, local, before(0), zone, before(10)))
    }

    @Test fun allDayAlarmsStayAtNineAcrossFallBackAndRespectRescheduling() {
        val midnight = LocalDate.of(2026, 11, 1).atStartOfDay()
        val day = event.copy(start = midnight, end = midnight.plusDays(1), allDay = true, zoneId = "UTC")
        val prefs = Preferences(extraReminders = mapOf(day.reminderKey to listOf(900, -540)))
        val first = Instant.parse("2026-10-31T13:00:00Z").toEpochMilli()
        val second = Instant.parse("2026-11-01T14:00:00Z").toEpochMilli()
        assertEquals(CalendarAlarms(listOf(day), second), planCalendarAlarms(listOf(day), prefs, first, zone, first))
        assertEquals(CalendarAlarms(listOf(day), null), planCalendarAlarms(listOf(day), prefs, second, zone, second))
        val moved = day.copy(start = day.start.plusDays(1), end = day.end.plusDays(1))
        assertTrue(planCalendarAlarms(listOf(moved), prefs, first, zone, first).due.isEmpty())
    }

    @Test fun longOffsetsUseShortMergedWindowsAcrossDaylightSavingChanges() {
        val day = LocalDate.of(2026, 3, 7)
        val now = day.atTime(23, 30).atZone(zone).toInstant().toEpochMilli()
        val windows = reminderWindows(setOf(0, 15, 30, 60, 365 * 1440), now, zone, null)
        assertEquals(listOf(
            DateWindow(day, day.plusDays(5)),
            DateWindow(day.plusDays(365), day.plusDays(369)),
        ), windows)
        val twoDaysBeforeNine = Instant.parse("2026-03-06T13:00:00Z").toEpochMilli()
        val sameDay = reminderWindows(setOf(-540), twoDaysBeforeNine, zone, null)
        assertTrue(LocalDate.of(2026, 3, 8) in sameDay.single())
        val dense = reminderWindows((0..365).map { it * 1440 }.toSet(), now, zone, now - 60_000L)
        assertTrue(dense.all { it.until <= it.from.plusDays(14) })
        assertTrue((0L..365L).all { delta -> dense.any { day.plusDays(delta) in it } })
    }

    @Test fun fallbackSnapshotsAndCategoryExclusionsApplyToEachOf25Offsets() {
        val row = event.copy(categories = listOf("Class"))
        val offsets = (0..23).toList() + 365 * 1440
        val preferences = Preferences(extraReminders = mapOf(row.reminderKey to offsets),
            hiddenCalendars = setOf(row.calendarId))
        val times = offsets.map { before(0) - it * 60_000L }.sorted()
        for ((index, time) in times.withIndex()) {
            val fired = planCalendarAlarms(listOf(row, row), preferences, time, zone, time)
            assertEquals(CalendarAlarms(listOf(row), times.getOrNull(index + 1)), fired)
        }
        val filtered = preferences.copy(calendarRules = mapOf(row.calendarId to
            CalendarRule(hiddenCategories = setOf("Class"))))
        val now = times.first()
        assertEquals(CalendarAlarms(emptyList(), null), planCalendarAlarms(listOf(row), filtered, now, zone, now))
        assertEquals(times[1], planCalendarAlarms(listOf(row.copy(categories = listOf("Class", "Public"))),
            filtered, now, zone, now).next)
    }
}
