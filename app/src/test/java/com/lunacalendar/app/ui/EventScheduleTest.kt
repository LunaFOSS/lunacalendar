package com.lunacalendar.app.ui

import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class EventScheduleTest {
    private val day = LocalDate.of(2026, 3, 8)
    private val event = Event(title = "Opening", start = day.atTime(21, 0), end = day.plusDays(1).atStartOfDay(),
        zoneId = "America/New_York")

    @Test fun midnightIsAnExclusiveEndpointAcrossModeChanges() {
        val allDay = event.asAllDay()
        assertEquals(day.atStartOfDay(), allDay.start)
        assertEquals(event.end, allDay.end)
        assertEquals(event, allDay.asTimed(event))
        val overnight = event.copy(end = event.end.plusMinutes(1))
        assertEquals(day.plusDays(2).atStartOfDay(), overnight.asAllDay().end)
        assertEquals(overnight, overnight.asAllDay().asTimed(overnight))
    }

    @Test fun reschedulingPreservesDurationAndFlagsStaleSeriesEnds() {
        val recurring = event.copy(repeat = Repeat.DAILY, repeatUntil = day.plusDays(2))
        val moved = recurring.moveStart(day.plusDays(2).atTime(22, 30))
        assertEquals(day.plusDays(3).atTime(1, 30), moved.end)
        assertNull(moved.scheduleIssue())
        assertNotNull(moved.moveStart(moved.start.plusDays(1)).scheduleIssue())
        val rescheduled = moved.copy(id = 1).moveStart(moved.start.plusDays(1))
        assertEquals(day.plusDays(3), rescheduled.repeatUntil)
        assertNull(rescheduled.scheduleIssue())
    }

    @Test fun invalidWallTimesAndNonpositiveSpansAreRejected() {
        assertNotNull(event.moveStart(day.atTime(2, 30)).scheduleIssue())
        assertNotNull(event.copy(end = event.start).scheduleIssue())
        assertNotNull(event.asAllDay().copy(end = day.atStartOfDay()).scheduleIssue())
    }
}
