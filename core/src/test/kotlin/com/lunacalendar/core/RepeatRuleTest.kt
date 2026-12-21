package com.lunacalendar.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class RepeatRuleTest {
    private val zone = ZoneId.of("America/New_York")
    private val monday = LocalDate.of(2026, 3, 2)
    private fun meeting(date: LocalDate = monday) = Event(title = "Meeting", start = date.atTime(9, 0),
        end = date.atTime(10, 0), zoneId = zone.id)

    private fun Event.days(from: LocalDate = firstDay, until: LocalDate = firstDay.plusYears(1)) =
        occurrences(DateWindow(from, until), zone).map { it.firstDay }.toList()

    @Test fun selectedWeekdaysAreAnchoredToTheChosenWeekAndCountFromTheStart() {
        val sunday = monday.minusDays(1)
        val event = meeting(sunday)
        val suFirst = event.withRecurrence("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,SU;WKST=SU;COUNT=5")
        assertEquals(listOf(0L, 1L, 14L, 15L, 28L).map(sunday::plusDays), suFirst.days())
        assertEquals(listOf(15L, 28L).map(sunday::plusDays), suFirst.days(sunday.plusDays(15)))
        assertTrue(suFirst.days(sunday.plusDays(29)).isEmpty())
        val moFirst = suFirst.copy(repeatRule = suFirst.repeatRule.copy(weekStart = DayOfWeek.MONDAY.value))
        assertEquals(listOf(0L, 8L, 14L, 22L, 28L).map(sunday::plusDays), moFirst.days())
        assertEquals(moFirst, event.withRecurrence(moFirst.recurrenceText()))
    }

    @Test fun nthWeekdaysSkipMissingDatesAndLastWeekdaysFollowEachMonth() {
        val last = meeting(monday.plusWeeks(4)).withRecurrence("FREQ=MONTHLY;BYDAY=-1MO;COUNT=4")
        assertEquals(listOf("2026-03-30", "2026-04-27", "2026-05-25", "2026-06-29").map(LocalDate::parse), last.days())
        val fifth = meeting(last.firstDay).withRecurrence("FREQ=MONTHLY;BYDAY=5MO;COUNT=3")
        assertEquals(listOf("2026-03-30", "2026-06-29", "2026-08-31").map(LocalDate::parse), fifth.days())
        val second = meeting(monday.plusWeeks(1)).withRecurrence("FREQ=MONTHLY;INTERVAL=3;BYDAY=2MO")
        assertEquals(listOf("2026-03-09", "2026-06-08", "2026-09-14", "2026-12-14").map(LocalDate::parse),
            second.days(until = LocalDate.of(2027, 1, 1)))
    }

    @Test fun intervalsSeekToWindowsFarFromTheFirstDateWithoutChangingTheCadence() {
        val event = meeting().withRecurrence("FREQ=DAILY;INTERVAL=5")
        val end = monday.plusDays(10011)
        assertEquals(listOf(monday.plusDays(10005), monday.plusDays(10010)), event.days(monday.plusDays(10001), end))
        val yearly = meeting(LocalDate.of(2024, 2, 29)).withRecurrence("FREQ=YEARLY;INTERVAL=2")
        assertEquals(listOf(2096, 2104), yearly.days(LocalDate.of(2094, 1, 1), LocalDate.of(2105, 1, 1)).map { it.year })
    }

    @Test fun savingAndImportingKeepCountAndUntilMutuallyExclusive() {
        val event = meeting()
        for (rule in listOf("FREQ=WEEKLY;INTERVAL=3;BYDAY=MO,WE,FR;COUNT=40", "FREQ=MONTHLY;BYDAY=1MO;COUNT=5")) {
            val series = event.withRecurrence(rule)
            assertEquals(series, Json.decodeFromString(Event.serializer(), Json.encodeToString(Event.serializer(), series)))
            assertEquals(series, event.withRecurrence(series.recurrenceText()))
            val file = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:Meeting\nDTSTART;TZID=America/New_York:20260302T090000\n" +
                "DURATION:PT1H\nRRULE:$rule\nEND:VEVENT\nEND:VCALENDAR"
            assertEquals(series.copy(calendarId = -1), readICalendar(file.byteInputStream()).events.single())
            assertFalse(series.copy(repeatUntil = monday.plusMonths(1)).validRepeat())
        }
        val until = event.copy(repeat = Repeat.DAILY, repeatRule = RepeatRule(interval = 4), repeatUntil = monday.plusDays(8))
        assertEquals(until, event.withRecurrence(until.recurrenceText()))
        assertEquals(listOf(0L, 4L, 8L).map(monday::plusDays), until.days())
    }

    @Test fun nextRemindersUseTheSourceZoneAndSkipNonexistentStartsWithoutConsumingCount() {
        val first = monday.minusDays(1)
        val event = meeting(first).copy(start = first.atTime(2, 30), end = first.atTime(3, 30),
            reminders = listOf(30)).withRecurrence("FREQ=WEEKLY;BYDAY=SU;COUNT=2")
        val alarms = nextReminders(listOf(event), first.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC, 10)
        assertEquals(listOf(first.atTime(7, 0), first.plusWeeks(2).atTime(6, 0)).map {
            it.toInstant(ZoneOffset.UTC).toEpochMilli()
        }, alarms)
    }
}
