package com.lunacalendar.core

import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class SeriesEditTest {
    private val start = LocalDate.of(2026, 3, 2)
    private val zone = ZoneId.of("America/New_York")
    private val week = Event(id = 5, calendarId = 7, title = "Class", zoneId = zone.id,
        start = start.atTime(9, 0), end = start.atTime(10, 0), reminders = listOf(30))
        .withRecurrence("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE;COUNT=6")
    private val days = listOf(0L, 2L, 14L, 16L, 28L, 30L).map(start::plusDays)
    private val selected = days[2]
    private val edit = week.atSeriesDate(selected).copy(title = "Updated")

    private fun List<Event>.instances() =
        flatMap { it.occurrences(DateWindow(start.minusYears(1), start.plusYears(10)), zone).toList() }.sortedBy { it.start }

    @Test fun editsUseTheSelectedOccurrenceOnBothSidesOfADaylightChange() {
        for (scope in SeriesScope.entries) {
            val records = week.changeSeries(selected, edit, scope)
            assertEquals(week.id, records.first().id)
            if (records.size == 2) assertEquals(0L, records.last().id)
            val events = records.instances()
            assertEquals(days, events.map { it.firstDay })
            assertTrue(events.all { it.start.hour == 9 && it.end.hour == 10 })
            val changed = when (scope) {
                SeriesScope.ALL -> days
                SeriesScope.THIS -> listOf(selected)
                SeriesScope.PAST -> days.take(3)
                SeriesScope.FUTURE -> days.drop(2)
            }
            assertEquals(changed, events.filter { it.title == edit.title }.map { it.firstDay })
        }
    }

    @Test fun deletesIncludeTheSelectedDateWithNoPhantomRecordsAtTheEdges() {
        for (date in days) {
            for (scope in SeriesScope.entries) {
                val records = week.changeSeries(date, null, scope)
                val kept = when (scope) {
                    SeriesScope.ALL -> emptyList()
                    SeriesScope.THIS -> days - date
                    SeriesScope.PAST -> days.filter { it > date }
                    SeriesScope.FUTURE -> days.filter { it < date }
                }
                assertEquals(kept.isEmpty(), records.isEmpty())
                assertEquals(kept, records.instances().map { it.firstDay })
            }
        }
    }

    @Test fun exclusionsConsumeCountAndSurviveFurtherChanges() {
        val series = week.copy(excludedDates = listOf(days.first(), days[3], days.last()))
        val changed = series.changeSeries(selected, edit, SeriesScope.FUTURE)
        assertEquals(listOf(days[1], selected, days[4]), changed.instances().map { it.firstDay })
        val tail = series.changeSeries(selected, null, SeriesScope.PAST).single()
        assertEquals(2, tail.repeatRule.count)
        assertEquals(listOf(days[4]), listOf(tail).instances().map { it.firstDay })
        assertTrue(tail.changeSeries(days[4], null, SeriesScope.THIS).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { series.changeSeries(days[3], null, SeriesScope.PAST) }
        assertThrows(IllegalArgumentException::class.java) { series.changeSeries(days[4].plusDays(1), null, SeriesScope.THIS) }
    }

    @Test fun skippedAndMovedStartsAreNotScheduledOrDuplicated() {
        val moved = edit.copy(start = selected.atTime(13, 0), end = selected.atTime(14, 0))
        val changed = week.changeSeries(selected, moved, SeriesScope.THIS)
        val now = selected.atStartOfDay(zone).toInstant()
        val original = edit.reminderInstants(zone).single()
        val updated = moved.reminderInstants(zone).single()
        assertEquals(updated, nextReminders(changed, now, zone, 5).first())
        // Another event with the same time but different exclusions still needs its own slot.
        assertEquals(listOf(original, updated), nextReminders(changed + week, now, zone, 2))
        val output = ByteArrayOutputStream()
        writeICalendar(output, "Calendar", changed)
        assertTrue("EXDATE;TZID=America/New_York:20260316T090000" in output.toString("UTF-8"))
        val imported = readICalendar(output.toByteArray().inputStream()).events
        assertEquals(changed.instances().map { it.start }, imported.instances().map { it.start })
    }

    @Test fun ordinalMonthlyAndLeapYearsFindRealNextStart() {
        for (day in listOf(LocalDate.of(2024, 2, 29), LocalDate.of(2026, 3, 31))) {
            val rule = if (day.monthValue == 2) "YEARLY" else "MONTHLY;BYDAY=5TU"
            val event = week.copy(start = day.atStartOfDay(), end = day.plusDays(2).atStartOfDay(), allDay = true)
                .withRecurrence("FREQ=$rule;COUNT=3")
            val next = event.changeSeries(day, null, SeriesScope.PAST).single()
            val expected = if (day.monthValue == 2) LocalDate.of(2028, 2, 29) else LocalDate.of(2026, 6, 30)
            assertEquals(expected, next.firstDay)
            assertEquals(expected.plusDays(2).atStartOfDay(), next.end)
            assertEquals(2, next.repeatRule.count)
        }
    }

    @Test fun endlessRangeEditsStayBoundedAtTheCut() {
        val event = week.withRecurrence("FREQ=DAILY")
        val changed = event.changeSeries(selected, event.atSeriesDate(selected).copy(title = "Past"), SeriesScope.PAST)
        assertEquals(selected, changed.first().repeatUntil)
        assertEquals(selected.plusDays(1), changed.last().firstDay)
        assertNull(changed.last().repeatUntil)
        val one = event.changeSeries(selected, edit, SeriesScope.THIS)
        assertEquals(Repeat.NONE, one.last().repeat)
        assertEquals(listOf(selected), one.first().excludedDates)
    }

    @Test fun movingAWednesdayToThursdayPreservesMondayStartsAndEarlierExclusions() {
        val original = week.copy(excludedDates = listOf(days[1]))
        val thursday = original.atSeriesDate(days[3].plusDays(1)).copy(
            repeatRule = original.repeatRule.copy(weekdays = 9))
        val result = original.changeSeries(days[3], thursday, SeriesScope.ALL)
        assertEquals(listOf(0L, 14L, 17L, 28L, 31L).map(start::plusDays),
            result.instances().map { it.firstDay })
        assertEquals(listOf(start.plusDays(3)), result.single().excludedDates)
    }

    @Test fun reschedulingLastMondayToLastFridayUsesTheRightWeekInEachMonth() {
        val march = LocalDate.of(2026, 3, 30)
        val june = LocalDate.of(2026, 6, 29)
        val original = week.atSeriesDate(march).withRecurrence("FREQ=MONTHLY;BYDAY=-1MO;COUNT=6")
        val friday = original.atSeriesDate(june.minusDays(3))
        val saved = original.changeSeries(june, friday, SeriesScope.PAST)
        val starts = saved.instances().map { it.firstDay }
        assertEquals(listOf("2026-03-27", "2026-04-24", "2026-05-29", "2026-06-26", "2026-07-27", "2026-08-31"),
            starts.map { it.toString() })
    }
}
