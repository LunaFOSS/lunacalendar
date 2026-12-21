package com.lunacalendar.core

import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ICalendarTest {
    private val zone = ZoneId.of("America/New_York")
    private val day = LocalDate.of(2026, 3, 7)
    private val timed = "DTSTART:20260307T100000\nDTEND:20260307T110000"
    private fun event(body: String) = "BEGIN:VEVENT\n$body\nEND:VEVENT"
    private fun file(body: String) = "BEGIN:VCALENDAR\nVERSION:2.0\n$body\nEND:VCALENDAR"
    private fun calendar(body: String) = readICalendar(file(body).byteInputStream(), zone)
    private fun alarm(trigger: String) = "BEGIN:VALARM\nACTION:DISPLAY\nTRIGGER$trigger\nEND:VALARM"

    @Test fun calendarDefaultsAndIndividualColorsStaySeparate() {
        val result = calendar("""
            X-WR-CALNAME:Weekend\, team
            X-APPLE-CALENDAR-COLOR:#212223FF
            BEGIN:VEVENT
            SUMMARY:Holiday
            DTSTART;VALUE=DATE:20260307
            DTEND;VALUE=DATE:20260310
            END:VEVENT
            BEGIN:VEVENT
            DTSTART;VALUE=DATE:20260310
            COLOR:#acf
            END:VEVENT
        """.trimIndent())
        assertEquals("Weekend, team", result.name)
        assertEquals(0xff212223.toInt(), result.color)
        assertEquals(0, result.skipped)
        val (holiday, extra) = result.events
        assertTrue(holiday.allDay)
        assertFalse(holiday.encrypted)
        assertEquals(-1L, holiday.calendarId)
        assertEquals("Holiday", holiday.title)
        assertNull(holiday.color)
        assertEquals(day, holiday.firstDay)
        assertEquals(day.plusDays(2), holiday.lastDay)
        assertEquals(day.plusDays(3).atStartOfDay(), holiday.end)
        assertTrue(extra.allDay)
        assertEquals(extra.firstDay, extra.lastDay)
        assertEquals(0xffaaccff.toInt(), extra.color)
    }

    @Test fun unfoldsBeforeDecodingAndIgnoresExternalResourcesAndOtherComponents() {
        val prefix = "\uFEFFbegin:vcalendar\r\nNAME:Work\r\nCOLOR:Teal\r\n" +
            "BEGIN:VTODO\r\nSUMMARY:Task\r\nEND:VTODO\r\n" +
            "BEGIN:VEVENT\r\nSUMMARY;ALTREP=\"cid:meeting;details\":Caf"
        val suffix = "\\, closed\\; see \\nwo\r\n\trk\\\\map\r\n" +
            "LOCATION:Room: A\r\nDESCRIPTION:line one\\Nline\r\n  two\r\n" +
            "ATTACH:https://invalid.example/attachment\r\n$timed\nEND:VEVENT\nend:vcalendar\r\n"
        val bytes = prefix.toByteArray() + 0xc3.toByte() + "\r\n ".toByteArray() + 0xa9.toByte() + suffix.toByteArray()
        val result = readICalendar(bytes.inputStream(), zone)
        assertEquals("Work", result.name)
        assertEquals(0xff008080.toInt(), result.color)
        val event = result.events.single()
        assertEquals("Café, closed; see \nwork\\map", event.title)
        assertEquals("Room: A", event.location)
        assertEquals("line one\nline two", event.notes)
        assertEquals(zone.id, event.zoneId)
        assertTrue(event.reminders.isEmpty())
    }

    @Test fun preservesUtcInstantsAndIanaZonesAcrossDaylightTransitions() {
        val result = calendar("""
            BEGIN:VTIMEZONE
            TZID:America/New_York
            BEGIN:DAYLIGHT
            DTSTART:20260308T020000
            END:DAYLIGHT
            END:VTIMEZONE
            BEGIN:VEVENT
            DTSTART;TZID="America/New_York":20260308T013000
            DTEND:20260308T073000Z
            END:VEVENT
            BEGIN:VEVENT
            DTSTART:20260308T063000Z
            DURATION:PT1H
            COLOR:Turquoise
            END:VEVENT
            BEGIN:VEVENT
            DTSTART;TZID=America/New_York:20260307T120000
            DURATION:P1D
            END:VEVENT
        """.trimIndent())
        val (local, universal, tomorrow) = result.events
        assertEquals(zone.id, local.zoneId)
        assertEquals(LocalDateTime.of(2026, 3, 8, 1, 30), local.start)
        assertEquals(LocalDateTime.of(2026, 3, 8, 3, 30), local.end)
        assertEquals("UTC", universal.zoneId)
        assertEquals(local.start.atZone(zone).toInstant(), universal.start.atZone(ZoneId.of("UTC")).toInstant())
        assertEquals(0xff40e0d0.toInt(), universal.color)
        assertEquals(tomorrow.start.plusDays(1), tomorrow.end)
    }

    @Test fun displayAlarmsBecomeUniqueWholeMinuteReminders() {
        val body = listOf(timed, alarm(":-PT45M"), alarm(";RELATED=START:-P1D"),
            alarm(";VALUE=DURATION:PT0S"), alarm(":-PT45M")).joinToString("\n")
        val withAlarms = calendar(event(body)).events.single()
        assertEquals(listOf(0, 45, 1440), withAlarms.reminders)
        fun multiple(n: Int) = event(timed + "\n" + (1..n).joinToString("\n") { alarm(":-PT${it}M") })
        assertEquals((1..25).toList(), calendar(multiple(25)).events.single().reminders)
        assertEquals(1, calendar(multiple(26)).skipped)
        val unsupported = listOf(":PT3M", ":-PT30S", ";RELATED=END:-PT30M", ";VALUE=DATE-TIME:20260307T095000Z",
            ":-PT1H\nREPEAT:2\nDURATION:PT5M")
        val result = calendar(unsupported.joinToString("\n") { event("$timed\n" + alarm(it)) })
        assertEquals(unsupported.size, result.skipped)
        assertTrue(result.events.isEmpty())
    }

    @Test fun mixedAlarmActionsKeepTheEventAndOnlyItsLocalReminders() {
        val email = """
            BEGIN:VALARM
            ACTION:EMAIL
            TRIGGER:-PT15H
            ATTENDEE:mailto:test@example.org
            SUMMARY:Email subject
            DESCRIPTION:Email body
            END:VALARM
        """.trimIndent()
        val series = event(listOf(
            "SUMMARY:Course", "DTSTART;VALUE=DATE:20260307", "RRULE:FREQ=WEEKLY;UNTIL=20260404",
            alarm(":-PT15H"), email, alarm(":-P2W6DT15H"), alarm(":-P6DT15H"),
        ).joinToString("\n"))
        val audio = "BEGIN:VALARM\nACTION:AUDIO\nTRIGGER:-PT20M\nEND:VALARM"
        val result = calendar(listOf(series, event("$timed\n$email"),
            event("$timed\n$audio\n" + alarm(":-PT15M"))).joinToString("\n"))
        assertEquals(0, result.skipped)
        val (course, emailOnly, withAudio) = result.events
        assertEquals("Course", course.title)
        assertEquals("", course.notes)
        assertEquals(Repeat.WEEKLY, course.repeat)
        assertEquals(listOf(900, 9540, 29700), course.reminders)
        assertTrue(emailOnly.reminders.isEmpty())
        assertEquals(listOf(15), withAudio.reminders)
    }

    @Test fun timedEventsWithoutAnEndUseOneEditableMinuteAndKeepTheStartAndAlarms() {
        val body = listOf("DTSTART;TZID=America/New_York:20260307T100000",
            alarm(":-P1D"), alarm(":-PT15M")).joinToString("\n")
        val result = calendar(event(body))
        assertEquals(0, result.skipped)
        val item = result.events.single()
        assertEquals(zone.id, item.zoneId)
        assertEquals(day.atTime(10, 0), item.start)
        assertEquals(day.atTime(10, 1), item.end)
        assertEquals(listOf(15, 1440), item.reminders)
        item.validateForExchange()
    }

    @Test fun yearlyAllDayAlarmsKeepMixedDurationsAndLocalClockTimesAcrossDaylightSaving() {
        val start = "DTSTART;VALUE=DATE:20260309\nDTEND;VALUE=DATE:20260310\nRRULE:FREQ=YEARLY"
        val triggers = listOf("-P2W6DT12H", "-P6DT12H", "-P2DT12H", "-PT12H", "PT9H")
        val result = calendar(event(start + "\n" + triggers.joinToString("\n") { alarm(":$it") }))
        assertEquals(0, result.skipped)
        val entry = result.events.single()
        assertTrue(entry.allDay)
        assertEquals(Repeat.YEARLY, entry.repeat)
        assertEquals(listOf(-540, 720, 3600, 9360, 29520), entry.reminders)
        val expected = listOf(21L, 7L, 3L, 1L).map { entry.firstDay.minusDays(it).atTime(12, 0) } +
            entry.firstDay.atTime(9, 0)
        assertEquals(expected.map { it.atZone(zone).toInstant().toEpochMilli() }, entry.reminderInstants(zone).toList())
    }

    @Test fun positiveAllDayTriggersMustFitTheEventDayAndUseWholeMinutes() {
        fun entry(trigger: String) = event("DTSTART;VALUE=DATE:20260307\n" + alarm(":$trigger"))
        val valid = listOf("PT0S", "+PT1M", "PT23H59M", "-P1W", "-P1WT2H")
        val invalid = listOf("PT24H", "P1D", "PT30S", "-+PT1H", "-P1W1W", "-P1W2DT")
        val result = calendar((valid + invalid).joinToString("\n") { entry(it) })
        assertEquals(invalid.size, result.skipped)
        assertEquals(listOf(0, -1, -1439, 10080, 10200), result.events.map { it.reminders.single() })
    }

    @Test fun simpleRecurrenceUsesAnInclusiveLocalDayWithoutAddingExtraOccurrences() {
        val start = "DTSTART;TZID=America/New_York:20260307T100000\nDURATION:PT45M"
        val rules = listOf(
            event("$start\nRRULE:INTERVAL=1;FREQ=DAILY;UNTIL=20260309T135959Z"),
            event("$timed\nRRULE:FREQ=WEEKLY;BYDAY=SA;WKST=SU;UNTIL=20260321T100000"),
            event("DTSTART;VALUE=DATE:20260307\nDURATION:P2D\nRRULE:FREQ=MONTHLY;UNTIL=20260607"),
            event("DTSTART;VALUE=DATE:20260307\nRRULE:FREQ=YEARLY;BYMONTH=3;BYMONTHDAY=7"),
        )
        val result = calendar(rules.joinToString("\n"))
        assertEquals(0, result.skipped)
        assertEquals(listOf(Repeat.DAILY, Repeat.WEEKLY, Repeat.MONTHLY, Repeat.YEARLY), result.events.map { it.repeat })
        assertEquals(listOf(day.plusDays(1), day.plusWeeks(2), day.plusMonths(3), null), result.events.map { it.repeatUntil })
    }

    @Test fun countedRecurrencesSkipShortMonthsLeapYearsAndDaylightGaps() {
        val cases = listOf(
            "DTSTART:20260131\nRRULE:FREQ=MONTHLY;COUNT=3",
            "DTSTART:20240229\nRRULE:FREQ=YEARLY;COUNT=2",
            "DTSTART:20260307T023000\nDURATION:PT1H\nRRULE:FREQ=DAILY;COUNT=2",
            "$timed\nRRULE:FREQ=WEEKLY;BYDAY=SA;COUNT=5",
        )
        val result = calendar(cases.joinToString("\n") { event(it) })
        assertEquals(0, result.skipped)
        assertEquals(listOf(3, 2, 2, 5), result.events.map { it.repeatRule.count })
        assertEquals(listOf(LocalDate.of(2026, 5, 31), LocalDate.of(2028, 2, 29), day.plusDays(2), day.plusWeeks(4)),
            result.events.map { it.occurrences(DateWindow(it.firstDay, it.firstDay.plusYears(6)), zone).last().firstDay })
    }

    @Test fun cancellationRemovesOnlyItsOriginalDateInAnyOrder() {
        val master = event("UID:a\n$timed\nRRULE:FREQ=DAILY")
        val override = event("UID:a\nRECURRENCE-ID:20260308T100000\nSTATUS:CANCELLED")
        for (series in listOf("$master\n$override", "$override\n$master")) {
            val result = calendar(series + "\n" + event("UID:b\n$timed"))
            assertEquals(0, result.skipped)
            assertEquals(2, result.events.size)
            assertEquals(listOf(day.plusDays(1)), result.events.first().excludedDates)
            assertEquals(listOf(day, day.plusDays(2)),
                result.events.first().occurrences(DateWindow(day, day.plusDays(3)), zone).map { it.firstDay }.toList())
        }
    }

    @Test fun detachedChangeAndMultipleExclusionListsRespectTheMasterTimeZone() {
        val master = event("UID:series\nSUMMARY:Course\nLOCATION:Room 3\n" +
            "DTSTART;TZID=America/New_York:20260307T220000\nDURATION:PT1H\nRRULE:FREQ=DAILY;COUNT=7\n" +
            "EXDATE:20260309T020000Z,20260310T020000Z\nEXDATE;TZID=America/New_York:20260310T220000\n" +
            alarm(":-PT15M"))
        val change = event("UID:series\nRECURRENCE-ID:20260312T020000Z\n" +
            "DTSTART;TZID=America/New_York:20260312T110000\nLOCATION:Room 9")
        for (source in listOf("$master\n$change", "$change\n$master")) {
            val result = calendar(source)
            assertEquals(0, result.skipped)
            val original = result.events.single { it.repeat == Repeat.DAILY }
            assertEquals((1L..4L).map(day::plusDays), original.excludedDates)
            val detached = result.events.single { it.repeat == Repeat.NONE }
            assertEquals("Course", detached.title)
            assertEquals("Room 9", detached.location)
            assertEquals(listOf(15), detached.reminders)
            assertEquals(day.plusDays(5).atTime(11, 0), detached.start)
            assertEquals(detached.start.plusHours(1), detached.end)
            assertEquals(listOf(day, day.plusDays(5), day.plusDays(6)),
                original.occurrences(DateWindow(day, day.plusDays(12)), zone).map { it.firstDay }.toList())
        }
    }

    @Test fun allDayExceptionsDeduplicateAndOneOffChangesInheritScheduleDetails() {
        val master = event("UID:days\nDTSTART:20260307\nDTEND:20260309\n" +
            "RRULE:FREQ=WEEKLY\nEXDATE;VALUE=DATE:20260314,20260321")
        val moved = event("UID:days\nRECURRENCE-ID;VALUE=DATE:20260314\nDTSTART;VALUE=DATE:20260315")
        val result = calendar("$master\n$moved")
        assertEquals(listOf(day.plusWeeks(1), day.plusWeeks(2)), result.events.first().excludedDates)
        assertEquals(day.plusDays(8), result.events.last().firstDay)
        assertEquals(day.plusDays(9), result.events.last().lastDay)
        assertTrue(result.partials.isEmpty())
    }

    @Test fun partialChoicesPreserveGoodFieldsAndRequireApproval() {
        val body = listOf(event("$timed\nSUMMARY:Unchanged"),
            event("$timed\nRRULE:FREQ=HOURLY\nSUMMARY:Lab\nLOCATION:Hall\nCATEGORIES:Classes\n" +
                alarm(":-PT10M") + "\n" + alarm(":-PT30S")),
            event("$timed\nSTATUS:CANCELLED"),
            event("SUMMARY:Missing"),
            event("DTSTART;TZID=Invalid/Zone:20260307T100000\nDTEND:20260307T090000"),
            event("$timed\nRDATE:20260309T100000"))
        val result = calendar(body.joinToString("\n"))
        assertEquals(5, result.skipped)
        assertEquals(setOf(2, 5, 6), result.partials.keys)
        val lab = result.partials.getValue(2)
        assertEquals(setOf(SkipReason.REPEAT, SkipReason.REMINDER), lab.changes)
        assertEquals(listOf(10), lab.event.reminders)
        assertEquals(Repeat.NONE, lab.event.repeat)
        assertEquals("Hall", lab.event.location)
        assertEquals(listOf("Classes"), lab.event.categories)
        assertEquals(listOf(0), result.choices(emptySet()).map { it.index })
        assertEquals(listOf(0, -2, -6), result.choices(setOf(6, 2, 3, 4)).map { it.index })
        val fallback = result.partials.getValue(5)
        assertEquals(setOf(SkipReason.TIME_ZONE, SkipReason.END), fallback.changes)
        assertEquals(zone.id, fallback.event.zoneId)
        assertEquals(fallback.event.start.plusMinutes(1), fallback.event.end)
        result.partials.values.forEach { it.event.validateForExchange() }
    }

    @Test fun skippedReportRetainsFilePositionAndReasonWithoutCopyingOtherFields() {
        val events = listOf(
            "DTSTART:20260307\nSUMMARY:Training\\, part 1\nRRULE:FREQ=HOURLY",
            timed,
            "SUMMARY:No start\nDESCRIPTION:Private details\nURL:https://private.test",
            "DTSTART:20260431",
            "$timed\nSTATUS:CANCELLED",
            "DTSTART;TZID=Unknown:20260307T090000",
            "DTSTART:20260307\nDTEND:20260306",
            "DTSTART:20260307\nDURATION:PT1H",
            "$timed\n${alarm(":-PT15S")}",
            "$timed\nUID:repeated",
            "$timed\nUID:repeated",
            "$timed\nSUMMARY;ENCODING=BASE64:TXkgdGl0bGU=",
            "$timed\nDTSTART:20260307",
        )
        val result = calendar(events.joinToString("\n") { event(it) })
        val skipped = result.skippedEntries
        assertEquals(1, result.events.size)
        assertEquals(events.size - 1, skipped.size)
        assertEquals(listOf(1) + (3..events.size), skipped.map { it.position })
        assertEquals(SkippedEntry(1, "Training, part 1", day, SkipReason.REPEAT), skipped.first())
        assertEquals(SkippedEntry(3, "No start", null, SkipReason.MISSING_START), skipped[1])
        assertNull(skipped[2].date)
        assertEquals(day, skipped[4].date)
        assertEquals("", skipped[10].title)
        assertFalse(skipped.toString().contains("private", ignoreCase = true))
        assertEquals(listOf(SkipReason.REPEAT, SkipReason.MISSING_START, SkipReason.START, SkipReason.CANCELLED,
            SkipReason.TIME_ZONE, SkipReason.END, SkipReason.DURATION, SkipReason.REMINDER, SkipReason.DUPLICATE_ID,
            SkipReason.DUPLICATE_ID, SkipReason.TEXT_ENCODING, SkipReason.REPEATED_FIELD), skipped.map { it.reason })
    }

    @Test fun unsupportedCalendarMethodStillListsEveryEvent() {
        val body = event("SUMMARY:Exam\n$timed") + "\n" + event("DTSTART:20260309")
        val result = calendar("METHOD:REPLY\n$body")
        assertTrue(result.events.isEmpty())
        assertEquals(listOf(SkippedEntry(1, "Exam", day, SkipReason.METHOD),
            SkippedEntry(2, "", day.plusDays(2), SkipReason.METHOD)), result.skippedEntries)
        assertEquals(setOf(1, 2), result.partials.keys)
        val cancelled = calendar("METHOD:CANCEL\n$body")
        assertTrue(cancelled.skippedEntries.all { it.reason == SkipReason.CANCELLED })
        assertTrue(cancelled.partials.isEmpty())
    }

    @Test fun malformedFieldsNeedApprovalButMalformedBoundariesRejectTheWholeFile() {
        val result = calendar(event("SUMMARY:Workshop\nmissing colon\n$timed") + "\n" + event(timed))
        assertEquals(1, result.events.size)
        assertEquals(SkipReason.MALFORMED, result.skippedEntries.single().reason)
        assertEquals("Workshop", result.partials.getValue(1).event.title)
        assertThrows(IllegalArgumentException::class.java) { calendar(event("$timed\nEND VEVENT")) }
    }

    @Test fun invalidOrUnsupportedSchedulesAreCountedAndNeverFlattened() {
        val invalid = listOf(
            "DTSTART:20260230", "DTSTART:20260307T100000\nDTEND:20260307T095900", "DTSTART:20260307\nDURATION:PT1H",
            "DTSTART:20260308T023000\nDURATION:PT1H", "DTSTART;TZID=Unknown:20260307T100000\nDURATION:PT1H",
            "DTSTART:20260307\nDTEND:20260306", "DTSTART:20260307\nDTEND:20260308T100000",
            "$timed\nDURATION:PT1H", "$timed\nDTSTART:20260308T100000", "$timed\nSTATUS:CANCELLED",
            "$timed\nRRULE:FREQ=WEEKLY;BYDAY=TU,SU", "$timed\nRRULE:FREQ=MONTHLY;INTERVAL=0",
            "$timed\nRRULE:FREQ=DAILY\nEXDATE:invalid", "$timed\nRDATE:20260309T100000",
            "$timed\nRRULE:FREQ=WEEKLY;UNTIL=20260307T095959", "$timed\nRRULE:FREQ=HOURLY",
            "$timed\nRRULE:FREQ=DAILY;COUNT=0", "$timed\nRRULE:FREQ=DAILY;COUNT=999999999",
            "$timed\nRRULE:FREQ=DAILY;COUNT=2;UNTIL=20260401T100000",
            "$timed\nRRULE:FREQ=YEARLY;BYMONTHDAY=7", "$timed\nSUMMARY;ENCODING=BASE64:YmFk",
        )
        val result = calendar((invalid + timed).joinToString("\n") { event(it) })
        assertEquals(invalid.size, result.skipped)
        assertEquals(day.atTime(10, 0), result.events.single().start)
    }

    @Test fun requiresCompleteBoundedUtf8Calendar() {
        val malformed = listOf("", "not a calendar", "BEGIN:VCALENDAR", file("BEGIN:VEVENT"), file("END:VEVENT"),
            file("missing colon"), file("") + "\n" + file(""), file("DESCRIPTION:" + "x".repeat(65536)),
            file("BEGIN:VEVENT\nEND:VEVENT\n".repeat(5001)), file(("X:" + "a".repeat(60000) + "\n").repeat(90)))
        for (data in malformed) {
            assertThrows(IllegalArgumentException::class.java) { readICalendar(data.byteInputStream()) }
        }
        val bytes = "BEGIN:VCALENDAR\nNAME:".toByteArray() + 0xff.toByte() + "\nEND:VCALENDAR".toByteArray()
        assertThrows(IOException::class.java) { readICalendar(bytes.inputStream()) }
    }
}
