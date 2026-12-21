package com.lunacalendar.app.storage

import android.content.Context
import android.content.pm.ProviderInfo
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.RepeatRule
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CalendarMergeTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val provider = CalendarFixture()
    private lateinit var calendars: SystemCalendars
    private val day = LocalDate.of(2026, 3, 7)
    private val item = Event(title = "Planning", start = day.atTime(9, 30), end = day.atTime(11, 0),
        zoneId = "America/New_York", location = "Room B", notes = "Notes", calendarId = -1,
        categories = listOf("Work", "Annual"), url = "https://example.org/", reminders = listOf(5, 60))
    private var source = 0L
    private var target = 0L

    @Before fun setup() {
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
        calendars = SystemCalendars(app)
        target = calendars.ensureCalendar()
        source = calendars.importCalendar("School", -1, listOf(item))
    }

    @After fun close() = provider.db.close()

    @Test fun mergesIntoExistingCalendarWithoutRecreatingSeriesOrFiles() {
        val attachments = AttachmentStore(app)
        val file = attachments.store("Reminder.txt", "text/plain", "Notes".byteInputStream())
        val original = calendars.exportEvents(source).single()
        val series = calendars.save(item.copy(calendarId = source, repeat = Repeat.WEEKLY,
            repeatRule = RepeatRule(interval = 2, weekdays = 33, count = 10),
            color = 0xff987bc2.toInt(), attachments = listOf(file)))
        val existing = calendars.save(item.copy(calendarId = target, categories = listOf("Team")))
        assertEquals(2, calendars.mergeEventCount(source))
        val batches = provider.batches.size
        assertEquals(setOf(original.id, series.id), calendars.mergeCalendars(source, target, true, 2))
        assertEquals(batches + 1, provider.batches.size)
        assertEquals(target, calendars.calendars().single().id)
        assertEquals(mapOf("Team" to 1, "Work" to 2, "Annual" to 2), calendars.calendars().single().categoryCounts)
        assertEquals(existing, calendars.event(existing.id))
        assertEquals(original.copy(calendarId = target), calendars.event(original.id))
        assertEquals(series.copy(calendarId = target), calendars.event(series.id))
        assertArrayEquals("Notes".toByteArray(), attachments.read(file))
        assertEquals(3, calendars.mergeEventCount(target))
        calendars.delete(series.id)
        assertTrue(calendars.attachmentIds().isEmpty())
    }

    @Test fun keepsEmptySourceAndDoesNotDeduplicateSimilarRecords() {
        val existing = calendars.save(item.copy(calendarId = target))
        val id = calendars.exportEvents(source).single().id
        assertEquals(setOf(id), calendars.mergeCalendars(source, target, false))
        assertEquals(0, calendars.mergeEventCount(source))
        assertEquals(2, calendars.mergeEventCount(target))
        assertEquals(setOf(id, existing.id), calendars.exportEvents(target).map { it.id }.toSet())
        assertTrue(calendars.calendars().single { it.id == source }.categoryCounts.isEmpty())
        assertThrows(UnsupportedCalendarMergeException::class.java) { calendars.mergeCalendars(source, target, true) }
        calendars.deleteImportedCalendar(source)
        assertEquals(item.categories, calendars.event(id)?.categories)
    }

    @Test fun unsupportedRulesAndCancelledExceptionsArePreserved() {
        val event = calendars.exportEvents(source).single()
        val exception = calendars.save(item.copy(calendarId = source))
        provider.db.execSQL("UPDATE events SET rrule='FREQ=HOURLY' WHERE _id=${event.id}")
        provider.db.execSQL("UPDATE events SET original_id=${event.id},eventStatus=${Events.STATUS_CANCELED} WHERE _id=${exception.id}")
        assertEquals(setOf(event.id, exception.id), calendars.mergeCalendars(source, target, true))
        assertEquals(Repeat.CUSTOM, calendars.event(event.id)?.repeat)
        provider.db.rawQuery("SELECT original_id,eventStatus FROM events WHERE _id=${exception.id} AND calendar_id=$target", null).use {
            assertTrue(it.moveToFirst())
            assertEquals(event.id, it.getLong(0))
            assertEquals(Events.STATUS_CANCELED, it.getInt(1))
        }
    }

    @Test fun rejectsChangedReadOnlyRemoteOrInsufficientDestinationsBeforeWrites() {
        assertThrows(IllegalArgumentException::class.java) { calendars.mergeCalendars(source, source, true) }
        assertThrows(UnsupportedCalendarMergeException::class.java) { calendars.mergeCalendars(source, target, true, 2) }
        for (sql in listOf("maxReminders=1", "calendar_access_level=200", "account_type='remote'", "sync_events=0")) {
            provider.db.beginTransaction()
            try {
                provider.db.execSQL("UPDATE calendars SET $sql WHERE _id=$target")
                assertThrows(UnsupportedCalendarMergeException::class.java) { calendars.mergeCalendars(source, target, true) }
            } finally { provider.db.endTransaction() }
        }
        provider.db.execSQL("UPDATE calendars SET calendar_access_level=200 WHERE _id=$source")
        assertThrows(UnsupportedCalendarMergeException::class.java) { calendars.mergeCalendars(source, target, false) }
        assertEquals(1, calendars.mergeEventCount(source))
        assertEquals(0, calendars.mergeEventCount(target))
    }

    @Test fun cannotDeleteOrAccidentallyAdoptExternalCalendar() {
        provider.db.execSQL("UPDATE calendars SET account_name='External',ownerAccount='External' WHERE _id=$source")
        assertThrows(UnsupportedCalendarMergeException::class.java) { calendars.mergeCalendars(source, target, true) }
        val only = calendars.exportEvents(source).single()
        assertEquals(setOf(only.id), calendars.mergeCalendars(source, target, false))
        assertEquals(only.copy(calendarId = target), calendars.event(only.id))
        assertEquals(0, calendars.mergeEventCount(source))
        assertEquals(2, calendars.calendars().size)
    }

    @Test fun largeCalendarUsesOneProviderBatchAndHandlesLostSuccessReply() {
        val drafts = List(1200) { index -> item.copy(title = "Item $index", reminders = emptyList()) }
        val bulk = calendars.importCalendar("Other", -1, drafts)
        val batches = provider.batches.size
        provider.failAfterBatch = batches + 1
        val moved = calendars.mergeCalendars(bulk, target, true)
        assertEquals(1200, moved.size)
        assertEquals(1200, calendars.mergeEventCount(target))
        assertEquals(1200, calendars.calendars().single { it.id == target }.categoryCounts["Work"])
        assertEquals(batches + 1, provider.batches.size)
        assertEquals(1, calendars.mergeEventCount(source))
        assertFalse(calendars.calendars().any { it.id == bulk })
    }

    @Test fun pendingMoveResolvesAfterInterruptedRollbackOrCommit() {
        val original = calendars.exportEvents(source).single()
        val ids = setOf(original.id)
        for (committed in listOf(false, true)) {
            EventDetails(app).use { details ->
                assertThrows(IllegalStateException::class.java) {
                    details.move(source, target, ids) {
                        if (committed) provider.db.execSQL("UPDATE events SET calendar_id=$target WHERE _id=${original.id}")
                        error("Interrupted")
                    }
                }
            }
            val expected = if (committed) target else source
            assertEquals(original.copy(calendarId = expected), SystemCalendars(app).event(original.id))
            assertEquals(1, SystemCalendars(app).calendars().single { it.id == expected }.categoryCounts["Work"])
        }
    }
}
