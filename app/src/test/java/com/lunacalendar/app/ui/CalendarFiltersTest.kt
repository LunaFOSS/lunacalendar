package com.lunacalendar.app.ui

import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.vault.VaultCalendar
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class CalendarFiltersTest {
    private val date = LocalDate.of(2026, 12, 18)
    private val system = Event(1, 7, "One", date.atTime(12, 30), date.atTime(13, 30),
        categories = listOf("Travel", "Office"), repeat = Repeat.WEEKLY)
    private val personal = system.copy(calendarId = 0, categories = emptyList(), allDay = true)
    private val imported = personal.copy(importId = 7, categories = listOf("Travel"), reminders = listOf(10))
    private val schedule = mapOf(date to listOf(system, personal), date.plusDays(1) to listOf(imported))

    @Test fun sourceIdsAreScopedAndEmptyDaysDisappear() {
        assertEquals(schedule, CalendarFilters().applyTo(schedule))
        val shared = CalendarSource(7, false)
        val encrypted = CalendarSource(7, true)
        val filters = CalendarFilters(calendars = setOf(shared))
        assertEquals(mapOf(date to listOf(system)), filters.applyTo(schedule))
        assertEquals(listOf(system, imported), filters.copy(calendars = setOf(shared, encrypted)).applyTo(schedule).values.flatten())
        assertEquals(mapOf(date to listOf(personal)),
            filters.copy(calendars = setOf(CalendarSource(0, true))).applyTo(schedule))
        assertTrue(filters.copy(calendars = emptySet()).applyTo(schedule).isEmpty())
    }

    @Test fun anyCategoryMatchesOnceAndOtherFiltersNarrowTheSelection() {
        val any = CalendarFilters(categories = setOf("Office", "Travel"))
        assertEquals(listOf(system, imported), any.applyTo(schedule).values.flatten())
        assertTrue(any.copy(categories = emptySet()).applyTo(schedule).isEmpty())
        assertEquals(listOf(personal), any.copy(categories = setOf("")).applyTo(schedule).values.flatten())
        assertEquals(listOf(system), any.copy(allDay = false).applyTo(schedule).values.flatten())
        val match = any.copy(allDay = true, repeating = true, reminders = true)
        assertEquals(listOf(imported), match.applyTo(schedule).values.flatten())
        assertFalse(match.matches(imported.copy(repeat = Repeat.NONE)))
        val file = Attachment("1", "entry.txt", "text/plain", 12, "key")
        assertFalse(match.copy(attachments = true).matches(imported))
        assertTrue(match.copy(attachments = true).matches(imported.copy(attachments = listOf(file))))
    }

    @Test fun choicesRespectLocksAndSavedVisibilityAcrossPages() {
        val calendar = DeviceCalendar(7, "Work", true, 0, categoryCounts = mapOf("Tag" to 4, "Other" to 2))
        val vault = VaultCalendar("Home", 42, 7, hiddenCategories = setOf("Other"))
        val state = CalendarState(calendars = listOf(calendar, calendar.copy(id = 8)),
            preferences = Preferences(hiddenCalendars = setOf(8L),
                calendarRules = mapOf(7L to CalendarRule(hiddenCategories = setOf("Other")))),
            encryptedCalendars = listOf(vault, vault.copy(id = 9, visible = false)),
            encryptedCategoryCounts = mapOf(0L to emptyMap(), 7L to mapOf("Private" to 2, "Other" to 1)))
        assertEquals(listOf("Work"), state.filterCalendars().map { it.name })
        val choices = state.copy(unlocked = true).filterCalendars()
        assertEquals(listOf("Work", "Personal", "Home"), choices.map { it.name })
        assertEquals(listOf("Tag", "Private"), choices.flatMap { it.categories })
    }
}
