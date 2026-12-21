package com.lunacalendar.app.storage

import android.database.sqlite.SQLiteConstraintException
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.MAX_REMINDERS
import com.lunacalendar.core.PRIVATE_CALENDAR_ID
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.RepeatRule
import com.lunacalendar.core.SeriesScope
import com.lunacalendar.core.atSeriesDate
import com.lunacalendar.core.changeSeries
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PrivateCalendarsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var store: PrivateCalendars
    private val day = LocalDate.of(2026, 3, 7)
    private val personal = PRIVATE_CALENDAR_ID
    private val event = Event(calendarId = personal, title = "Lab", start = day.atTime(9, 0),
        end = day.atTime(10, 0), zoneId = "America/New_York", location = "Room 1", notes = "Safety glasses",
        url = "https://example.org/lab", categories = listOf("Class", "Work"))
    private val draft = event.copy(calendarId = -1)

    @Before fun open() {
        shadowOf(app).denyPermissions(*calendarPermissions)
        store = PrivateCalendars(app)
    }

    @After fun close() = store.close()

    @Test fun convertedRowsAppendInOrderAndAStaleRowRejectsTheEntireRollback() {
        val id = store.importCalendar("Work", 4, listOf(draft))
        val existing = store.exportEvents(id)
        val other = store.save(event)
        val file = AttachmentStore(app).store("notes.txt", "text/plain", "Notes".byteInputStream())
        val incoming = List(1002) { index -> event.copy(calendarId = id, title = "Work $index",
            attachments = if (index == 0) listOf(file) else emptyList()) }
        val saved = store.insertConvertedEvents(incoming)
        assertEquals(incoming, saved.map { it.copy(id = 0) })
        assertEquals(existing + saved, store.exportEvents(id))
        val later = store.save(event.copy(calendarId = id))
        store.save(saved.last().copy(title = "Later edit"))
        assertThrows(IllegalStateException::class.java) { store.undoConvertedEvents(saved) }
        assertEquals(saved.first(), store.event(saved.first().id))
        assertEquals(setOf(file.id), store.attachmentIds())
        store.save(saved.last())
        store.undoConvertedEvents(saved)
        assertTrue(store.attachmentIds().isEmpty())
        assertEquals(existing + later, store.exportEvents(id))
        assertEquals(listOf(other), store.exportEvents(personal))
    }

    @Test fun invalidPrivateConversionRollsBackInsertsAndFileOwnership() {
        val existing = store.save(event)
        val id = store.importCalendar("Other", 2, emptyList())
        val file = AttachmentStore(app).store("notes.txt", "text/plain", "Notes".byteInputStream())
        val first = event.copy(attachments = listOf(file))
        for (invalid in listOf(existing, draft, event.copy(calendarId = id), event.copy(reminders = listOf(-1)))) {
            assertThrows(IllegalArgumentException::class.java) {
                store.insertConvertedEvents(listOf(first, invalid))
            }
        }
        assertThrows(SQLiteConstraintException::class.java) { store.insertConvertedEvents(listOf(first, first)) }
        assertEquals(listOf(existing), store.exportEvents(personal))
        assertTrue(store.attachmentIds().isEmpty())
    }

    @Test fun persistsOutsideProviderAndVaultWithStableIdsAndOriginalTimeZone() {
        val initial = store.calendars().single()
        assertEquals(personal, initial.id)
        assertEquals("Personal", initial.name)
        assertTrue(initial.writable && !initial.imported)
        assertEquals(0, initial.eventCount)
        assertEquals(app.noBackupFilesDir, File(store.readableDatabase.path).parentFile)
        val default = TimeZone.getDefault()
        val saved = store.save(event.copy(zoneId = default.toZoneId().id, color = 0xff2468ac.toInt(),
            reminders = (0 until MAX_REMINDERS).toList()))
        assertTrue(saved.id > 0 && saved.isPrivate && !saved.encrypted && saved.importId == null)
        assertEquals(EventStorage.PRIVATE, saved.storage)
        store.renameCalendar(personal, "  Study  ")
        store.close()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(if (default.id == "Asia/Tokyo") "UTC" else "Asia/Tokyo"))
            store = PrivateCalendars(app)
            assertEquals("Study", store.calendars().single().name)
            assertEquals(saved, store.event(saved.id))
            assertEquals(listOf(saved), store.eventsWithReminders())
            assertEquals(listOf(saved), store.exportEvents(personal))
            store.delete(saved.id, saved)
            assertTrue(store.save(event).id > saved.id)
            assertTrue(store.eventsWithReminders().isEmpty())
            assertFalse(app.noBackupFilesDir.resolve("calendar.luna").exists())
        } finally {
            TimeZone.setDefault(default)
        }
    }

    @Test fun expandsOnlyLiveInstancesAcrossDstWithOriginalColorAndSupportsSingleEdits() {
        val series = store.save(event.copy(repeat = Repeat.DAILY, repeatRule = RepeatRule(count = 4),
            excludedDates = listOf(day.plusDays(2)), reminders = listOf(15)))
        fun week() = store.occurrences(day, day.plusWeeks(1), ZoneOffset.UTC)
        assertEquals(listOf(14, 13, 13), week().map { it.start.hour })
        assertTrue(week().all { it.id == series.id && it.color == null })
        val selected = day.plusDays(1)
        val changes = series.changeSeries(selected, series.atSeriesDate(selected).copy(title = "Exam",
            reminders = emptyList()), SeriesScope.THIS)
        assertThrows(IllegalArgumentException::class.java) {
            store.replaceSeries(series, listOf(changes.first(), changes.last().copy(calendarId = 1)))
        }
        assertEquals(series, store.event(series.id))
        val saved = store.replaceSeries(series, changes)
        assertEquals(series.id, saved.first().id)
        assertTrue(saved.last().id > series.id)
        assertEquals(listOf("Lab", "Exam", "Lab"), week().map { it.title })
        assertEquals(saved, store.exportEvents(personal))
        assertEquals(listOf(saved.first()), store.eventsWithReminders())
        assertThrows(IllegalStateException::class.java) { store.replaceSeries(series, emptyList()) }
        store.replaceSeries(saved.first(), emptyList())
        assertEquals("Exam", week().single().title)
    }

    @Test fun importRejectsInvalidEventsAtomicallyAndStaleWritesCannotOverwriteEdits() {
        for (invalid in listOf(draft.copy(calendarId = 0), draft.copy(calendarId = 4), draft.copy(id = 3),
            draft.copy(reminders = listOf(-1)), draft.copy(repeat = Repeat.CUSTOM))) {
            assertThrows(IllegalArgumentException::class.java) {
                store.importCalendar("Invalid", 1, listOf(draft, invalid))
            }
        }
        assertEquals(1, store.calendars().size)
        for (id in listOf(-1L, 0L, 1L)) {
            assertThrows(IllegalArgumentException::class.java) { store.save(event.copy(calendarId = id)) }
        }
        val saved = store.save(event)
        val current = store.save(saved.copy(title = "Revised"), saved)
        assertThrows(IllegalStateException::class.java) { store.save(saved, saved) }
        assertThrows(IllegalStateException::class.java) { store.delete(saved.id, saved) }
        assertEquals(current, store.event(saved.id))
    }

    @Test fun bulkCategoriesAndMergeIncludeUntaggedEventsAndPreserveSeriesAndReminderSettings() {
        val allDay = draft.copy(allDay = true, start = day.atStartOfDay(), end = day.plusDays(2).atStartOfDay(),
            categories = emptyList(), reminders = listOf(-540, 900))
        val source = store.importCalendar("School", -1, listOf(draft.copy(repeat = Repeat.WEEKLY), allDay))
        assertEquals(-3L, source)
        val destination = store.importCalendar("Courses", 3, emptyList())
        assertTrue(store.calendars().last().imported)
        assertEquals(listOf(0, 2, 0), store.calendars().map { it.eventCount })
        assertEquals(mapOf("Class" to 1, "Work" to 1, "" to 1), store.calendars()[1].categoryCounts)
        val snapshot = store.categorySnapshot(source)
        val ids = snapshot.keys.toList()
        val changes = ids.associateWith { listOf("Study") }
        assertThrows(IllegalArgumentException::class.java) {
            store.editCategories(source, snapshot, changes + (ids.last() to listOf(" ")))
        }
        assertEquals(snapshot, store.categorySnapshot(source))
        store.editCategories(source, snapshot, changes)
        assertThrows(IllegalStateException::class.java) { store.editCategories(source, snapshot, changes) }
        assertEquals(2, store.mergeEventCount(source))
        val before = store.exportEvents(source)
        assertThrows(UnsupportedCalendarMergeException::class.java) {
            store.mergeCalendars(source, destination, true, expectedCount = 1)
        }
        assertEquals(ids.toSet(), store.mergeCalendars(source, destination, true, expectedCount = 2))
        assertEquals(before.map { it.copy(calendarId = destination) }, store.exportEvents(destination))
        assertEquals(allDay.reminders, store.eventsWithReminders().single().reminders)
        assertEquals(mapOf("Study" to 2), store.calendars().last().categoryCounts)
        assertThrows(IllegalArgumentException::class.java) { store.exportEvents(source) }
        assertThrows(IllegalArgumentException::class.java) { store.deleteImportedCalendar(personal) }
        assertThrows(IllegalArgumentException::class.java) { store.mergeCalendars(personal, destination, true) }
    }

    @Test fun attachmentOwnershipSurvivesMergesAndDeletionRemovesOnlyTheDeletedCalendarsFiles() {
        val files = AttachmentStore(app)
        val keep = files.store("keep.txt", "text/plain", "one".byteInputStream())
        val remove = files.store("remove.txt", "text/plain", "two".byteInputStream())
        val saved = store.save(event.copy(attachments = listOf(keep)))
        val first = store.importCalendar("Work", 2, listOf(draft.copy(attachments = listOf(remove))))
        val second = store.importCalendar("Group", 3, emptyList())
        assertThrows(SQLiteConstraintException::class.java) {
            store.save(saved.copy(attachments = listOf(remove)), saved)
        }
        store.mergeCalendars(first, second, true)
        assertEquals(setOf(keep.id, remove.id), store.attachmentIds())
        assertEquals("two", files.read(remove).decodeToString())
        store.deleteImportedCalendar(second)
        assertEquals(setOf(keep.id), store.attachmentIds())
        assertEquals("one", files.read(store.event(saved.id)!!.attachments.single()).decodeToString())
        assertFalse(app.noBackupFilesDir.resolve("attachments/${remove.id}").exists())
        assertTrue(store.importCalendar("Later", 1, emptyList()) < second)
    }
}
