package com.lunacalendar.app.storage

import android.content.pm.ProviderInfo
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.RepeatRule
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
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
class SystemCalendarsTest {
    private val provider = CalendarFixture()
    private lateinit var calendars: SystemCalendars
    private val day = LocalDate.of(2026, 3, 7)
    private val appointment = Event(
        title = "Dentist", start = day.atTime(9, 30), end = day.atTime(11, 0),
        location = "Room 2", notes = "Bring notes", zoneId = "America/New_York",
    )

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication()
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
        calendars = SystemCalendars(app)
    }

    @After fun close() = provider.db.close()

    private fun eventIds(calendarId: Long) = provider.db.rawQuery(
        "SELECT _id FROM events WHERE calendar_id=? ORDER BY _id", arrayOf(calendarId.toString()),
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getLong(0)) } }

    @Test fun exportReadsOnlyTheSelectedCalendarsMastersWithOriginalIdsDetailsAndNativeReminders() {
        val id = calendars.ensureCalendar()
        val other = calendars.importCalendar("Other", -1, listOf(appointment.copy(calendarId = -1)))
        provider.db.execSQL("UPDATE events SET exdate = '20260307' WHERE calendar_id = $other")
        assertTrue(calendars.exportEvents(id).isEmpty())
        val file = AttachmentStore(RuntimeEnvironment.getApplication()).store(
            "Agenda.txt", "text/plain", "Agenda".byteInputStream())
        val recurring = calendars.save(appointment.copy(
            calendarId = id, repeat = Repeat.WEEKLY, repeatRule = RepeatRule(interval = 2, weekdays = 33, count = 10),
            color = 0xff987bc2.toInt(), reminders = listOf(0, 45), categories = listOf("Planning", "Team"),
            url = "https://example.org/meeting", attachments = listOf(file),
        ))
        val future = day.plusYears(30)
        val allDay = calendars.save(appointment.copy(
            calendarId = id, allDay = true, zoneId = "UTC", start = future.atStartOfDay(),
            end = future.plusDays(3).atStartOfDay(), reminders = listOf(1440),
        ))
        val deleted = calendars.save(appointment.copy(calendarId = id))
        val cancelled = calendars.save(appointment.copy(calendarId = id))
        provider.db.execSQL("UPDATE events SET deleted=1 WHERE _id=${deleted.id}")
        provider.db.execSQL("UPDATE events SET eventStatus=${Events.STATUS_CANCELED} WHERE _id=${cancelled.id}")
        provider.instance(recurring.id, 0, 100)
        provider.instance(recurring.id, 200, 300)
        provider.db.execSQL("UPDATE calendars SET calendar_access_level=${Calendars.CAL_ACCESS_READ} WHERE _id=$id")
        val exported = calendars.exportEvents(id).sortedBy(Event::id)
        assertEquals(listOf(recurring, allDay), exported)
        val drafts = exported.map { it.copy(id = 0, calendarId = -1) }
        val restored = calendars.importCalendar("Restored", -1, drafts)
        assertEquals(drafts, calendars.exportEvents(restored).sortedBy(Event::id).map { it.copy(id = 0, calendarId = -1) })
    }

    @Test fun exportRejectsInaccessibleTargetsInsteadOfWritingEmptyBackups() {
        val id = calendars.ensureCalendar()
        for (invalid in listOf(-1L, 0L, id + 1)) {
            assertThrows(IllegalArgumentException::class.java) { calendars.exportEvents(invalid) }
        }
        for (value in listOf("sync_events=0", "deleted=1", "calendar_access_level=0", "account_type='remote'")) {
            provider.db.execSQL("UPDATE calendars SET sync_events=1, deleted=0, calendar_access_level=700, $value")
            assertThrows(IllegalArgumentException::class.java) { calendars.exportEvents(id) }
        }
    }

    @Test fun oversizedExportsFailInsteadOfTruncatingTheCalendar() {
        val id = calendars.ensureCalendar()
        calendars.save(appointment.copy(calendarId = id))
        provider.db.execSQL("""WITH RECURSIVE count(i) AS (
            VALUES (1) UNION ALL SELECT i+1 FROM count WHERE i<5000
        ) INSERT INTO events (calendar_id, title, dtstart, dtend, allDay, eventTimezone)
            SELECT calendar_id, title, dtstart, dtend, allDay, eventTimezone FROM events CROSS JOIN count""")
        assertThrows(UnsupportedCalendarExportException::class.java) { calendars.exportEvents(id) }
    }

    @Test fun exportFailsOnUnsupportedSchedulesChangedOrCancelledOccurrencesAndUnsupportedAlarms() {
        val id = calendars.ensureCalendar()
        val master = calendars.save(appointment.copy(calendarId = id, repeat = Repeat.DAILY))
        val second = calendars.save(appointment.copy(calendarId = id, reminders = listOf(5)))
        for (change in listOf("rrule='FREQ=HOURLY'", "exdate='20260307'", "original_id=${master.id}",
            "original_sync_id='external', eventStatus=${Events.STATUS_CANCELED}",
            "originalInstanceTime=0, eventStatus=${Events.STATUS_CANCELED}", "eventTimezone='Invalid/Timezone'",
            "dtstart=NULL", "dtend=dtstart")) {
            provider.db.beginTransaction()
            try {
                provider.db.execSQL("UPDATE events SET $change WHERE _id=${second.id}")
                assertThrows(change, UnsupportedCalendarExportException::class.java) { calendars.exportEvents(id) }
            } finally {
                provider.db.endTransaction()
            }
        }
        provider.db.execSQL("UPDATE reminders SET method=2")
        assertThrows(UnsupportedCalendarExportException::class.java) { calendars.exportEvents(id) }
    }

    @Test fun attachmentEnumerationRetainsOrdinaryFilesEvenWithoutProviderAccess() {
        val app = RuntimeEnvironment.getApplication()
        val store = AttachmentStore(app)
        val files = List(3) { store.store("File $it", "text/plain", "Text".byteInputStream()) }
        val id = calendars.ensureCalendar()
        calendars.save(appointment.copy(calendarId = id, attachments = files.take(2)))
        val imported = calendars.importCalendar("Other", -1, listOf(
            appointment.copy(calendarId = -1, attachments = files.drop(2))))
        provider.db.execSQL("DELETE FROM calendars WHERE _id = $imported")
        provider.db.execSQL("DROP TABLE calendars")
        assertEquals(files.map { it.id }.toSet(), SystemCalendars(app).attachmentIds())
    }

    @Test fun renamingChangesOnlyTheDisplayNameOfWritableLocalCalendars() {
        val main = calendars.ensureCalendar()
        val imported = calendars.importCalendar("School", -1, listOf(appointment.copy(calendarId = -1)))
        val importedEvent = calendars.exportEvents(imported).single()
        provider.db.execSQL("""INSERT INTO calendars (account_name, account_type, name, calendar_access_level)
            VALUES ('other', 'LOCAL', 'work', 500)""")
        val other = calendars.calendars().single { !it.managed }.id
        fun identities() = provider.db.rawQuery("SELECT _id,name,cal_sync10 FROM calendars ORDER BY _id", null).use {
            buildList { while (it.moveToNext()) add(Triple(it.getLong(0), it.getString(1), it.getString(2))) }
        }
        val before = identities()
        calendars.renameCalendar(main, "  Home  ")
        calendars.renameCalendar(imported, "Classes")
        calendars.renameCalendar(other, "Office")
        assertEquals(before, identities())
        assertEquals(main, calendars.ensureCalendar())
        assertEquals(mapOf(main to "Home", imported to "Classes", other to "Office"),
            calendars.calendars().associate { it.id to it.name })
        assertEquals(importedEvent, calendars.exportEvents(imported).single())
        calendars.deleteImportedCalendar(imported)
        assertFalse(calendars.calendars().any { it.id == imported })
    }

    @Test fun renamingRejectsInvalidNamesAndIneligibleCalendars() {
        val id = calendars.ensureCalendar()
        for (label in listOf("  ", "bad\nname", "a".repeat(121))) {
            assertThrows(IllegalArgumentException::class.java) { calendars.renameCalendar(id, label) }
        }
        for (value in listOf("sync_events=0", "deleted=1", "calendar_access_level=200", "account_type='remote'")) {
            provider.db.execSQL("UPDATE calendars SET sync_events=1, deleted=0, calendar_access_level=700, $value")
            assertThrows(NoSuchElementException::class.java) { calendars.renameCalendar(id, "Unexpected") }
        }
        provider.db.rawQuery("SELECT calendar_displayName FROM calendars", null).use {
            assertTrue(it.moveToFirst())
            assertEquals("Luna Calendar", it.getString(0))
        }
    }

    @Test fun importingBeforeSetupKeepsTheDefaultSeparateAndEventOverridesEditable() {
        val color = 0xff589464.toInt()
        val custom = appointment.copy(calendarId = -1, color = 0xffb63456.toInt(),
            repeat = Repeat.WEEKLY, repeatUntil = day.plusWeeks(4), reminders = listOf(10, 60))
        val ordinary = appointment.copy(calendarId = -1, title = "Lunch")
        val imported = calendars.importCalendar("Luna Calendar", color, listOf(custom, ordinary))
        val main = calendars.ensureCalendar()
        val second = calendars.importCalendar("Luna Calendar", color, listOf(ordinary))
        val available = calendars.calendars()
        assertEquals(main, available.first().id)
        assertFalse(available.first().imported)
        assertEquals(setOf(imported, second), available.filter { it.imported }.map { it.id }.toSet())
        assertTrue(available.filter { it.imported }.all { it.managed && it.writable && it.color == color })
        assertEquals(main, calendars.ensureCalendar())
        provider.db.rawQuery("SELECT visible, calendar_displayName FROM calendars WHERE _id=?",
            arrayOf(imported.toString())).use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
            assertEquals("Luna Calendar", it.getString(1))
        }
        val (firstId, lastId) = eventIds(imported)
        val original = checkNotNull(calendars.event(firstId))
        assertEquals(custom.copy(id = firstId, calendarId = imported), original)
        assertEquals(ordinary.copy(id = lastId, calendarId = imported), calendars.event(lastId))
        val changed = calendars.save(original.copy(color = null, reminders = emptyList()), original)
        assertEquals(changed, calendars.event(firstId))
        assertThrows(IllegalStateException::class.java) { calendars.deleteImportedCalendar(main) }
        calendars.deleteImportedCalendar(imported)
        assertEquals(listOf(main, second), calendars.calendars().map { it.id })
        assertTrue(eventIds(imported).isEmpty())
        assertEquals(ordinary.title, calendars.event(eventIds(second).single())?.title)
    }

    @Test fun largeImportsBoundBatchesAndKeepReminderBackReferencesLocalToEachBatch() {
        val rows = List(200) { index ->
            appointment.copy(calendarId = -1, title = "Entry $index", reminders = listOf(index, index + 300),
                categories = listOf("Label " + index % 4), url = "https://example.org/$index",
                notes = if (index < 3) "á".repeat(80_000) else "")
        }
        val imported = calendars.importCalendar("Roster", 0xff979592.toInt(), rows)
        assertTrue(provider.batches.size > 3)
        assertTrue(provider.batches.all { it <= 160 })
        assertTrue(provider.lastBatch.all {
            it.getQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER) == "true" &&
                it.getQueryParameter(Calendars.ACCOUNT_TYPE) == CalendarContract.ACCOUNT_TYPE_LOCAL
        })
        val ids = eventIds(imported)
        assertEquals(rows.size, ids.size)
        assertEquals((0..3).associate { "Label $it" to 50 }, calendars.calendars().single().categoryCounts)
        for (index in listOf(0, 1, 2, 3, 58, 102, 160, 199)) {
            val saved = checkNotNull(calendars.event(ids[index]))
            assertEquals(rows[index].categories, saved.categories)
            assertEquals(rows[index].url, saved.url)
        }
        provider.db.rawQuery("SELECT event_id, minutes FROM reminders ORDER BY event_id, minutes", null).use { alarms ->
            for ((index, id) in ids.withIndex()) {
                for (minutes in rows[index].reminders) {
                    assertTrue(alarms.moveToNext())
                    assertEquals(id, alarms.getLong(0))
                    assertEquals(minutes, alarms.getInt(1))
                }
            }
            assertFalse(alarms.moveToNext())
        }
    }

    @Test fun importedLocalAlertsUseActualProviderIdsAndSuppressTheEntireMixedSetAcrossBatches() {
        val existing = calendars.ensureCalendar()
        provider.db.execSQL("INSERT INTO events (_id, calendar_id, title) VALUES (73, ?, 'Existing')", arrayOf(existing))
        val timed = appointment.copy(calendarId = -1)
        val allDay = timed.copy(allDay = true, start = day.atStartOfDay(), end = day.plusDays(1).atStartOfDay())
        val drafts = List(408) { index ->
            val draft = when (index % 6) {
                0 -> allDay.copy(reminders = listOf(-540, 0, 900, 1440))
                1 -> timed.copy(reminders = listOf(index, index + 300, index + 600))
                2 -> allDay.copy(reminders = listOf(index + 1))
                3 -> allDay.copy(reminders = listOf(0, 1440, 2880))
                4 -> allDay.copy(reminders = listOf(-1439, -index, 0))
                else -> timed
            }
            draft.copy(title = "Row $index", notes = if (index < 4) "á".repeat(80_000) else "")
        }
        val reports = mutableListOf<Map<String, List<Int>>>()
        val calendar = calendars.importCalendar("Vacation", -1, drafts) { entries ->
            provider.db.rawQuery("SELECT COUNT(*) FROM events WHERE calendar_id != ?", arrayOf(existing.toString())).use {
                assertTrue(it.moveToFirst())
                assertEquals(drafts.size, it.getInt(0))
            }
            reports.add(entries)
        }
        assertTrue(provider.batches.size > 3)
        val ids = eventIds(calendar)
        assertEquals(drafts.size, ids.size)
        val local = mutableMapOf<String, List<Int>>()
        val native = mutableListOf<Pair<Long, Int>>()
        ids.forEachIndexed { index, id ->
            val times = drafts[index].reminders
            if (index % 2 == 0) local["$calendar:$id"] = times
            else times.forEach { native.add(id to it) }
        }
        assertEquals(local, reports.single())
        val alarms = provider.db.rawQuery("SELECT event_id, minutes FROM reminders ORDER BY event_id, minutes", null)
        alarms.use {
            for ((id, minutes) in native) {
                assertTrue(it.moveToNext())
                assertEquals(id, it.getLong(0))
                assertEquals(minutes, it.getInt(1))
            }
            assertFalse(it.moveToNext())
        }
    }

    @Test fun localAlertDecisionsAndValidationRespectEventTypeAndProviderCapacity() {
        val allDay = appointment.copy(calendarId = -1, allDay = true, start = day.atStartOfDay(),
            end = day.plusDays(1).atStartOfDay())
        assertFalse(allDay.needsLocalReminders(0))
        assertFalse(allDay.copy(reminders = listOf(0, 1440)).needsLocalReminders(2))
        assertTrue(allDay.copy(reminders = listOf(-540)).needsLocalReminders(25))
        assertTrue(allDay.copy(reminders = listOf(900)).needsLocalReminders(25))
        assertTrue(appointment.copy(reminders = listOf(0, 900)).needsLocalReminders(1))
        assertFalse(appointment.copy(reminders = listOf(0, 900)).needsLocalReminders(2))
        val reports = mutableListOf<Map<String, List<Int>>>()
        for (times in listOf(listOf(-1440), listOf(-1, -1), (1..26).toList())) {
            assertThrows(IllegalArgumentException::class.java) {
                calendars.importCalendar("Invalid", -1, listOf(allDay.copy(reminders = times))) { reports.add(it) }
            }
        }
        assertTrue(reports.isEmpty())
        assertTrue(calendars.calendars().isEmpty())
        val id = calendars.importCalendar("Plain", -1, listOf(allDay.copy(reminders = listOf(1440)))) { reports.add(it) }
        assertTrue(reports.single().isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            calendars.save(allDay.copy(calendarId = id, reminders = listOf(-1)))
        }
    }

    @Test fun failedMultiBatchImportNeverReportsPartialLocalAlerts() {
        val event = appointment.copy(calendarId = -1, allDay = true, start = day.atStartOfDay(),
            end = day.plusDays(1).atStartOfDay(), reminders = listOf(-540, 900))
        provider.failAfterBatch = 2
        var calls = 0
        assertThrows(IllegalStateException::class.java) {
            calendars.importCalendar("Failed", -1, List(380) { event }) { calls++ }
        }
        assertEquals(0, calls)
        assertTrue(calendars.calendars().isEmpty())
        assertThrows(IllegalStateException::class.java) {
            calendars.importCalendar("Cancelled", -1, listOf(event)) { calls++; error("Could not store local alerts") }
        }
        assertEquals(1, calls)
        assertTrue(calendars.calendars().isEmpty())
    }

    @Test fun lostBatchOrInsertReplyRollsBackOnlyTheNewCalendarIncludingItsAlarms() {
        val main = calendars.ensureCalendar()
        val existing = calendars.save(appointment.copy(calendarId = main, reminders = listOf(1)))
        val draft = appointment.copy(calendarId = -1, reminders = listOf(15))
        val original = calendars.importCalendar("Roster", -1, listOf(draft))
        val before = calendars.calendars()
        val previous = eventIds(original)
        provider.failAfterBatch = provider.batches.size + 2
        assertThrows(IllegalStateException::class.java) {
            calendars.importCalendar("Roster", -1, List(250) { draft })
        }
        assertEquals(before, calendars.calendars())
        provider.failInsertReply = true
        assertThrows(IllegalStateException::class.java) { calendars.importCalendar("Roster", -1, listOf(draft)) }
        assertEquals(before, calendars.calendars())
        assertEquals(existing, calendars.event(existing.id))
        assertEquals(previous, eventIds(original))
        provider.db.rawQuery("SELECT COUNT(*) FROM reminders", null).use {
            assertTrue(it.moveToFirst())
            assertEquals(2, it.getInt(0))
        }
    }

    @Test fun importRejectsEncryptedOrExistingRecordsAndOversizedFiles() {
        val regular = calendars.ensureCalendar()
        val draft = appointment.copy(calendarId = -1)
        for (invalid in listOf(appointment, appointment.copy(calendarId = regular), draft.copy(id = 9),
            draft.copy(reminders = listOf(-1)), draft.copy(repeat = Repeat.CUSTOM))) {
            assertThrows(IllegalArgumentException::class.java) { calendars.importCalendar("Roster", -1, listOf(invalid)) }
        }
        assertThrows(IllegalArgumentException::class.java) { calendars.importCalendar("Roster", -1, List(5001) { draft }) }
        assertEquals(regular, calendars.calendars().single().id)
        assertTrue(eventIds(regular).isEmpty())
    }

    @Test fun removalRechecksOwnershipOnTheProviderAtDeleteTime() {
        val id = calendars.importCalendar("Imported", -1, listOf(appointment.copy(calendarId = -1)))
        provider.beforeCalendarDelete = { provider.db.execSQL("UPDATE calendars SET ownerAccount='other' WHERE _id=$id") }
        assertThrows(IllegalStateException::class.java) { calendars.deleteImportedCalendar(id) }
        assertFalse(calendars.calendars().single().imported)
        assertThrows(IllegalStateException::class.java) { calendars.deleteImportedCalendar(id) }
        assertEquals(appointment.title, calendars.event(eventIds(id).single())?.title)
    }

    @Test fun restoresDisabledLunaCalendarAndDoesNotPromoteReadOnlyRows() {
        val id = calendars.ensureCalendar()
        provider.db.execSQL("UPDATE calendars SET sync_events=0")
        assertTrue(calendars.calendars().isEmpty())
        assertEquals(id, calendars.ensureCalendar())
        assertTrue(calendars.calendars().single().writable)
        provider.db.execSQL("UPDATE calendars SET calendar_access_level=200")
        val replacement = calendars.ensureCalendar()
        assertNotEquals(id, replacement)
        assertEquals(replacement, calendars.ensureCalendar())
        assertEquals(id, calendars.calendars().single { !it.writable }.id)
        assertEquals(replacement, calendars.calendars().single { it.writable }.id)
    }

    @Test fun createsOneLocalCalendarAndRoundTripsSeriesAndAlarms() {
        assertTrue(calendars.calendars().isEmpty())
        val id = calendars.ensureCalendar()
        assertEquals(id, calendars.ensureCalendar())
        assertTrue(calendars.calendars().single().writable)
        val last = day.plusWeeks(3)
        val event = calendars.save(appointment.copy(
            calendarId = id, repeat = Repeat.WEEKLY, repeatUntil = last, reminders = (1..25).toList(),
        ))
        assertTrue(provider.lastBatch.all {
            it.getQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER) == "true" &&
                it.getQueryParameter(Calendars.ACCOUNT_TYPE) == CalendarContract.ACCOUNT_TYPE_LOCAL
        })
        assertEquals(event, calendars.event(event.id))
        provider.db.rawQuery("SELECT duration, dtend, rrule FROM events", null).use {
            assertTrue(it.moveToFirst())
            assertEquals("PT5400S", it.getString(0))
            assertTrue(it.isNull(1))
            assertEquals("FREQ=WEEKLY;UNTIL=20260329T035959Z", it.getString(2))
        }
        val one = calendars.save(event.copy(
            title = "Moved", repeat = Repeat.NONE, repeatUntil = null, reminders = listOf(0),
        ), event)
        assertEquals(one, calendars.event(one.id))
        val silent = calendars.save(one.copy(reminders = emptyList()), one)
        assertEquals(silent, calendars.event(one.id))
        calendars.delete(one.id, silent)
        assertNull(calendars.event(one.id))
    }

    @Test fun editsOtherLocalCalendarsAsAnAppAndRespectsReminderLimits() {
        provider.db.execSQL("""INSERT INTO calendars (account_name, account_type, calendar_access_level, maxReminders)
            VALUES ('Another calendar', 'LOCAL', 700, 1)""")
        val local = calendars.calendars().single()
        val draft = appointment.copy(calendarId = local.id)
        assertThrows(IllegalArgumentException::class.java) {
            calendars.save(draft.copy(reminders = listOf(1, 2)))
        }
        val saved = calendars.save(draft.copy(reminders = listOf(15)))
        assertTrue(provider.lastBatch.all { it.getQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER) == null })
        assertEquals(saved, calendars.event(saved.id))
    }

    @Test fun customColorsRoundTripAndUnrelatedEditsPreserveExternalPaletteKeys() {
        provider.db.execSQL("""INSERT INTO calendars (account_name, account_type, calendar_access_level, calendar_color)
            VALUES ('Other', 'LOCAL', 700, -16711165)""")
        val local = calendars.calendars().single()
        val blue = 0xff3366cc.toInt()
        val green = 0xff3b836e.toInt()
        val colored = calendars.save(appointment.copy(calendarId = local.id, color = blue))
        val other = calendars.save(appointment.copy(calendarId = local.id, title = "Elsewhere", color = green))
        val zone = ZoneId.of(colored.zoneId)
        provider.instance(colored.id, colored.start.atZone(zone).toInstant().toEpochMilli(),
            colored.end.atZone(zone).toInstant().toEpochMilli())
        fun shown() = calendars.occurrences(day, day.plusDays(1), zone).single()
        assertEquals(colored, shown())
        assertEquals(colored, calendars.event(colored.id))
        provider.db.execSQL("UPDATE events SET eventColor_index='palette'")
        fun key() = provider.db.rawQuery("SELECT eventColor_index FROM events WHERE _id=?",
            arrayOf(colored.id.toString())).use { assertTrue(it.moveToFirst()); it.getString(0) }
        val renamed = calendars.save(colored.copy(title = "Renamed"), colored)
        assertEquals("palette", key())
        val changed = calendars.save(renamed.copy(color = green), renamed)
        assertNull(key())
        assertEquals(changed, shown())
        assertEquals(changed, calendars.event(colored.id))
        val reset = calendars.save(changed.copy(color = null), changed)
        assertEquals(reset, calendars.event(colored.id))
        assertNull(shown().color)
        assertEquals(local, calendars.calendars().single())
        assertEquals(other, calendars.event(other.id))
    }

    @Test fun accountCalendarsAreReadableEvenWhenRemoteWritesAndExportsAreNotAllowed() {
        val local = calendars.ensureCalendar()
        val external = provider.accountCalendar("Work", "com.example.exchange")
        val second = provider.accountCalendar("Classes", "com.example.school", Calendars.CAL_ACCESS_READ)
        val entry = appointment.copy(reminders = listOf(10, 30), color = 0xff385133.toInt())
        val id = provider.accountEvent(external, entry)
        val other = provider.accountEvent(second, appointment.copy(title = "Study"))
        val expected = entry.copy(id = id, calendarId = external, editable = false)
        val accounts = calendars.accountCalendars()
        assertEquals(setOf("Work", "Classes"), accounts.map { it.name }.toSet())
        assertTrue(accounts.all { it.isAccount && !it.writable && !it.imported && !it.managed })
        assertEquals(local, calendars.calendars().single().id)
        assertFalse(calendars.calendars().single().isAccount)
        assertEquals(expected, calendars.accountEvent(id))
        val zone = ZoneId.of(entry.zoneId)
        assertEquals(setOf(id, other), calendars.accountOccurrences(day, day.plusDays(1), zone).map { it.id }.toSet())
        assertEquals(listOf(expected), calendars.accountOccurrences(day, day.plusDays(1), zone, setOf(external)))
        assertTrue(calendars.accountOccurrences(day, day.plusDays(1), zone, emptySet()).isEmpty())
        assertTrue(calendars.occurrences(day, day.plusDays(1), zone).isEmpty())
        assertNull(calendars.event(id))
        assertThrows(IllegalArgumentException::class.java) { calendars.exportEvents(external) }
        assertThrows(IllegalArgumentException::class.java) { calendars.save(expected) }
        assertThrows(NoSuchElementException::class.java) { calendars.save(appointment.copy(calendarId = external)) }
        assertThrows(IllegalStateException::class.java) { calendars.delete(id) }
        assertEquals(expected, calendars.accountEvent(id))
    }

    @Test fun inaccessibleAndInactiveAccountsAndCancelledRowsAreExcluded() {
        val db = provider.db
        val external = provider.accountCalendar()
        val id = provider.accountEvent(external, appointment)
        val cancelled = provider.accountEvent(external, appointment.copy(title = "Cancelled"))
        db.execSQL("UPDATE events SET eventStatus=${Events.STATUS_CANCELED} WHERE _id=$cancelled")
        val removed = provider.accountEvent(external, appointment.copy(title = "Removed"))
        db.execSQL("UPDATE events SET deleted=1 WHERE _id=$removed")
        val blocked = mutableListOf(cancelled, removed)
        for (field in listOf("sync_events=0", "deleted=1", "calendar_access_level=100", "account_type='LOCAL'")) {
            val cal = provider.accountCalendar("Unavailable")
            blocked.add(provider.accountEvent(cal, appointment))
            db.execSQL("UPDATE calendars SET $field WHERE _id=$cal")
        }
        assertEquals(external, calendars.accountCalendars().single().id)
        val zone = ZoneId.of(appointment.zoneId)
        assertEquals(id, calendars.accountOccurrences(day, day.plusDays(1), zone).single().id)
        for (bad in blocked) assertNull(calendars.accountEvent(bad))
        db.execSQL("UPDATE calendars SET calendar_access_level=0 WHERE _id=$external")
        assertNull(calendars.accountEvent(id))
        assertTrue(calendars.accountOccurrences(day, day.plusDays(1), zone, setOf(external)).isEmpty())
    }

    @Test fun accountInstancesHandleTimeZonesCustomRecurrenceAndUnavailableReminderDetails() {
        val external = provider.accountCalendar()
        val allDay = provider.accountEvent(external, appointment.copy(allDay = true, start = day.atStartOfDay(),
            end = day.plusDays(1).atStartOfDay()))
        val timed = provider.accountEvent(external, appointment.copy(reminders = listOf(15)))
        val db = provider.db
        db.execSQL("UPDATE events SET rrule='FREQ=MONTHLY;BYDAY=1FR',eventTimezone='Non-IANA' WHERE _id=$timed")
        val malformed = provider.accountEvent(external, appointment)
        db.execSQL("UPDATE events SET dtstart=NULL WHERE _id=$malformed")
        db.execSQL("UPDATE instances SET begin=NULL WHERE event_id=$malformed")
        assertNull(calendars.accountEvent(malformed))
        val pacific = ZoneId.of("America/Los_Angeles")
        val rows = calendars.accountOccurrences(day, day.plusDays(1), pacific)
        assertEquals(listOf(allDay, timed), rows.map { it.id })
        assertEquals(day.atStartOfDay(), rows.first().start)
        assertEquals("UTC", rows.first().zoneId)
        assertEquals(day.atTime(6, 30), rows.last().start)
        assertEquals(Repeat.CUSTOM, rows.last().repeat)
        assertFalse(rows.last().editable)
        assertTrue(calendars.accountOccurrences(day.plusDays(1), day.plusDays(2), pacific).isEmpty())
        assertEquals(timed, calendars.accountOccurrences(day.plusDays(1), day.plusDays(2), ZoneId.of("Asia/Tokyo")).single().id)
        provider.denyReminders = true
        assertEquals(timed, calendars.accountEvent(timed)?.id)
        assertTrue(calendars.accountOccurrences(day, day.plusDays(1), pacific).last().reminders.isEmpty())
    }

    @Test fun accountReadsDoNotAttachStaleLocalMetadataWhenProviderReusesIds() {
        val local = calendars.ensureCalendar()
        val item = calendars.save(appointment.copy(calendarId = local, url = "https://example.org",
            categories = listOf("Luna only")))
        val zone = ZoneId.of(item.zoneId)
        provider.instance(item.id, item.start.atZone(zone).toInstant().toEpochMilli(),
            item.end.atZone(zone).toInstant().toEpochMilli())
        provider.db.execSQL("UPDATE calendars SET account_type='com.example' WHERE _id=$local")
        val expected = appointment.copy(id = item.id, calendarId = local, editable = false)
        assertEquals(expected, calendars.accountEvent(item.id))
        assertEquals(expected, calendars.accountOccurrences(day, day.plusDays(1), zone).single())
        assertTrue(calendars.accountCalendars().single().categoryCounts.isEmpty())
    }

    @Test fun onlyReadsLocalCalendarsAndGuardsWritesAgainstForeignOrChangedRecords() {
        val local = calendars.ensureCalendar()
        val event = calendars.save(appointment.copy(calendarId = local))
        val db = provider.db
        db.execSQL("INSERT INTO calendars (account_type, calendar_access_level) VALUES ('remote', 700)")
        db.execSQL("INSERT INTO calendars (account_type, calendar_access_level) VALUES ('LOCAL', 200)")
        db.execSQL("INSERT INTO calendars (account_type, calendar_access_level) VALUES ('LOCAL', 100)")
        db.execSQL("INSERT INTO events (calendar_id, title, dtstart, dtend) VALUES (2, 'Synced', 0, 3600000)")
        assertEquals(listOf(true, false), calendars.calendars().map { it.writable })
        assertNull(calendars.event(2))
        assertThrows(IllegalArgumentException::class.java) { calendars.save(appointment) }
        assertThrows(NoSuchElementException::class.java) { calendars.save(appointment.copy(calendarId = 2)) }
        assertThrows(NoSuchElementException::class.java) { calendars.save(appointment.copy(calendarId = 3)) }
        assertThrows(IllegalStateException::class.java) { calendars.delete(2) }
        db.execSQL("UPDATE events SET title='Elsewhere' WHERE _id=1")
        assertThrows(IllegalStateException::class.java) { calendars.save(event, event) }
        assertThrows(IllegalStateException::class.java) { calendars.delete(event.id, event) }
        assertEquals("Elsewhere", calendars.event(event.id)?.title)
        db.execSQL("UPDATE events SET rrule='FREQ=MONTHLY;BYDAY=1FR' WHERE _id=1")
        val custom = checkNotNull(calendars.event(event.id))
        assertEquals(Repeat.CUSTOM, custom.repeat)
        assertFalse(custom.editable)
        assertThrows(IllegalStateException::class.java) { calendars.save(event) }
    }

    @Test fun instanceTimesAreLocalButAllDayDatesStayAtUtcMidnight() {
        val local = calendars.ensureCalendar()
        val allDay = calendars.save(appointment.copy(
            calendarId = local, allDay = true, start = day.atStartOfDay(), end = day.plusDays(1).atStartOfDay(),
            repeat = Repeat.YEARLY, repeatUntil = day.plusYears(4),
        ))
        val master = checkNotNull(calendars.event(allDay.id))
        assertEquals(allDay.copy(zoneId = "UTC"), master)
        val utc = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        provider.instance(allDay.id, utc, utc + 86_400_000L)
        val timed = calendars.save(appointment.copy(calendarId = local, reminders = listOf(10)))
        val ny = ZoneId.of(timed.zoneId)
        provider.instance(timed.id, timed.start.atZone(ny).toInstant().toEpochMilli(),
            timed.end.atZone(ny).toInstant().toEpochMilli())
        val pacific = ZoneId.of("America/Los_Angeles")
        val rows = calendars.occurrences(day, day.plusDays(1), pacific)
        assertEquals(master, rows.first())
        assertEquals(timed.copy(
            start = day.atTime(6, 30), end = day.atTime(8, 0), zoneId = pacific.id,
        ), rows.last())
        assertTrue(calendars.occurrences(day.minusDays(1), day, pacific).isEmpty())
        assertTrue(calendars.occurrences(day.plusDays(1), day.plusDays(2), pacific).isEmpty())
        val east = ZoneId.of("Asia/Tokyo")
        assertTrue(calendars.occurrences(day.plusDays(1), day.plusDays(2), east).single().id == timed.id)
    }
}
