package com.lunacalendar.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class RemindersTest {
    private val utc = ZoneId.of("UTC")
    private val day = LocalDate.of(2026, 3, 7)
    private val noon = Instant.parse("2026-03-07T12:00:00Z")

    private fun event(hour: Int, vararg offsets: Int): Event {
        val start = day.atTime(hour, 0)
        return Event(title = "Event", start = start, end = start.plusHours(1), zoneId = utc.id,
            reminders = offsets.toList())
    }

    private fun millis(vararg times: String) = times.map { Instant.parse(it).toEpochMilli() }

    @Test fun `capacity applies globally to distinct future alarms independent of event order`() {
        val events = listOf(event(16, 0, 30), event(14, 0, 60), event(13, 60, 0, 10), event(12, 0), event(15))
        val expected = millis("2026-03-07T12:50:00Z", "2026-03-07T13:00:00Z", "2026-03-07T14:00:00Z")
        assertEquals(expected, nextReminders(events, noon, utc, 3))
        assertEquals(expected, nextReminders(events.reversed(), noon, utc, 3))
        assertTrue(nextReminders(events, noon, utc, 0).isEmpty())
    }

    @Test fun `series reminders follow the event zone across daylight saving and stop after the last date`() {
        val meeting = event(9, 60, 1440).copy(zoneId = "America/New_York", repeat = Repeat.DAILY, repeatUntil = day.plusDays(2))
        val now = Instant.parse("2026-03-07T13:00:00Z")
        assertEquals(millis("2026-03-08T12:00:00Z", "2026-03-08T13:00:00Z", "2026-03-09T12:00:00Z"),
            nextReminders(listOf(meeting), now, ZoneId.of("Asia/Tokyo"), 5))
    }

    @Test fun `all day reminders use the chosen wall time before and after the spring change`() {
        val trip = event(0, 0, 15, 900, -540).copy(start = day.plusDays(1).atStartOfDay(), end = day.plusDays(4).atStartOfDay(),
            allDay = true, zoneId = "Asia/Tokyo")
        val zone = ZoneId.of("America/New_York")
        assertEquals(millis("2026-03-07T14:00:00Z", "2026-03-08T04:45:00Z", "2026-03-08T05:00:00Z", "2026-03-08T13:00:00Z"),
            nextReminders(listOf(trip), noon, zone, 5))
        // Local 02:30 moves to 03:30 on the spring transition date, after 03:00.
        val gap = trip.copy(reminders = listOf(-150, -180))
        assertEquals(millis("2026-03-08T07:00:00Z", "2026-03-08T07:30:00Z"),
            nextReminders(listOf(gap), Instant.parse("2026-03-08T06:30:00Z"), zone, 2))
    }

    @Test fun `a distant first occurrence can still have the next alarm`() {
        val start = day.plusYears(10).atTime(9, 0)
        val deadline = event(9, 1440).copy(start = start, end = start.plusHours(1))
        assertEquals(millis("2036-03-06T09:00:00Z"), nextReminders(listOf(deadline), noon, utc, 1))
    }

    @Test fun `a leap day reminder survives an eight year gap across a non leap century`() {
        val start = LocalDate.of(2096, 2, 29).atTime(9, 0)
        val leapDay = event(9, 0).copy(start = start, end = start.plusHours(1), repeat = Repeat.YEARLY)
        val now = Instant.parse("2096-02-29T10:00:00Z")
        assertEquals(millis("2104-02-29T09:00:00Z"), nextReminders(listOf(leapDay), now, utc, 1))
    }

    @Test fun `a long interval includes the next occurrence after the series starts`() {
        val meeting = event(9, 30).copy(repeat = Repeat.YEARLY, repeatRule = RepeatRule(interval = 12))
        assertEquals(millis("2038-03-07T08:30:00Z"), nextReminders(listOf(meeting), noon, utc, 1))
    }

    @Test fun `duplicate series share a bounded queue across all 25 reminder offsets`() {
        val meeting = event(14).copy(repeat = Repeat.DAILY, reminders = (0..24).toList())
        val copies = (1..500).map { meeting.copy(id = it.toLong(), title = "Meeting $it") }
        val expected = (0L..655L).flatMap { date ->
            val start = day.plusDays(date).atTime(14, 0).atZone(utc)
            (24L downTo 0L).map { start.minusMinutes(it).toInstant().toEpochMilli() }
        }.take(16_384)
        assertEquals(expected, nextReminders(copies, noon, utc, 16_384))
    }
}
