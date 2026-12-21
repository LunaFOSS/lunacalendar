package com.lunacalendar.app.data

import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CalendarIntentTest {
    @Test @Config(sdk = [26, 35]) fun openWithMatchesCalendarMimeTypesAndIcsPathsOnly() {
        val app = RuntimeEnvironment.getApplication()
        fun matches(path: String, type: String?): Boolean {
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(path), type)
            return app.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .any { it.activityInfo.packageName == app.packageName && it.activityInfo.exported }
        }
        val opaque = "content://attachments/870"
        for (type in listOf("text/calendar", "application/ics", "text/x-vcalendar")) {
            assertTrue(type, matches(opaque, type))
        }
        assertTrue(matches("content://files/classes.ics", null))
        assertTrue(matches("content://files/school.backup.ics", "application/octet-stream"))
        assertTrue(matches("content://files/Classes.ICS", "text/plain"))
        assertFalse(matches("content://files/classes.ics.pdf", "application/pdf"))
        assertFalse(matches("content://files/readme", null))
        assertFalse(matches(opaque, "text/plain"))
        assertFalse(matches("https://example.org/classes.ics", "text/calendar"))
        assertFalse(matches("file:///data/classes.ics", "text/calendar"))
    }

    @Test fun calendarFilesRouteToImportWithoutAllowingRawPathsOrUrls() {
        val uri = Uri.parse("content://docs/document/124")
        val path = Uri.parse("content://docs/files/Class.ICS")
        val typed = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "text/calendar; charset=utf-8")
        assertEquals(CalendarRequest.Import(uri), parseCalendarRequest(typed))
        assertEquals(CalendarRequest.Import(path), parseCalendarRequest(Intent(Intent.ACTION_VIEW, path)))
        assertEquals(CalendarRequest.Import(uri, true), parseCalendarRequest(Intent(Intent.ACTION_VIEW, uri)))
        assertNull(parseCalendarRequest(Intent(Intent.ACTION_EDIT, path)))
        assertNull(parseCalendarRequest(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")))
        for (raw in listOf("file:///data/private.ics", "https://example.org/a.ics", "content:///a.ics")) {
            assertNull(parseCalendarRequest(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(raw), "text/calendar")))
        }
    }

    @Test fun allDayInsertionIsAnUnassignedDraftWithUTCDateAndExclusiveEnd() {
        val day = LocalDate.of(2027, 3, 14)
        val input = Intent(Intent.ACTION_INSERT, Events.CONTENT_URI)
            .putExtra(Events.CALENDAR_ID, 0L)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
            .putExtra(Events.TITLE, "Holiday")
        val draft = (parseCalendarRequest(input, ZoneId.of("America/Denver")) as CalendarRequest.Insert).draft
        assertEquals(-1L, draft.calendarId)
        assertEquals("Holiday", draft.title)
        assertEquals(day.atStartOfDay(), draft.start)
        assertEquals(day.plusDays(1).atStartOfDay(), draft.end)
    }

    @Test fun onlySystemEventUrisCanRequestAnExistingEntry() {
        val uri = ContentUris.withAppendedId(Events.CONTENT_URI, 52L)
        assertEquals(CalendarRequest.Open(52L), parseCalendarRequest(Intent(Intent.ACTION_EDIT, uri)))
        for (action in listOf(Intent.ACTION_VIEW, Intent.ACTION_EDIT)) {
            val input = Intent(action, uri).putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0L)
            assertEquals(CalendarRequest.Open(52L, 0L), parseCalendarRequest(input))
        }
        assertNull(parseCalendarRequest(Intent(Intent.ACTION_EDIT, Uri.parse("content://other/events/52"))))
        assertNull(parseCalendarRequest(Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.calendar/events/0"))))
        assertNull(parseCalendarRequest(Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.calendar/private/52"))))
    }

    @Test fun viewTimeUsesTheLocalDay() {
        val input = Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.calendar/time/0"))
        assertEquals(CalendarRequest.Date(LocalDate.of(1969, 12, 31)),
            parseCalendarRequest(input, ZoneId.of("America/Los_Angeles")))
    }
}
