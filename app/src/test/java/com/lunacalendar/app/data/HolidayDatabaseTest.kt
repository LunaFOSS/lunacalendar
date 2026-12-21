package com.lunacalendar.app.data

import android.app.Application
import com.lunacalendar.app.model.*
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HolidayDatabaseTest {
    private val db by lazy { HolidayDatabase(RuntimeEnvironment.getApplication().assets) }
    private val us = HolidayCalendar("US", "United States")
    private val ny = HolidayCalendar("US-NY", "United States · New York", color = 0xff912055.toInt())
    private fun dates(from: String, until: String) = DateWindow(LocalDate.parse(from), LocalDate.parse(until))

    @Test fun catalogContainsOnlySelectableRegionsAndCategorySpans() {
        val all = db.regions()
        assertTrue(all.size > 900)
        assertEquals(all.size, all.map { it.key }.toSet().size)
        assertTrue(all.all { validHolidayKey(it.key) && it.categories.isNotEmpty() && it.name.isNotBlank() })
        assertEquals("New York", all.single { it.key == "US-NY" }.subdivisionName)
        assertEquals(2020..2029, all.single { it.key == "DE-BE" }.coverage["school"])
        assertEquals(setOf("public", "bank"), all.single { it.key == "JP" }.categories)
        assertEquals("São Paulo Capital", all.single { it.key == "BR-SAO_PAULO_CAPITAL" }.subdivisionName)
        for (location in listOf(all.first(), all.last())) {
            val dates = db.events(listOf(HolidayCalendar(location.key, location.name, location.categories)),
                dates("2020-01-01", "2041-01-01"))
            assertTrue(location.name, dates.isNotEmpty())
            assertTrue(dates.all { it.firstDay.year in HOLIDAY_FIRST_YEAR..HOLIDAY_LAST_YEAR })
        }
    }

    @Test fun sameDateKeepsDistinctHolidaysAndCombinesOnlyMatchingNames() {
        val range = dates("2027-12-24", "2027-12-26")
        val public = db.events(listOf(us), range)
        assertEquals(listOf("Christmas Day (observed)", "Christmas Day"), public.map { it.title })
        assertTrue(public.all { it.allDay && !it.editable && it.firstDay == it.lastDay && it.holidayKey == "US" })
        val many = db.events(listOf(us.copy(categories = setOf("public", "government", "unofficial"))), range)
        assertEquals(3, many.size)
        assertEquals(setOf("Government", "Public"), many.single { it.title == "Christmas Day" }.categories.toSet())
        assertEquals("Christmas Eve", many.single { it.categories == listOf("Unofficial") }.title)
        assertTrue(db.events(listOf(us.copy(visible = false), ny.copy(categories = setOf("unknown")),
            HolidayCalendar("../US", "Unknown")), range).isEmpty())
        assertTrue(db.events(listOf(us), dates("2041-01-01", "2042-01-01")).isEmpty())
    }

    @Test fun aSingleUnofficialHolidayCanBeSelectedWithoutChangingPublicDates() {
        val categories = setOf("public", "unofficial", "government")
        val choices = db.choices("US", categories)
        val excluded = choices.filter { it.category == "unofficial" && it.title != "Christmas Eve" }
        assertTrue(excluded.size > 2)
        val christmas = LocalDate.of(2027, 12, 25)
        val holiday = choices.single { it.title == "Christmas Day" && it.category == "government" }
        val calendar = us.copy(categories = categories, hiddenTitles = excluded.mapTo(hashSetOf()) { it.key },
            hiddenDates = setOf(holidayDateKey(christmas, holiday.key)),
            reminders = listOf(-480), categoryReminders = mapOf(
                "public" to listOf(-480, 900), "government" to listOf(-660), "unofficial" to listOf(15)))
        val events = db.events(listOf(calendar), dates("2027-01-01", "2029-01-01"))
        val unofficial = events.filter { "Unofficial" in it.categories }
        assertEquals(listOf("Christmas Eve", "Christmas Eve"), unofficial.map { it.title })
        assertTrue(unofficial.all { it.reminders == listOf(-480, 15) })
        val first = events.single { it.firstDay == christmas }
        assertEquals(listOf("Public"), first.categories)
        assertEquals(listOf(-480, 900), first.reminders)
        val next = events.single { it.firstDay == christmas.plusYears(1) }
        assertEquals(setOf("Government", "Public"), next.categories.toSet())
        assertEquals(listOf(-660, -480, 900), next.reminders)
    }

    @Test fun filterByRegionAndCategoryBeforeCombiningOverlappingHolidays() {
        val window = dates("2027-02-10", "2027-02-16")
        val events = db.events(listOf(us, ny), window)
        val onlyNy = CalendarFilters(calendars = setOf(CalendarSource(-1L, false, ny.key)))
        val shown = onlyNy.applyTo(window.byDay(events)).values.flatten()
        assertEquals(setOf("Lincoln's Birthday", "Susan B. Anthony Day", "Washington's Birthday"), shown.map { it.title }.toSet())
        assertTrue(shown.all { it.holidayKey == ny.key && it.color == ny.color })
        assertTrue(onlyNy.copy(categories = setOf("Bank")).applyTo(window.byDay(events)).isEmpty())
        val holiday = events.first { it.title == "Washington's Birthday" }
        val other = holiday.copy(holidayKey = "GB")
        val saved = Event(calendarId = 1L, title = holiday.title, start = holiday.start, end = holiday.end, allDay = true)
        val merged = CalendarFilters().applyTo(window.byDay(events + listOf(other, saved))).values.flatten()
        assertEquals(3, merged.count { it.title == holiday.title })
        assertTrue(saved in merged && other in merged && holiday in merged)
    }
}
