package com.lunacalendar.app.storage

import android.content.Context
import android.content.OperationApplicationException
import android.content.pm.ProviderInfo
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import com.lunacalendar.app.model.reminderKey
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.SeriesScope
import com.lunacalendar.core.changeSeries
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
class ProviderConversionTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val provider = CalendarFixture()
    private lateinit var calendars: SystemCalendars
    private var main = 0L
    private val day = LocalDate.of(2026, 3, 7)
    private val item = Event(title = "Planning", start = day.atTime(9, 30), end = day.atTime(11, 0),
        zoneId = "America/New_York", location = "Room B", notes = "Notes", calendarId = -1,
        categories = listOf("Work", "Annual"), url = "https://example.org/", reminders = listOf(5, 60))

    @Before fun setup() {
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
        calendars = SystemCalendars(app)
        main = calendars.ensureCalendar()
    }

    @After fun close() = provider.db.close()

    @Test fun singleMoveSurvivesLostRepliesAndLeavesFileCleanupToCoordinator() {
        val store = AttachmentStore(app)
        val file = store.store("agenda.txt", "text/plain", "Agenda".byteInputStream())
        val existing = calendars.save(item.copy(calendarId = main))
        provider.failAfterBatch = provider.batches.size + 1
        val added = calendars.insertConvertedEvents(listOf(item.copy(calendarId = main, attachments = listOf(file),
            reminders = item.reminders.reversed()))).single()
        assertNotEquals(existing.id, added.id)
        assertEquals(existing.copy(id = added.id, attachments = listOf(file)), calendars.conversionEvent(added.id))
        provider.failAfterBatch = provider.batches.size + 1
        calendars.removeConvertedEvent(added)
        assertEquals(listOf(existing), calendars.conversionEvents(main))
        assertTrue(calendars.attachmentIds().isEmpty())
        assertArrayEquals("Agenda".toByteArray(), store.read(file))
    }

    @Test fun restoreUsesAssignedIdsForLocalAlertsAndReturnsOnlyProviderRemindersForUndo() {
        val existing = calendars.save(item.copy(calendarId = main))
        val target = calendars.calendars().single()
        provider.db.execSQL("UPDATE calendars SET maxReminders=1 WHERE _id=$main")
        val file = AttachmentStore(app).store("note", "text/plain", "Note".byteInputStream())
        val timed = item.copy(calendarId = main, attachments = listOf(file))
        val allDay = item.copy(calendarId = main, allDay = true, start = day.atStartOfDay(),
            end = day.plusDays(1).atStartOfDay(), reminders = listOf(-540))
        val native = item.copy(calendarId = main, title = "Native", reminders = listOf(30))
        val local = mutableMapOf<String, List<Int>>()
        provider.failAfterBatch = provider.batches.size + 1
        val saved = calendars.insertRestoredEvents(target, listOf(timed, allDay, native)) { local.putAll(it) }

        assertEquals(mapOf(saved[0].reminderKey to timed.reminders, saved[1].reminderKey to allDay.reminders), local)
        assertEquals(listOf(timed.copy(reminders = emptyList()), allDay.copy(reminders = emptyList(), zoneId = "UTC"),
            native), saved.map { it.copy(id = 0) })
        assertEquals(saved, saved.map { calendars.event(it.id) })
        assertEquals(listOf(main), calendars.calendars().map { it.id })
        calendars.undoConvertedEvents(saved)
        assertEquals(listOf(existing), calendars.conversionEvents(main))
        assertTrue(calendars.attachmentIds().isEmpty())
    }

    @Test fun restoreChecksTheManagedCalendarNameAndOwnerInTheWriteBatch() {
        val target = calendars.calendars().single()
        val drafts = listOf(item.copy(calendarId = main))
        provider.beforeBatch = { provider.db.execSQL("UPDATE calendars SET calendar_displayName='Other'") }
        assertThrows(OperationApplicationException::class.java) {
            calendars.insertRestoredEvents(target, drafts) { fail() }
        }
        val renamed = calendars.calendars().single()
        provider.beforeBatch = { provider.db.execSQL("UPDATE calendars SET ownerAccount='Other'") }
        assertThrows(OperationApplicationException::class.java) {
            calendars.insertRestoredEvents(renamed, drafts) { fail() }
        }
        assertEquals(0, calendars.mergeEventCount(main))
    }

    @Test fun restoreRevertsOnlyNewRowsIfLocalReminderStorageFails() {
        val id = calendars.importCalendar("Travel", -1, listOf(item))
        val existing = calendars.conversionEvents(id)
        val target = calendars.calendars().single { it.id == id }
        val draft = item.copy(calendarId = id, allDay = true, start = day.atStartOfDay(),
            end = day.plusDays(1).atStartOfDay(), reminders = listOf(-540, 1440))
        val failure = assertThrows(IllegalStateException::class.java) {
            calendars.insertRestoredEvents(target, listOf(draft)) { error("Reminder storage failed") }
        }
        assertEquals("Reminder storage failed", failure.message)
        assertEquals(existing, calendars.conversionEvents(id))
    }

    @Test fun mergingIntoAPopulatedCalendarChecksOnlyNewRowsAndUndoesOnlyNewIds() {
        val file = AttachmentStore(app).store("memo", "text/plain", "Memo".byteInputStream())
        val existing = calendars.save(item.copy(calendarId = main))
        val unsupported = calendars.save(existing.copy(id = 0, title = "Native"))
        provider.db.execSQL("UPDATE events SET rrule='FREQ=HOURLY' WHERE _id=${unsupported.id}")
        val drafts = List(1_020) { n ->
            item.copy(calendarId = main, title = if (n % 4 == 0) item.title else "Session $n",
                reminders = if (n % 5 == 1) emptyList() else listOf(60, 5),
                attachments = if (n == 55) listOf(file) else emptyList(), categories = listOf("Session $n"))
        }
        val start = provider.batches.size
        provider.failAfterBatch = start + 2
        val inserted = calendars.insertConvertedEvents(drafts)
        assertTrue(provider.batches.size - start in 2..40)
        assertEquals(drafts.map { it.copy(reminders = it.reminders.sorted()) }, inserted.map { it.copy(id = 0) })
        assertEquals(1_020, inserted.map { it.id }.distinct().size)
        assertEquals(1_022, calendars.mergeEventCount(main))
        assertEquals(inserted[55], calendars.event(inserted[55].id))
        assertEquals(setOf(file.id), calendars.attachmentIds())

        val after = calendars.save(existing.copy(id = 0))
        provider.failAfterBatch = provider.batches.size + 1
        calendars.undoConvertedEvents(inserted)
        assertEquals(3, calendars.mergeEventCount(main))
        assertEquals(existing, calendars.event(existing.id))
        assertEquals(after, calendars.event(after.id))
        assertEquals(Repeat.CUSTOM, calendars.event(unsupported.id)?.repeat)
        assertTrue(calendars.attachmentIds().isEmpty())
        assertArrayEquals("Memo".toByteArray(), AttachmentStore(app).read(file))
        assertTrue(provider.batches.all { it <= 160 })
    }

    @Test fun failedLaterBatchRollsBackPriorBatchesAndRetainsExistingRows() {
        val existing = calendars.save(item.copy(calendarId = main))
        provider.db.execSQL("""CREATE TRIGGER fail_late BEFORE INSERT ON events WHEN NEW.title = 'Stop'
            BEGIN SELECT RAISE(ABORT, 'Rejected'); END""")
        val drafts = List(201) { n -> item.copy(calendarId = main, title = if (n == 200) "Stop" else item.title) }
        assertThrows(android.database.sqlite.SQLiteConstraintException::class.java) {
            calendars.insertConvertedEvents(drafts)
        }
        assertEquals(listOf(existing), calendars.conversionEvents(main))
        assertEquals(mapOf("Annual" to 1, "Work" to 1), calendars.calendars().single().categoryCounts)
    }

    @Test fun failedRollbackLeavesAConcurrentlyEditedRowInPlace() {
        val saved = calendars.insertConvertedEvents(List(2) { item.copy(calendarId = main) })
        val edited = saved.last()
        provider.beforeBatch = {
            provider.db.execSQL("UPDATE events SET title='Updated' WHERE _id=${edited.id}")
        }
        assertThrows(ProviderConversionUncertainException::class.java) { calendars.undoConvertedEvents(saved) }
        assertEquals(saved.first(), calendars.event(saved.first().id))
        assertEquals(edited.copy(title = "Updated"), calendars.event(edited.id))
        provider.beforeBatch = null
        assertThrows(ProviderConversionUncertainException::class.java) { calendars.undoConvertedEvents(saved) }
        assertEquals(2, calendars.mergeEventCount(main))
    }

    @Test fun ambiguousLostReplyNeverDeletesOrClaimsAnotherAppsNewEvent() {
        val existing = calendars.save(item.copy(calendarId = main))
        provider.beforeBatch = {
            provider.db.execSQL("INSERT INTO events (calendar_id,title) VALUES ($main,'Other app')")
        }
        provider.failAfterBatch = provider.batches.size + 1
        assertThrows(ProviderConversionUncertainException::class.java) {
            calendars.insertConvertedEvents(List(2) { item.copy(calendarId = main) })
        }
        assertEquals(4, calendars.mergeEventCount(main))
        assertEquals(existing, calendars.event(existing.id))
        assertEquals(1, calendars.calendars().single().categoryCounts["Annual"])
    }

    @Test fun movingOneOccurrenceKeepsTheRestOfTheSeriesIncludingItsAttachments() {
        val store = AttachmentStore(app)
        val file = store.store("agenda.txt", "text/plain", "Agenda".byteInputStream())
        val series = calendars.insertConvertedEvents(listOf(item.copy(calendarId = main, repeat = Repeat.WEEKLY,
            attachments = listOf(file)))).single()
        val remaining = series.changeSeries(day.plusWeeks(2), null, SeriesScope.THIS).single()
        provider.failAfterBatch = provider.batches.size + 1
        calendars.removeConvertedEvent(series, remaining)
        assertEquals(remaining, calendars.conversionEvent(series.id))
        assertArrayEquals("Agenda".toByteArray(), store.read(file))
        assertThrows(IllegalStateException::class.java) { calendars.removeConvertedEvent(series) }
        calendars.removeConvertedEvent(remaining)
        assertEquals(emptyList<Event>(), calendars.conversionEvents(main))
    }

    @Test fun partialMoveCannotOverwriteARecentProviderEdit() {
        val series = calendars.save(item.copy(calendarId = main, repeat = Repeat.WEEKLY))
        val remaining = series.changeSeries(day.plusWeeks(2), null, SeriesScope.PAST).single()
        provider.beforeBatch = {
            provider.db.execSQL("UPDATE events SET title='Updated' WHERE _id=${series.id}")
        }
        assertThrows(android.content.OperationApplicationException::class.java) {
            calendars.removeConvertedEvent(series, remaining)
        }
        assertEquals(series.copy(title = "Updated"), calendars.event(series.id))
    }

    @Test fun largeCalendarRemovalIsOneCheckedTransactionAndLeavesTheDefaultCalendarAlone() {
        val id = calendars.importConvertedCalendar("School", -1, List(1_020) { item.copy(title = "Session $it") })
        val snapshot = calendars.conversionEvents(id)
        assertEquals(1_020, snapshot.size)
        val count = provider.batches.size
        provider.failAfterBatch = count + 1
        calendars.removeConvertedCalendar(id, snapshot, removeSource = true)
        assertEquals(count + 1, provider.batches.size)
        assertEquals(main, calendars.calendars().single().id)
        assertEquals(0, calendars.mergeEventCount(id))
    }

    @Test fun inboundCalendarVerifiesNativeAndAppOnlyRemindersSeparately() {
        val allDay = item.copy(title = "Holiday", allDay = true, start = day.atStartOfDay(),
            end = day.plusDays(1).atStartOfDay(), reminders = listOf(-540, 1440))
        var local = emptyMap<String, List<Int>>()
        val id = calendars.importConvertedCalendar("School", -1, listOf(item, allDay)) { local = it }
        val events = calendars.conversionEvents(id)
        val timed = events.single { !it.allDay }
        val holiday = events.single { it.allDay }
        assertEquals(item.copy(id = timed.id, calendarId = id), timed)
        assertEquals(allDay.copy(id = holiday.id, calendarId = id, zoneId = "UTC", reminders = emptyList()), holiday)
        assertEquals(mapOf(holiday.reminderKey to allDay.reminders), local)
    }

    @Test fun aProviderDroppingFieldsOnWriteLeavesNoPartialDestination() {
        provider.db.execSQL("""CREATE TRIGGER truncate_notes AFTER INSERT ON events BEGIN
            UPDATE events SET description='' WHERE _id=NEW._id;
        END""")
        assertThrows(IllegalStateException::class.java) {
            calendars.importConvertedCalendar("School", -1, listOf(item))
        }
        assertThrows(IllegalStateException::class.java) {
            calendars.insertConvertedEvents(listOf(item.copy(calendarId = main))).single()
        }
        assertEquals(main, calendars.calendars().single().id)
        assertEquals(0, calendars.mergeEventCount(main))
        assertTrue(calendars.calendars().single().categoryCounts.isEmpty())
    }

    @Test fun writableExternalCalendarCanBeEmptiedButNeverDeleted() {
        provider.db.execSQL("UPDATE calendars SET account_name='external' WHERE _id=$main")
        val saved = calendars.save(item.copy(calendarId = main))
        val snapshot = calendars.conversionEvents(main)
        assertEquals(listOf(saved), snapshot)
        assertThrows(IllegalArgumentException::class.java) {
            calendars.removeConvertedCalendar(main, snapshot, removeSource = true)
        }
        calendars.removeConvertedCalendar(main, snapshot, removeSource = false)
        assertEquals(main, calendars.calendars().single().id)
        assertTrue(calendars.calendars().single().categoryCounts.isEmpty())
        assertEquals(0, calendars.mergeEventCount(main))
    }

    @Test fun unsupportedDetailsCancelledRowsOrInaccessibleSourcesAbortBeforeCopying() {
        val saved = calendars.save(item.copy(calendarId = main))
        for (sql in listOf(
            "UPDATE calendars SET calendar_access_level=200",
            "UPDATE calendars SET sync_events=0",
            "UPDATE calendars SET account_type='remote'",
            "UPDATE events SET eventStatus=${Events.STATUS_CANCELED}",
            "UPDATE events SET availability=${Events.AVAILABILITY_FREE}",
            "UPDATE events SET hasExtendedProperties=1",
            "INSERT INTO attendees(event_id) VALUES (${saved.id})",
        )) {
            provider.db.beginTransaction()
            try {
                provider.db.execSQL(sql)
                assertThrows(sql, UnsupportedCalendarExportException::class.java) { calendars.conversionEvents(main) }
                assertThrows(sql, UnsupportedCalendarExportException::class.java) { calendars.conversionEvent(saved.id) }
            } finally {
                provider.db.endTransaction()
            }
        }
        assertEquals(saved, calendars.event(saved.id))
    }

    @Test fun changedEventsAndLastMomentCalendarMembershipChangesLeaveTheSourceIntact() {
        val id = calendars.importCalendar("School", -1, listOf(item))
        val old = calendars.conversionEvents(id)
        val edited = calendars.save(old.single().copy(notes = "Updated"))
        assertThrows(IllegalStateException::class.java) {
            calendars.removeConvertedCalendar(id, old, removeSource = true)
        }
        val snapshot = calendars.conversionEvents(id)
        provider.beforeBatch = {
            provider.db.execSQL("INSERT INTO events (calendar_id,title) VALUES ($id,'New')")
        }
        assertThrows(Exception::class.java) {
            calendars.removeConvertedCalendar(id, snapshot, removeSource = true)
        }
        assertEquals(edited, calendars.event(edited.id))
        assertEquals(2, calendars.mergeEventCount(id))
    }
}
