package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.CalendarImportOptions
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.CalendarView
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.Event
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
@Config(sdk = [35], qualifiers = "en-rUS-w320dp-h620dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CalendarControlsTest {
    @get:Rule val compose = createComposeRule()
    private val calendar = DeviceCalendar(7, "Work", true, 0xffff0000.toInt())

    @Test fun onlyWritableCalendarNamesCanBeChangedAndSaveRequiresAName() {
        var source by mutableStateOf(calendar)
        var options by mutableStateOf(CalendarImportOptions(calendar.name))
        var saved: String? = null
        compose.setContent {
            LunaTheme(Preferences()) {
                CalendarOptions(options, { options = it }, calendar = source) { saved = it.name }
            }
        }
        val name = compose.onNode(hasSetTextAction() and hasText("Calendar name"))
        name.assert(hasText("Work")).performTextReplacement("  ")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        name.performTextReplacement("Team")
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals("Team", saved)
            source = calendar.copy(writable = false)
        }
        name.assertDoesNotExist()
        compose.onNodeWithText("Work").assertIsDisplayed()
    }

    @Test fun calendarColorCanBeMixedByTouchAndAppliedOnANarrowScreen() {
        var rule: CalendarRule? = null
        var options by mutableStateOf(CalendarImportOptions(calendar.name))
        compose.setContent {
            LunaTheme(Preferences()) {
                CalendarOptions(options, { options = it }, calendar = calendar) { rule = it.rule }
            }
        }
        compose.onNodeWithText("Color").performClick()
        compose.onNodeWithContentDescription("Hue").performTouchInput { click(Offset(width / 2f, height / 2f)) }
        compose.onNodeWithContentDescription("Saturation and brightness").performTouchInput {
            down(percentOffset(.8f, .2f))
            moveTo(Offset(width / 2f, height / 2f), 150L)
            up()
        }
        compose.onNodeWithText("Apply").assertIsDisplayed().performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            val color = checkNotNull(rule?.color)
            assertEquals(255, color ushr 24)
            assertTrue((color shr 16 and 0xff) in 63..65)
            assertTrue((color shr 8 and 0xff) in 127..129)
            assertTrue((color and 0xff) in 127..129)
        }
    }

    @Test fun typedColorUpdatesTheHueAndPresetsCanBeFineTuned() {
        var applied: Int? = null
        compose.setContent {
            LunaTheme(Preferences()) { EventColorPicker(null, { applied = it }, {}) }
        }
        val plane = compose.onNodeWithContentDescription("Saturation and brightness")
        val field = compose.onNode(hasSetTextAction() and hasText("Hex color"))
        field.performTextReplacement("#00f")
        plane.performTouchInput { click(Offset(width / 2f, height / 2f)) }
        field.assert(hasText("#404080"))
        compose.onNodeWithContentDescription("Red").performClick()
        plane.performTouchInput { click(Offset(width / 2f, height / 2f)) }
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle { assertEquals(0xff804040.toInt(), applied) }
    }

    @Test fun weekNumbersFollowTheGridAndEventBarsStayInTheCorrectDayColumn() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val date = LocalDate.of(2021, 1, 1)
        val monday = date.plusDays(3)
        val event = Event(1, calendar.id, "Class", monday.atTime(9, 0), monday.atTime(10, 0))
        var prefs by mutableStateOf(Preferences(firstDay = DayOfWeek.MONDAY, weekNumbers = false))
        compose.setContent {
            val state = CalendarState(date = date, preferences = prefs, schedule = mapOf(monday to listOf(event)))
            LunaTheme(prefs) { Surface { CalendarScreen(state, model) } }
        }
        compose.onNodeWithContentDescription("Week number").assertDoesNotExist()
        for (view in listOf(CalendarView.MONTH, CalendarView.WEEK, CalendarView.FULL_MONTH)) {
            compose.runOnIdle { prefs = prefs.copy(view = view, weekNumbers = true) }
            compose.onNodeWithContentDescription("Week number").assertIsDisplayed()
            compose.onNodeWithContentDescription("Week 53").assertIsDisplayed()
            if (view != CalendarView.WEEK) compose.onNodeWithContentDescription("Week 1").assertIsDisplayed()
        }
        val week = compose.onNodeWithContentDescription("Week 1").getUnclippedBoundsInRoot()
        val day = compose.onNodeWithText("4").getUnclippedBoundsInRoot()
        val bar = compose.onNodeWithText("Class").getUnclippedBoundsInRoot()
        assertTrue(day.left >= week.right)
        assertTrue(bar.left >= day.left && bar.right <= day.right)
    }

    @Test fun goUsesTheDisplayedMonthUnlessANewDayIsSelected() {
        val visits = mutableListOf<LocalDate>()
        val initial = LocalDate.of(2026, 12, 15)
        compose.setContent {
            LunaTheme(Preferences()) { GoToDatePrompt(initial, { visits.add(it) }, {}) }
        }
        compose.onNodeWithText("Go").performClick()
        compose.onNodeWithContentDescription("Change to next month").performClick()
        compose.onNodeWithText("Go").performClick()
        compose.onNodeWithText("January 12, 2027", substring = true).performClick()
        compose.onNodeWithText("Go").performClick()
        compose.runOnIdle {
            assertEquals(listOf(initial, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 12)), visits)
        }
    }

    @Test fun changingOnlyTheYearNavigatesToTheFirstDayOfThatMonth() {
        var destination: LocalDate? = null
        compose.setContent {
            LunaTheme(Preferences()) {
                GoToDatePrompt(LocalDate.of(2024, 2, 29), { destination = it }, {})
            }
        }
        compose.onNodeWithContentDescription("Switch to selecting a year").performClick()
        compose.onNodeWithText("Navigate to year 2025").performClick()
        compose.onNodeWithText("Go").performClick()
        compose.runOnIdle { assertEquals(LocalDate.of(2025, 2, 1), destination) }
    }

    @Test fun eventDateHeaderIsCenteredInCalendarAndTextModes() {
        var selected: LocalDate? = null
        compose.setContent {
            LunaTheme(Preferences()) {
                ScheduleDate("Start", LocalDate.of(2026, 12, 15), true, onDate = { selected = it }) {}
            }
        }
        compose.onNodeWithText("Start").performClick()
        fun checkHeader(toggle: String) {
            val top = compose.onNode(isDialog()).getUnclippedBoundsInRoot().top
            val bottom = compose.onNodeWithContentDescription(toggle).onParent().getUnclippedBoundsInRoot().bottom
            val date = compose.onNode(hasText("Dec 15, 2026") and hasAnyAncestor(isDialog())).getUnclippedBoundsInRoot()
            assertEquals(date.top - top, bottom - date.bottom)
        }
        checkHeader("Switch to text input mode")
        compose.onNodeWithContentDescription("Switch to text input mode").performClick()
        checkHeader("Switch to calendar input mode")
        compose.onNode(hasSetTextAction()).performTextReplacement("12162026")
        compose.onNodeWithText("OK").performClick()
        compose.runOnIdle { assertEquals(LocalDate.of(2026, 12, 16), selected) }
    }
}
