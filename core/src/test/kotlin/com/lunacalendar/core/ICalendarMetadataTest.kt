package com.lunacalendar.core

import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class ICalendarMetadataTest {
    private fun read(body: String): List<Event> {
        val file = "BEGIN:VCALENDAR\nVERSION:2.0\n" + body.trimIndent() + "\nEND:VCALENDAR"
        val calendar = readICalendar(file.replace("\n", "\r\n").byteInputStream(), ZoneOffset.UTC)
        assertEquals(0, calendar.skipped)
        return calendar.events
    }

    @Test fun categoriesUnfoldBeforeSplittingEscapedTextAndKeepFirstSeenOrder() {
        val event = read("""
            BEGIN:VEVENT
            DTSTART:20270201
            CATEGORIES;LANGUAGE=en: Design\, research,Studio\\,Review\; planning,,
            categories:Studio\\, Caf
             é, Design\, research
            END:VEVENT
        """).single()
        assertEquals(listOf("Design, research", "Studio\\", "Review; planning", "Café"), event.categories)
    }

    @Test fun urlsAndCategoriesBelongToTheEventAndFollowItsRecurrences() {
        val (series, plain) = read("""
            URL:https://example.org/calendar
            CATEGORIES:Calendar
            BEGIN:VEVENT
            DTSTART:20270201T080000Z
            DURATION:PT30M
            RRULE:FREQ=DAILY;COUNT=2
            CATEGORIES:Workshop,Studio
            URL;VALUE=URI:https://example.org:8443/rooms/a%20b?slots=1,2&
             mode=check-in#morning
            BEGIN:VALARM
            ACTION:DISPLAY
            TRIGGER:-PT5M
            END:VALARM
            END:VEVENT
            BEGIN:VEVENT
            DTSTART:20270202
            DESCRIPTION:https://example.org/description
            ATTACH:https://example.org/attachment
            END:VEVENT
        """)
        assertEquals("https://example.org:8443/rooms/a%20b?slots=1,2&mode=check-in#morning", series.url)
        val next = series.firstDay.plusDays(1)
        val occurrence = series.occurrences(DateWindow(next, next.plusDays(1)), ZoneOffset.UTC).single()
        assertEquals(series.url, occurrence.url)
        assertEquals(listOf("Workshop", "Studio"), occurrence.categories)
        assertTrue(plain.categories.isEmpty())
        assertEquals("", plain.url)
        assertEquals("https://example.org/description", plain.notes)
        assertTrue(plain.attachments.isEmpty())
    }

    @Test fun overlappingLabelsCountOncePerCategoryAndAnySelectedLabelIncludesTheEvent() {
        val events = read("""
            BEGIN:VEVENT
            DTSTART:20270201
            CATEGORIES:Studio,Studio,Workshop
            END:VEVENT
            BEGIN:VEVENT
            DTSTART:20270202
            CATEGORIES:Studio
            END:VEVENT
            BEGIN:VEVENT
            DTSTART:20270203
            CATEGORIES:, ,
            END:VEVENT
        """)
        val (both, studio, plain) = events
        val counts = events.categoryCounts()
        assertEquals(mapOf("Studio" to 2, "Workshop" to 1, "" to 1), counts)
        assertEquals(listOf(both, plain), events.filter { it.inCategories(setOf("Studio")) })
        assertEquals(listOf(both, studio), events.filter { it.inCategories(setOf("Workshop", "")) })
        assertTrue(events.none { it.inCategories(counts.keys) })
        assertTrue(events.all { it.inCategories(emptySet()) })
        assertTrue(listOf(plain).categoryCounts().isEmpty())
    }
}
