package com.lunacalendar.app.storage

import android.content.Context
import android.content.pm.ProviderInfo
import android.provider.CalendarContract
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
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
class BulkCategoriesTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val provider = CalendarFixture()
    private lateinit var calendars: SystemCalendars
    private val day = LocalDate.of(2026, 3, 5)
    private val event = Event(title = "Planning", start = day.atTime(9, 0), end = day.atTime(10, 0),
        zoneId = "America/New_York", reminders = listOf(5, 20), categories = listOf("Work"),
        url = "https://example.org", color = 0xffaabbcc.toInt(), location = "Office", notes = "Notes")
    private var id = 0L

    @Before fun prepare() {
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
        calendars = SystemCalendars(app)
        id = calendars.ensureCalendar()
    }

    @After fun close() = provider.db.close()

    private fun external(eventId: Long) {
        provider.db.execSQL("""INSERT INTO events (_id, calendar_id, title, dtstart, dtend, allDay, eventTimezone)
            VALUES ($eventId, $id, 'External', 100000, 200000, 0, 'UTC')""")
    }

    private fun counts() = calendars.calendars().single { it.id == id }.categoryCounts

    @Test fun hiddenCalendarIncludesAllStoredRowsOnceEvenForUnsupportedRulesAndExceptions() {
        val series = calendars.save(event.copy(calendarId = id, repeat = Repeat.DAILY))
        val exception = calendars.save(event.copy(calendarId = id, categories = listOf("Leave")))
        val deleted = calendars.save(event.copy(calendarId = id, categories = listOf("Deleted")))
        provider.db.execSQL("UPDATE calendars SET visible=0")
        provider.db.execSQL("UPDATE events SET deleted=1 WHERE _id=${deleted.id}")
        provider.db.execSQL("UPDATE events SET rrule='FREQ=HOURLY' WHERE _id=${series.id}")
        provider.db.execSQL("UPDATE events SET original_id=${series.id},eventStatus=2 WHERE _id=${exception.id}")
        provider.instance(series.id, 100, 200)
        provider.instance(series.id, 300, 400)
        external(900)
        external(901)
        val before = calendars.categorySnapshot(id)
        assertEquals(mapOf(series.id to series.categories, exception.id to exception.categories,
            900L to emptyList(), 901L to emptyList()), before)
        val updates = mapOf(series.id to listOf("Shift"), exception.id to emptyList(), 900L to listOf("Other"))
        val batches = provider.batches.size
        calendars.editCategories(id, before, updates)
        assertEquals(batches, provider.batches.size)
        assertEquals(before + updates, calendars.categorySnapshot(id))
        assertEquals(mapOf("Shift" to 1, "Other" to 1, "" to 2), counts())
        val external = checkNotNull(calendars.event(900))
        assertEquals(listOf("Other"), external.categories)
        assertEquals("External", external.title)
        assertEquals("", external.url)
        assertTrue(external.attachments.isEmpty())
        calendars.editCategories(id, before + updates, mapOf(series.id to emptyList(), 900L to emptyList()))
        assertTrue(counts().isEmpty())
        assertTrue(SystemCalendars(app).calendars().single().categoryCounts.isEmpty())
    }

    @Test fun changesOnlyCategoriesAndLeavesOtherCalendarsAndAttachmentsUntouched() {
        val store = AttachmentStore(app)
        val file = store.store("Notes.txt", "text/plain", "Notes".byteInputStream())
        val saved = calendars.save(event.copy(calendarId = id, repeat = Repeat.WEEKLY, attachments = listOf(file)))
        val other = calendars.importCalendar("School", -1, listOf(event.copy(calendarId = -1)))
        val original = calendars.exportEvents(other).single()
        assertEquals(mapOf("Work" to 1), counts())
        val updated = listOf("School", "Work")
        calendars.editCategories(id, calendars.categorySnapshot(id), mapOf(saved.id to updated))
        assertEquals(mapOf("School" to 1, "Work" to 1), counts())
        assertEquals(saved.copy(categories = updated), calendars.event(saved.id))
        assertArrayEquals("Notes".toByteArray(), store.read(file))
        assertEquals(original, calendars.event(original.id))
        calendars.editCategories(other, calendars.categorySnapshot(other), mapOf(original.id to emptyList()))
        assertEquals(original.copy(categories = emptyList()), calendars.event(original.id))
        assertEquals(saved.copy(categories = updated), calendars.event(saved.id))
    }

    @Test fun stalePreviewRejectsChangedLabelsOrNewMembershipEvenWithTheSameTotalCount() {
        val saved = calendars.save(event.copy(calendarId = id))
        val another = calendars.save(event.copy(calendarId = id))
        val before = calendars.categorySnapshot(id)
        val changes = mapOf(saved.id to listOf("New"))
        calendars.save(another.copy(categories = listOf("Updated")), another)
        assertThrows(IllegalStateException::class.java) { calendars.editCategories(id, before, changes) }
        val current = calendars.categorySnapshot(id)
        provider.db.execSQL("DELETE FROM events WHERE _id=${another.id}")
        external(500)
        assertThrows(IllegalStateException::class.java) { calendars.editCategories(id, current, changes) }
        assertEquals(saved, calendars.event(saved.id))
    }

    @Test fun rejectsInvalidLabelsIdsAndLossOfAccess() {
        val saved = calendars.save(event.copy(calendarId = id))
        val before = calendars.categorySnapshot(id)
        for (labels in listOf(listOf(" "), listOf(" Bad"), listOf("A", "A"), listOf("a\u0000b"),
            List(1_025) { "Label $it" }, listOf("a".repeat(65_537)))) {
            assertThrows(IllegalArgumentException::class.java) {
                calendars.editCategories(id, before, mapOf(saved.id to labels))
            }
        }
        assertThrows(IllegalArgumentException::class.java) { calendars.categorySnapshot(-1) }
        assertThrows(IllegalArgumentException::class.java) {
            calendars.editCategories(id, before, mapOf(99L to listOf("Foreign")))
        }
        val changes = mapOf(saved.id to listOf("Replacement"))
        for (condition in listOf("calendar_access_level=200", "calendar_access_level=700,sync_events=0",
            "sync_events=1,account_type='remote'")) {
            provider.db.execSQL("UPDATE calendars SET $condition")
            assertThrows(IllegalStateException::class.java) { calendars.categorySnapshot(id) }
            assertThrows(IllegalStateException::class.java) { calendars.editCategories(id, before, changes) }
        }
        provider.db.execSQL("UPDATE calendars SET account_type='LOCAL'")
        assertEquals(before, calendars.categorySnapshot(id))
    }

    @Test fun membershipChangeDuringCommitRollsBackBothUpdatesAndInserts() {
        calendars.save(event.copy(calendarId = id))
        external(99)
        val before = calendars.categorySnapshot(id)
        EventDetails(app).use { details ->
            var checks = 0
            assertThrows(IllegalStateException::class.java) {
                details.editCategories(id, before, before.mapValues { listOf("New") }) {
                    if (++checks == 1) before.keys else emptySet()
                }
            }
            assertEquals(2, checks)
        }
        assertEquals(before, calendars.categorySnapshot(id))
    }

    @Test fun refreshIncludesExternalAdditionsAndIgnoresDeletedCalendarsAndEvents() {
        val saved = calendars.save(event.copy(calendarId = id))
        val other = calendars.importCalendar("Other", -1, listOf(event.copy(calendarId = -1)))
        assertEquals(mapOf("Work" to 1), counts())
        external(99)
        provider.db.execSQL("DELETE FROM calendars WHERE _id=$other")
        calendars.invalidateCategoryCounts()
        assertEquals(mapOf("Work" to 1, "" to 1), calendars.calendars().single().categoryCounts)
        provider.db.execSQL("DELETE FROM events WHERE _id=${saved.id}")
        calendars.invalidateCategoryCounts()
        assertTrue(counts().isEmpty())
        assertEquals(mapOf(99L to emptyList<String>()), calendars.categorySnapshot(id))
    }

    @Test fun worksAcrossMoreRowsThanTheSqlArgumentLimit() {
        provider.db.execSQL("""WITH RECURSIVE ids(id) AS (SELECT 1 UNION ALL SELECT id+1 FROM ids WHERE id<1200)
            INSERT INTO events (_id, calendar_id) SELECT id,$id FROM ids""")
        val before = calendars.categorySnapshot(id)
        assertEquals(1_200, before.size)
        calendars.editCategories(id, before, before.mapValues { listOf("New") })
        assertEquals(mapOf("New" to 1_200), counts())
    }
}
