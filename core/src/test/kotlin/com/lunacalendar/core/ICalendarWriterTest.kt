package com.lunacalendar.core

import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ICalendarWriterTest {
    private val start = LocalDateTime.of(2027, 3, 8, 9, 30)
    private val event = Event(id = 5821, calendarId = 38, title = "Café, science; 🦉".repeat(15),
        start = start, end = start.plusHours(1), zoneId = "America/New_York",
        location = "Hall \\ A", notes = "Line 1\nBEGIN:VEVENT\nNext: café",
        categories = listOf("One, two", "Three; four", "Escape\\", "日本語"),
        url = "https://example.org/events?day=2&speaker=1,3#room",
        reminders = listOf(0, 30, 10_080), color = 0xffabcdef.toInt(),
        repeat = Repeat.WEEKLY, repeatUntil = start.toLocalDate().plusMonths(6),
        repeatRule = RepeatRule(interval = 2, weekdays = 5, weekStart = 7))
    private val color = 0xff11ccdd.toInt()
    private val name = "Classes, workshops & café"

    private fun encode(events: List<Event>): ByteArray = ByteArrayOutputStream().also {
        writeICalendar(it, name, events, color)
    }.toByteArray()

    @Test fun multiEventCalendarRoundTripsZonesRulesAndAlarmsWithoutFilesOrPrivateIds() {
        val file = Attachment("private-id", "private-name", "application/octet-stream", 0L, "private-key")
        val day = start.toLocalDate().atStartOfDay()
        val allDay = Event(id = 71, title = "Travel", start = day, end = day.plusDays(2),
            zoneId = "UTC", allDay = true, reminders = listOf(-1439, -540, 0, 900, 1440, 2340), importId = 3L,
            attachments = listOf(file), repeat = Repeat.MONTHLY, repeatRule = RepeatRule(monthOrdinal = 2, count = 3))
        val utc = event.copy(id = 5822, zoneId = "UTC", repeat = Repeat.NONE, repeatUntil = null,
            repeatRule = RepeatRule(), color = null)
        val rows = listOf(event, allDay, utc)
        val bytes = encode(rows)
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        assertTrue(text.endsWith("END:VCALENDAR\r\n"))
        for (line in text.split("\r\n")) {
            assertFalse('\n' in line || '\r' in line)
            assertTrue(line.toByteArray().size <= 75)
        }
        assertTrue(text.contains("BEGIN:VTIMEZONE\r\nTZID:America/New_York"))
        assertTrue(text.contains("DTSTART;TZID=America/New_York:20270308T093000"))
        assertTrue(text.contains("DTSTART:20270308T093000Z"))
        assertTrue(text.contains("DTEND;VALUE=DATE:20270310"))
        assertTrue(text.contains("TRIGGER:PT9H"))
        assertTrue(text.contains("TRIGGER:-PT15H"))
        assertTrue(text.contains("TRIGGER:-P1DT15H"))
        assertTrue(text.contains("TRIGGER:-PT168H"))
        assertFalse(text.contains("private-") || text.contains("ATTACH"))
        val read = readICalendar(bytes.inputStream(), ZoneId.of("Asia/Tokyo"))
        assertEquals(0, read.skipped)
        assertEquals(name, read.name)
        assertEquals(color, read.color)
        assertEquals(rows.map { it.copy(id = 0, calendarId = -1, attachments = emptyList(), importId = null) }, read.events)
    }

    @Test fun fixedOffsetAndSouthernHemisphereRecurrencesKeepTheirOriginalWallClocks() {
        val rows = listOf("+05:30", "Australia/Sydney", "Europe/Paris", "Asia/Kolkata").map { event.copy(zoneId = it) }
        val imported = readICalendar(encode(rows).inputStream())
        assertEquals(rows.map { it.copy(id = 0, calendarId = -1) }, imported.events)
    }

    @Test fun invalidOrUnrepresentableDataNeverPublishesAPartialCalendar() {
        for (unsupported in listOf(event.copy(repeat = Repeat.CUSTOM), event.copy(start = start.plusNanos(1)),
            event.copy(url = "https://example.org/\nBEGIN:VEVENT"), event.copy(notes = "x".repeat(65_536)),
            event.copy(reminders = listOf(-1)))) {
            val out = ByteArrayOutputStream()
            assertThrows(IllegalArgumentException::class.java) { writeICalendar(out, name, listOf(event, unsupported)) }
            assertEquals(0, out.size())
        }
        assertThrows(IllegalArgumentException::class.java) { encode(List(5_001) { event }) }
        assertTrue(readICalendar(encode(emptyList()).inputStream()).events.isEmpty())
    }
}
