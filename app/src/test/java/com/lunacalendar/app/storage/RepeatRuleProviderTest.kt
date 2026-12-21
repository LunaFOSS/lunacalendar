package com.lunacalendar.app.storage

import android.content.pm.ProviderInfo
import android.provider.CalendarContract
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.withRecurrence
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
class RepeatRuleProviderTest {
    private val provider = CalendarFixture()
    private lateinit var calendars: SystemCalendars
    private val monday = LocalDate.of(2026, 3, 30)
    private val start = monday.atTime(0, 30)
    private lateinit var event: Event

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication()
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
        calendars = SystemCalendars(app)
        event = Event(calendarId = calendars.ensureCalendar(), title = "Meeting", zoneId = "Asia/Tokyo",
            start = start, end = start.plusHours(1))
    }

    @After fun close() = provider.db.close()

    @Test fun supportedSeriesRemainEditableAndKeepTheirSourceZone() {
        val weekly = event.withRecurrence("FREQ=WEEKLY;INTERVAL=3;BYDAY=MO,FR;WKST=SU;COUNT=12")
        val saved = calendars.save(weekly)
        assertEquals(saved, calendars.event(saved.id))
        val originalZone = ZoneId.of(weekly.zoneId)
        provider.instance(saved.id, weekly.start.atZone(originalZone).toInstant().toEpochMilli(),
            weekly.end.atZone(originalZone).toInstant().toEpochMilli())
        val sunday = monday.minusDays(1)
        val local = calendars.occurrences(sunday, monday, ZoneId.of("UTC")).single()
        assertEquals(sunday, local.firstDay)
        assertEquals(saved.repeatRule, local.repeatRule)
        assertTrue(local.editable)
        val replacement = saved.copy(zoneId = "Pacific/Auckland").withRecurrence("FREQ=MONTHLY;BYDAY=-1MO;COUNT=6")
        assertEquals(replacement, calendars.save(replacement, saved))
        assertEquals(replacement, calendars.event(saved.id))
        assertEquals(event.copy(id = saved.id), calendars.save(event.copy(id = saved.id), replacement))
        assertEquals(event.copy(id = saved.id), calendars.event(saved.id))
    }

    @Test fun onlyExclusionsMatchingTheLocalStartTimeCanBeEdited() {
        val saved = calendars.save(event.withRecurrence("FREQ=MONTHLY;INTERVAL=2;BYDAY=5MO"))
        assertEquals(saved, calendars.event(saved.id))
        provider.db.execSQL("UPDATE events SET exdate='20260329T153000Z'")
        assertEquals(saved.copy(excludedDates = listOf(monday)), calendars.event(saved.id))
        for (mutation in listOf("rrule='FREQ=WEEKLY;BYDAY=TU'", "rrule='FREQ=DAILY;BYHOUR=10'",
            "rrule='FREQ=MONTHLY;INTERVAL=2;BYDAY=5MO', exdate='20260329T153001Z'")) {
            provider.db.execSQL("UPDATE events SET $mutation")
            val result = checkNotNull(calendars.event(saved.id))
            assertFalse(result.editable)
            assertEquals(Repeat.CUSTOM, result.repeat)
            assertThrows(IllegalStateException::class.java) { calendars.save(saved, result) }
        }
    }
}
