package com.lunacalendar.app.storage

import android.content.Context
import android.content.pm.ProviderInfo
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import com.lunacalendar.core.*
import java.time.LocalDate
import java.time.ZoneId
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
class ProviderSeriesTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val provider = CalendarFixture()
    private lateinit var calendars: SystemCalendars
    private val start = LocalDate.of(2026, 3, 5)
    private val days = listOf(start.plusDays(2), start.plusDays(3))
    private val event = Event(title = "Late shift", start = start.atTime(22, 30), end = start.atTime(23, 10),
        zoneId = "America/New_York", repeat = Repeat.DAILY, reminders = listOf(5, 20),
        categories = listOf("Work"), url = "https://example.org")
    private var id = 0L

    @Before fun prepare() {
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
        calendars = SystemCalendars(app)
        id = calendars.ensureCalendar()
    }

    @After fun close() = provider.db.close()

    private fun raw(event: Event) = provider.db.rawQuery("SELECT exdate FROM events WHERE _id=${event.id}", null).use {
        assertTrue(it.moveToFirst())
        it.getString(0)
    }

    @Test fun timedExclusionsUseActualUtcStartAcrossMidnightAndDstAndCanBeCleared() {
        val saved = calendars.save(event.copy(calendarId = id, excludedDates = days))
        assertEquals("20260308T033000Z,20260309T023000Z", raw(saved))
        assertEquals(saved, calendars.event(saved.id))
        assertEquals(saved, calendars.exportEvents(id).single())
        val whenVisible = saved.start.plusDays(1).atZone(ZoneId.of(saved.zoneId)).toInstant().toEpochMilli()
        provider.instance(saved.id, whenVisible, whenVisible + 2_400_000)
        val displayed = calendars.occurrences(start, start.plusDays(5), ZoneId.of("Asia/Tokyo")).single()
        assertEquals(days, displayed.excludedDates)
        assertTrue(displayed.editable)
        val replacement = saved.copy(excludedDates = emptyList(), title = "Full series")
        assertEquals(listOf(replacement), calendars.replaceSeries(saved, listOf(replacement)))
        assertNull(raw(saved))
        assertEquals(replacement, calendars.event(saved.id))
    }

    @Test fun allDayImportExportMaintainsDateOnlyExclusions() {
        val draft = event.copy(calendarId = -1, allDay = true, zoneId = "UTC", reminders = listOf(1440),
            start = start.atStartOfDay(), end = start.plusDays(1).atStartOfDay(), excludedDates = days)
        val target = calendars.importCalendar("Holidays", 0xffbeccab.toInt(), listOf(draft))
        val stored = calendars.exportEvents(target).single()
        assertEquals("20260307,20260308", raw(stored))
        assertEquals(draft.copy(calendarId = target, id = stored.id), stored)
        provider.db.execSQL("UPDATE events SET exdate='20260307T000000Z,20260308T000000Z'")
        assertEquals(stored, calendars.event(stored.id))
    }

    @Test fun allFourEditAndDeleteScopesRoundTripThroughTheProvider() {
        val selected = days.first()
        val window = DateWindow(start, start.plusDays(8))
        val zone = ZoneId.of(event.zoneId)
        for (scope in SeriesScope.entries) for (delete in listOf(false, true)) {
            val series = calendars.save(event.copy(calendarId = id, repeatRule = RepeatRule(count = 5)))
            val edit = if (delete) null else series.atSeriesDate(selected).copy(title = "Earlier shift")
            val saved = calendars.replaceSeries(series, series.changeSeries(selected, edit, scope))
            val visible = saved.map { checkNotNull(calendars.event(it.id)) }.flatMap { it.occurrences(window, zone) }
            val expected = (0L..4L).mapNotNull { offset ->
                val date = start.plusDays(offset)
                val changes = when (scope) {
                    SeriesScope.THIS -> date == selected
                    SeriesScope.PAST -> date <= selected
                    SeriesScope.FUTURE -> date >= selected
                    SeriesScope.ALL -> true
                }
                if (changes && delete) null else date to if (changes) "Earlier shift" else series.title
            }
            assertEquals("$scope delete=$delete", expected, visible.sortedBy { it.firstDay }.map { it.firstDay to it.title })
            if (saved.isEmpty()) assertNull(calendars.event(series.id))
        }
    }

    @Test fun timezonePrefixedAndMultilineExclusionsRoundTripButUnrepresentableEventsStayReadOnly() {
        val saved = calendars.save(event.copy(calendarId = id))
        fun assign(value: String) = provider.db.execSQL("UPDATE events SET exdate=?", arrayOf(value))
        assign("America/New_York;20260307T223000\n20260309T023000Z")
        assertEquals(saved.copy(excludedDates = days), calendars.event(saved.id))
        for (invalid in listOf("20260307", "20260307T000000Z", "Invalid/Zone;20260308T223000", "20260332T023000Z")) {
            assign(invalid)
            val actual = checkNotNull(calendars.event(saved.id))
            assertFalse(invalid, actual.editable)
            assertEquals(Repeat.CUSTOM, actual.repeat)
            assertThrows(UnsupportedCalendarExportException::class.java) { calendars.exportEvents(id) }
        }
        assign("20260308T033000Z")
        provider.db.execSQL("UPDATE calendars SET calendar_access_level=${Calendars.CAL_ACCESS_READ}")
        assertFalse(checkNotNull(calendars.event(saved.id)).editable)
        assertEquals(listOf(days.first()), calendars.exportEvents(id).single().excludedDates)
    }

    @Test fun singleInstanceEditPreservesMasterAndSavesIndependentDetailsAndNativeReminders() {
        val storage = AttachmentStore(app)
        val files = List(2) { storage.store("Notes", "text/plain", "Content $it".byteInputStream()) }
        val saved = calendars.save(event.copy(calendarId = id, attachments = files.take(1)))
        val master = saved.copy(excludedDates = listOf(days.first()))
        val instance = event.copy(calendarId = id, title = "Short shift", start = days.first().atTime(21, 0),
            end = days.first().atTime(22, 0), repeat = Repeat.NONE, color = 0xffa03a7a.toInt(), reminders = listOf(45),
            categories = listOf("Overtime"), url = "https://example.org/new", attachments = files.drop(1))
        val before = provider.batches.size
        val (first, second) = calendars.replaceSeries(saved, listOf(master, instance))
        assertEquals(before + 1, provider.batches.size)
        assertEquals(master, first)
        assertTrue(second.id > 0L && second.id != saved.id)
        assertEquals(instance.copy(id = second.id), second)
        val restarted = SystemCalendars(app)
        assertEquals(listOf(first, second), restarted.exportEvents(id).sortedBy(Event::id))
        assertEquals(mapOf("Work" to 1, "Overtime" to 1), restarted.calendars().single().categoryCounts)
        restarted.delete(second.id, second)
        assertEquals(first, restarted.event(first.id))
        assertArrayEquals("Content 0".toByteArray(), storage.read(first.attachments.single()))
    }

    @Test fun pastAndFutureSplitsKeepSeparateRulesAndDeletingOneDateLeavesTheOthers() {
        val saved = calendars.save(event.copy(calendarId = id, repeatRule = RepeatRule(count = 8)))
        val past = saved.copy(title = "Past", repeatRule = RepeatRule(count = 3), reminders = listOf(30, 40, 60))
        val future = saved.copy(id = 0L, start = saved.start.plusDays(3), end = saved.end.plusDays(3),
            repeatRule = RepeatRule(count = 5), reminders = emptyList())
        val (earlier, later) = calendars.replaceSeries(saved, listOf(past, future))
        assertEquals(past, calendars.event(saved.id))
        assertEquals(future.copy(id = later.id), calendars.event(later.id))
        val shorter = later.copy(excludedDates = listOf(start.plusDays(4)))
        assertEquals(listOf(shorter), calendars.replaceSeries(later, listOf(shorter)))
        assertEquals(shorter, calendars.event(later.id))
        assertTrue(calendars.replaceSeries(earlier, emptyList()).isEmpty())
        assertNull(calendars.event(earlier.id))
        assertEquals(listOf(shorter), calendars.exportEvents(id))
    }

    @Test fun insertionCanBeRecoveredFromLostProviderReplyEvenWhenAnIdenticalEventExists() {
        val saved = calendars.save(event.copy(calendarId = id))
        val changed = saved.copy(excludedDates = listOf(days[0]))
        val single = event.copy(calendarId = id, start = saved.start.plusDays(2), end = saved.end.plusDays(2),
            repeat = Repeat.NONE, categories = listOf("Special"))
        val old = calendars.save(single)
        provider.failAfterBatch = provider.batches.size + 1
        val (master, added) = calendars.replaceSeries(saved, listOf(changed, single))
        assertNotEquals(old.id, added.id)
        assertEquals(changed, master)
        assertEquals(added, calendars.event(added.id))
        assertEquals(3, calendars.exportEvents(id).size)
    }

    @Test fun rejectsStaleAndInvalidEditsBeforeChangingAnything() {
        val saved = calendars.save(event.copy(calendarId = id))
        val first = saved.copy(title = "New")
        val second = saved.copy(id = 0L, repeat = Repeat.NONE)
        for (invalid in listOf(listOf(second), listOf(first, saved), listOf(first, second.copy(calendarId = id + 1)),
            listOf(first, second.copy(reminders = listOf(-1))), listOf(first, second.copy(excludedDates = days)))) {
            assertThrows(IllegalArgumentException::class.java) { calendars.replaceSeries(saved, invalid) }
        }
        assertThrows(IllegalStateException::class.java) { calendars.replaceSeries(first, emptyList()) }
        assertEquals(listOf(saved), calendars.exportEvents(id))
        provider.db.execSQL("CREATE TRIGGER fail_write BEFORE UPDATE ON events BEGIN SELECT RAISE(ABORT, 'Blocked'); END")
        assertThrows(Exception::class.java) {
            calendars.replaceSeries(saved, listOf(first.copy(categories = listOf("Changed")), second))
        }
        assertEquals(listOf(saved), calendars.exportEvents(id))
        assertEquals(mapOf("Work" to 1), calendars.calendars().single().categoryCounts)
    }
}
