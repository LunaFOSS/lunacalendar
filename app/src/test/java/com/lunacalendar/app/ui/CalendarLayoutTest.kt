package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CalendarLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val day = LocalDate.of(2026, 12, 15)
    private val calendar = DeviceCalendar(2, "Luna Calendar", true, 0)
    private val personal = Event(1, title = "Dentist", start = day.atTime(9, 30), end = day.atTime(10, 15),
        location = "West 23rd St", reminders = listOf(15), color = 0xff3277c8.toInt())
    private val shared = Event(1, 2, "Team lunch", day.atTime(12, 0), day.atTime(13, 0),
        location = "Café", repeat = Repeat.WEEKLY, color = personal.color)

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-night-mdpi")
    fun weekNumberColumnFillsTheDateRows() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        var view by mutableStateOf(CalendarView.MONTH)
        compose.setContent {
            val state = CalendarState(today = day, date = day, schedule = mapOf(day to listOf(personal, shared)),
                preferences = Preferences(view = view, weekNumbers = true, firstDay = DayOfWeek.SUNDAY))
            LunaTheme(state.preferences) { Surface { CalendarScreen(state, model) } }
        }
        for (mode in listOf(CalendarView.MONTH, CalendarView.WEEK, CalendarView.FULL_MONTH)) {
            compose.runOnIdle { view = mode }
            val header = compose.onNodeWithContentDescription("Week number").getUnclippedBoundsInRoot()
            val week = compose.onNodeWithContentDescription("Week 50").getUnclippedBoundsInRoot()
            val date = compose.onNodeWithText("15").getUnclippedBoundsInRoot()
            assertEquals(header.right, week.right)
            assertEquals(date.top, week.top)
            assertEquals(date.bottom, week.bottom)
        }
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-night-mdpi")
    fun compactCalendarFilters() = filters(CalendarView.FULL_MONTH)

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-mdpi")
    fun shortMonthCalendarFilters() = filters(CalendarView.MONTH)

    @Test @Config(qualifiers = "en-rUS-w800dp-h400dp-land-mdpi")
    fun sideBySideCalendarFilters() = filters(CalendarView.FULL_MONTH)

    private fun filters(view: CalendarView) {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val work = calendar.copy(name = "Work", color = 0xff3277c8.toInt(), categoryCounts = mapOf("Meeting" to 2))
        val school = calendar.copy(id = 3, name = "School", color = 0xff575dc3.toInt(),
            categoryCounts = mapOf("Break" to 1, "Meeting" to 1))
        val base = CalendarState(today = day.minusDays(2), date = day, calendarAccess = true, vaultExists = true,
            calendars = listOf(work, school), unlocked = true, encryptedCategoryCounts = mapOf(0L to mapOf("Health" to 1)),
            preferences = Preferences(firstDay = DayOfWeek.SUNDAY, view = view))
        val events = listOf(personal.copy(categories = listOf("Health")),
            shared.copy(categories = listOf("Meeting")),
            shared.copy(calendarId = 3, color = school.color, title = "Winter break", allDay = true,
                categories = listOf("Break"), start = day.plusDays(8).atStartOfDay(), end = day.plusDays(12).atStartOfDay()),
            shared.copy(id = 2, calendarId = 3, color = school.color, title = "Open day",
                categories = listOf("Meeting"), start = day.minusDays(7).atTime(9, 0), end = day.minusDays(7).atTime(11, 0)))
        val schedule = base.window.byDay(events)
        compose.setContent {
            val live by model.state.collectAsState()
            val state = base.copy(schedule = schedule, filters = live.filters)
            LunaTheme(state.preferences) { Surface { CalendarScreen(state, model) } }
        }
        val button = compose.onNodeWithContentDescription("Filter events")
        button.performClick()
        compose.onNodeWithContentDescription("Only Work").performClick()
        compose.onNodeWithText("Dentist").assertDoesNotExist()
        compose.onNodeWithText("Team lunch").assertIsDisplayed()
        compose.onNodeWithText("School").assertIsOff().performClick()
        compose.onNodeWithText("School").assertIsOn()
        compose.onNodeWithText("31").assertIsDisplayed()
        compose.onNodeWithText("None").performClick()
        compose.onNodeWithText("Team lunch").assertDoesNotExist()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("Categories").performClick()
        compose.onNodeWithContentDescription("Only Meeting").performScrollTo().performClick()
        compose.onNodeWithText("Team lunch").assertIsDisplayed()
        compose.onNodeWithText("Dentist").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close filters").performClick()
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Filters active"))
        compose.onNodeWithText("Dentist").assertDoesNotExist()
        button.performClick()
        compose.onNodeWithText("Events").performClick()
        compose.onNodeWithText("With reminders").performScrollTo().performClick()
        compose.onNodeWithText("Team lunch").assertDoesNotExist()
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Dentist").assertIsDisplayed()
        assertFalse(model.state.value.filters.active)
    }

    @Test fun systemCalendarWithoutVaultHasNoUnlockAction() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val state = CalendarState(today = day, calendarAccess = true, calendars = listOf(calendar),
            schedule = mapOf(day to listOf(shared)))
        compose.setContent { LunaTheme(state.preferences) { Surface { CalendarScreen(state, model) } } }
        compose.onNodeWithText("Team lunch").assertIsDisplayed()
        compose.onNodeWithContentDescription("Unlock encrypted events").assertDoesNotExist()
        compose.onNodeWithText("Encrypted").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-night-mdpi")
    fun compactMonthIncludesBothStorageTypes() = showMixedMonth(CalendarView.MONTH)

    @Test @Config(qualifiers = "en-rUS-w812dp-h375dp-land-mdpi")
    fun landscapeMonthIncludesBothStorageTypes() = showMixedMonth(CalendarView.MONTH)

    @Test fun tappingADateInFullMonthOpensItsAgenda() {
        showMixedMonth(CalendarView.FULL_MONTH)
        compose.onNodeWithText("Winter break").assertIsDisplayed()
        compose.onNodeWithText("15").performTouchInput { click(Offset(center.x, 12f)) }
        compose.onNodeWithContentDescription("Add on $day").assertIsDisplayed()
        compose.onAllNodesWithText("Team lunch").assertCountEquals(2)
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-night-mdpi")
    fun compactFullMonthFitsBothEvents() = showMixedMonth(CalendarView.FULL_MONTH)

    @Test @Config(qualifiers = "en-rUS-w812dp-h375dp-land-mdpi")
    fun landscapeFullMonthIndicatesOverflow() = showMixedMonth(CalendarView.FULL_MONTH, overflow = true)

    private fun showMixedMonth(view: CalendarView, overflow: Boolean = false) {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val base = CalendarState(today = day.minusDays(2), date = day, calendarAccess = true, vaultExists = true,
            preferences = Preferences(view = view), calendars = listOf(calendar), unlocked = true)
        val breakEvent = shared.copy(id = 2, title = "Winter break", allDay = true, color = 0xff575dc3.toInt(),
            start = day.withDayOfMonth(23).atStartOfDay(), end = day.withDayOfMonth(27).atStartOfDay())
        val state = base.copy(schedule = base.window.byDay(listOf(personal, shared, breakEvent)))
        compose.setContent {
            LunaTheme(state.preferences) { Surface { CalendarScreen(state, model) } }
        }
        compose.onNode(hasText("Dentist") and hasContentDescription("Encrypted")).assertIsDisplayed()
        if (overflow) compose.onNodeWithText("+1").assertIsDisplayed()
        else compose.onNodeWithText("Team lunch").assertIsDisplayed()
        compose.onNodeWithContentDescription("Lock encrypted events").assertIsDisplayed()
        compose.onNodeWithContentDescription("New event").assertIsDisplayed()
    }
}
