package com.lunacalendar.app.widget

import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.PRIVATE_CALENDAR_ID
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class WidgetScheduleTest {
    private val today = LocalDate.of(2026, 12, 31)
    private val event = Event(12, 1, "Review", today.atTime(8, 30), today.atTime(9, 0), categories = listOf("Work"))
    private val work = DeviceCalendar(1, "Work", true, 0xff007780.toInt())
    private val home = work.copy(id = 2, name = "Home")
    private val calendars = listOf(work, home)
    private val prefs = Preferences(firstDay = DayOfWeek.MONDAY)

    @Test fun monthPagingAlwaysReturnsToTodayAndAgendaAdvancesOneDay() {
        val month = WidgetKind.MONTH
        val next = LocalDate.of(2027, 1, 1)
        assertEquals(next, month.navigate(today, 1, today))
        assertNull(month.navigate(next, -1, today))
        assertEquals(today.minusDays(1), WidgetKind.AGENDA.navigate(today, -1, today))
        val end = LocalDate.of(2100, 12, 31)
        assertEquals(end, month.navigate(end, 1, today))
        assertEquals(end, WidgetKind.AGENDA.navigate(end, 1, today))
        assertEquals(DateWindow(LocalDate.of(2026, 11, 30), LocalDate.of(2027, 1, 4)), month.window(today, prefs))
        assertEquals(DateWindow(today, today.plusDays(14)), WidgetKind.AGENDA.window(today, prefs))
    }

    @Test fun agendaRangeStartsAtDisplayedDateAndStopsAtOneCalendarMonth() {
        val start = LocalDate.of(2028, 1, 31)
        fun window(days: Int) = WidgetKind.AGENDA.window(start, prefs, WidgetConfig(agendaDays = days))
        assertEquals(DateWindow(start, start.plusDays(1)), window(1))
        assertEquals(DateWindow(start, start.plusDays(12)), window(12))
        assertEquals(DateWindow(start, LocalDate.of(2028, 2, 29)), window(AGENDA_MONTH))
        assertEquals(window(AGENDA_MONTH), window(30))
        assertEquals(window(1), window(-1))
        assertEquals(window(AGENDA_MONTH), window(Int.MAX_VALUE))
        val month = WidgetKind.MONTH.window(today, prefs)
        assertEquals(month, WidgetKind.MONTH.window(today, prefs, WidgetConfig(agendaDays = 1)))
    }

    @Test fun systemSelectionHonorsVisibilityCategoryRulesAndEventColorOverrides() {
        val other = event.copy(calendarId = 2)
        val config = WidgetConfig(system = setOf(1))
        val rules = prefs.copy(calendarRules = mapOf(1L to CalendarRule(color = 0x234567, hiddenCategories = setOf("Muted"))))
        val items = listOf(event, event.copy(categories = listOf("Muted")), other, event.copy(calendarId = 0),
            event.copy(id = 23, categories = listOf("Muted", "Work"), color = 0xff992244.toInt()))
        val result = config.calendarEntries(rules, calendars, items)
        assertEquals(listOf(12L, 23L), result.map { it.eventId })
        // Like the calendar screen, make a provider RGB swatch opaque and preserve event overrides.
        assertEquals(listOf(0xff234567.toInt(), 0xff992244.toInt()), result.map { it.color })
        assertTrue(config.calendarEntries(rules.copy(hiddenCalendars = setOf(1)), calendars, items).isEmpty())
        assertTrue(WidgetConfig(system = emptySet()).calendarEntries(prefs, calendars, items).isEmpty())
        assertEquals(2, WidgetConfig().calendarEntries(prefs, calendars, listOf(event, other)).size)
    }

    @Test fun accountCalendarsAreSeparateAndRespectBothGlobalAndIndividualVisibility() {
        val account = work.copy(id = 7, writable = false, isAccount = true)
        val other = account.copy(id = 8)
        val all = calendars + account + other
        val item = event.copy(calendarId = account.id)
        val items = listOf(event, item, item.copy(calendarId = other.id))
        val rules = prefs.copy(calendarRules = mapOf(account.id to CalendarRule(color = 0x234567)))
        assertEquals(1, WidgetConfig().calendarEntries(rules, all, items).size)
        assertTrue(WidgetConfig(system = setOf(account.id)).calendarEntries(rules, all, items).isEmpty())
        val selected = WidgetConfig(system = emptySet(), accountCalendars = setOf(account.id))
        val row = selected.calendarEntries(rules, all, items).single()
        assertEquals(EventStorage.SYSTEM, row.storage)
        assertEquals(0xff234567.toInt(), row.color)
        assertEquals(item.id, row.eventId)
        assertTrue(selected.calendarEntries(rules.copy(showAccountCalendars = false), all, items).isEmpty())
        assertTrue(selected.calendarEntries(rules.copy(hiddenCalendars = setOf(account.id)), all, items).isEmpty())
    }

    @Test fun privateCalendarsRequireOptInAndHonorCalendarAndCategoryVisibility() {
        val id = PRIVATE_CALENDAR_ID
        val local = home.copy(id = id)
        val more = work.copy(id = id - 1)
        val allCalendars = calendars + local + more
        val entry = event.copy(calendarId = id, title = "Practice")
        val items = listOf(event, entry, entry.copy(categories = listOf("Hidden")), entry.copy(calendarId = more.id),
            entry.copy(calendarId = 0))
        val rules = prefs.copy(calendarRules = mapOf(id to CalendarRule(0x123456, hiddenCategories = setOf("Hidden"))))
        assertEquals(listOf(EventStorage.SYSTEM), WidgetConfig().calendarEntries(rules, allCalendars, items).map { it.storage })
        val both = WidgetConfig(privateCalendars = setOf(id))
        val rows = both.calendarEntries(rules, allCalendars, items)
        assertEquals(listOf(EventStorage.SYSTEM, EventStorage.PRIVATE), rows.map { it.storage })
        assertEquals(rows.first().eventId, rows.last().eventId)
        assertFalse(rows.last().indicator)
        assertFalse(rows.last().encrypted)
        assertNull(rows.last().token)
        assertEquals(0xff123456.toInt(), rows.last().color)
        val privateOnly = both.copy(system = emptySet())
        assertTrue(privateOnly.calendarEntries(rules.copy(hiddenCalendars = setOf(id)), allCalendars, items).isEmpty())
        assertEquals(2, privateOnly.copy(privateCalendars = null).calendarEntries(rules, allCalendars, items).size)
        assertFalse(privateOnly.hasEncryptedData)
        assertEquals(privateOnly, privateOnly.normalized())
    }

    @Test fun mergedRowsAreChronologicalAndDoNotLeakPastMidnight() {
        val start = today.minusDays(1).atStartOfDay()
        val trip = WidgetEntry(start, today.plusDays(1).atStartOfDay(), true, "Travel", token = "opaque")
        val first = WidgetEntry(event.start.minusHours(1), event.end.minusHours(1), false, "Busy", token = "another")
        val public = WidgetConfig().calendarEntries(prefs, calendars, listOf(event)).single()
        val days = WidgetKind.AGENDA.window(today, prefs).groupEntries(listOf(public, trip, first))
        assertEquals(mapOf(today to listOf(trip, first, public)), days)
    }

    @Test fun hiddenClearsEncryptedSelectionAndInvalidDurationsFailClosed() {
        assertEquals(WidgetConfig(), WidgetConfig(encryptedCalendars = setOf(15L), revealMinutes = 60).normalized())
        assertEquals(0, WidgetConfig(privacy = WidgetPrivacy.FULL, revealMinutes = 5).normalized().revealMinutes)
        assertFalse(WidgetConfig(privacy = WidgetPrivacy.FULL, encryptedCalendars = emptySet()).hasEncryptedData)
        assertTrue(WidgetConfig(revealMinutes = 1).hasEncryptedData)
    }
}
