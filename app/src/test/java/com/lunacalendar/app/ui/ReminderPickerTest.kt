package com.lunacalendar.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.core.Event
import com.lunacalendar.core.MAX_REMINDERS
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w320dp-h620dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ReminderPickerTest {
    @get:Rule val compose = createComposeRule()
    private val start = LocalDate.of(2027, 3, 14).atTime(9, 0)
    private val event = Event(title = "Breakfast", start = start, end = start.plusHours(1), zoneId = "America/New_York")

    private fun enter(value: String) {
        compose.onNode(hasSetTextAction() and hasText("Before")).performTextReplacement(value)
    }

    @Test fun wallClockReminderRespectsTheEventZoneAndRejectsGapsAndFutureTimes() {
        assertEquals(23 * 60, event.minutesFrom(start.minusDays(1)))
        assertNull(event.minutesFrom(start.withHour(2)))
        assertNull(event.minutesFrom(start.plusMinutes(1)))
        assertEquals(0, event.minutesFrom(start))
        assertNull(event.minutesFrom(start.minusDays(366)))
        assertNull(event.copy(start = start.withSecond(30)).minutesFrom(start.plusMinutes(1)))
    }

    @Test fun rowsHaveIndependentEditRemoveAndAddActionsAndBecomeReadOnly() {
        var enabled by mutableStateOf(true)
        val selected = mutableListOf<Int?>()
        val removed = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                ReminderRows(listOf(15, 1440), false, enabled, { selected.add(it) }, { removed.add(it) })
            }
        }
        compose.onNodeWithText("15 minutes before").performClick()
        compose.onNodeWithContentDescription("Remove 1 day before").performClick()
        compose.onNodeWithText("Add notification").performClick()
        compose.runOnIdle {
            assertEquals(listOf(15, null), selected)
            assertEquals(listOf(1440), removed)
            enabled = false
        }
        compose.onNodeWithText("15 minutes before").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithContentDescription("Remove 1 day before").assertDoesNotExist()
        compose.onNodeWithText("Add notification").assertDoesNotExist()
    }

    @Test fun allDayRowsShowLocalClockTimesAtBothSidesOfMidnight() {
        compose.setContent {
            MaterialTheme {
                ReminderRows(listOf(-540, 0, 15, 900, 7 * 1440 - 540), true, true, {}, {})
            }
        }
        compose.onNodeWithText("On the day at 9:00 AM").assertIsDisplayed()
        compose.onNodeWithText("On the day at 12:00 AM").assertIsDisplayed()
        compose.onNodeWithText("1 day before at 11:45 PM").assertIsDisplayed()
        compose.onNodeWithContentDescription("Remove 1 day before at 9:00 AM").assertIsDisplayed()
        compose.onNodeWithText("1 week before at 9:00 AM").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rGB-w320dp-h620dp-mdpi")
    fun allDayLabelsRespectTheDeviceClock() {
        compose.setContent { MaterialTheme { ReminderRows(listOf(-945, 900), true, true, {}, {}) } }
        compose.onNodeWithText("On the day at 15:45").assertIsDisplayed()
        compose.onNodeWithText("1 day before at 09:00").assertIsDisplayed()
    }

    private fun chooseEight() {
        compose.onNodeWithText("9:00 AM").performClick()
        compose.onNodeWithContentDescription("Keyboard").performClick()
        compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))[0].performTextReplacement("08")
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithText("8:00 AM").assertIsDisplayed()
    }

    @Test fun allDayTimeAppliesToMultiplePresetsAndCustomOffsetsOnOneScreen() {
        var saved: List<Int>? = null
        compose.setContent {
            MaterialTheme { ReminderPicker(listOf(900), true, null, {}) { saved = it } }
        }
        compose.onNodeWithText("Date & time").assertDoesNotExist()
        compose.onNodeWithText("Custom").assertIsDisplayed()
        chooseEight()
        for (label in listOf("On the day", "1 day", "2 days", "7 days")) {
            compose.onNodeWithText(label).performScrollTo().performClick()
        }
        compose.onNodeWithText("2 days").performScrollTo().performClick()
        enter("12")
        compose.onNodeWithContentDescription("Add custom notification").performClick()
        enter("20")
        compose.onNodeWithContentDescription("Add custom notification").performClick()
        compose.onNodeWithText("On the day at 8:00 AM").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("1 day before at 8:00 AM").performScrollTo().assertIsDisplayed()
        assertNull(saved)
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf(-480, 900, 960, 7 * 1440 - 480, 12 * 1440 - 480, 20 * 1440 - 480), saved)
    }

    @Test fun allDayShortcutsUseTimeFromCurrentSelection() {
        var saved: List<Int>? = null
        compose.setContent {
            MaterialTheme {
                ReminderPicker(listOf(2 * 1440 - 855), true, null, {}) { saved = it }
            }
        }
        compose.onNodeWithText("2:15 PM").assertIsDisplayed()
        compose.onNodeWithText("On the day").performClick()
        compose.onNodeWithText("1 day").performClick()
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf(-855, 585, 2025), saved)
    }

    @Test fun customAllDayTimeAcceptsDayZeroAndEnforcesTheYearLimit() {
        var saved: List<Int>? = null
        compose.setContent {
            MaterialTheme { ReminderPicker(listOf(900), true, null, {}) { saved = it } }
        }
        enter("366")
        compose.onNodeWithContentDescription("Add custom notification").assertIsNotEnabled()
        compose.onNodeWithText("Done").assertIsNotEnabled()
        enter("365")
        compose.onNodeWithContentDescription("Add custom notification").assertIsEnabled()
        enter("1")
        compose.onNodeWithText("Already selected").performScrollTo().assertIsDisplayed()
        enter("0")
        compose.onNodeWithText("On the day at 9:00 AM").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf(-540, 900), saved)
    }

    @Test fun editingAnAllDayOffsetPreservesTheClockWhenChangingWeeks() {
        var saved: List<Int>? = null
        compose.setContent {
            MaterialTheme { ReminderPicker(listOf(930), true, 930, {}) { saved = it } }
        }
        compose.onNodeWithText("8:30 AM").assertIsDisplayed()
        compose.onNodeWithText("days").performScrollTo().performClick()
        compose.onNodeWithText("weeks").performClick()
        enter("53")
        compose.onNodeWithText("Done").assertIsNotEnabled()
        enter("3")
        compose.onNodeWithText("3 weeks before at 8:30 AM").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf(3 * 10080 - 510), saved)
    }

    @Test fun editingAllDayPresetsReplacesOnlyTheChosenReminderAndKeepsTheNewTime() {
        var saved: List<Int>? = null
        compose.setContent {
            MaterialTheme { ReminderPicker(listOf(-540, 2340, 3780), true, 2340, {}, event.asAllDay()) { saved = it } }
        }
        chooseEight()
        compose.onNodeWithText("1 day").performClick()
        compose.onNodeWithText("2 days").performClick()
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf(-540, 960, 2400, 3780), saved)
    }

    @Test fun timedEventCombinesAnExactDateAndTimeInTheEventZoneWithPresetsAndCustomValues() {
        var saved: List<Int>? = null
        compose.setContent {
            MaterialTheme { ReminderPicker(listOf(15), false, null, {}, event) { saved = it } }
        }
        compose.onNodeWithText("5 min").performClick()
        compose.onNodeWithText("Date & time").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("America/New_York").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Add exact notification").performClick().assertIsNotEnabled()
        enter("45")
        compose.onNodeWithContentDescription("Add custom notification").performScrollTo().performClick()
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf(5, 15, 45, 60), saved)
    }

    @Test fun doneCommitsPendingExactTimeAndReplacesOnlyTheChosenEntry() {
        var saved: List<Int>? = null
        compose.setContent {
            MaterialTheme { ReminderPicker(listOf(15, 60), false, 60, {}, event) { saved = it } }
        }
        compose.onNodeWithText("8:00 AM").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Keyboard").performClick()
        compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))[0].performTextReplacement("07")
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithText("2 hours before").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf(15, 120), saved)
    }

    @Test fun cancelDiscardsAllPendingEdits() {
        var closed = false
        compose.setContent {
            MaterialTheme { ReminderPicker(listOf(15), false, null, { closed = true }) { fail("Unexpected save") } }
        }
        compose.onNodeWithText("15 min").performClick()
        compose.onNodeWithText("2 hours").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        assertTrue(closed)
    }

    @Test fun calendarCanAddTwentyFifthOffsetAndStillEditAtTheLimit() {
        var times by mutableStateOf((1 until MAX_REMINDERS).toList())
        var editing by mutableStateOf<Int?>(null)
        var picking by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (picking) ReminderPicker(times, false, editing, {}) { times = it; picking = false }
                else Column(Modifier.verticalScroll(rememberScrollState())) {
                    ReminderRows(times, false, true, { editing = it; picking = true }, {})
                }
            }
        }
        compose.onNodeWithText("Date & time").assertDoesNotExist()
        enter("9")
        compose.onNodeWithContentDescription("Add custom notification").assertIsNotEnabled()
        enter("25")
        compose.onNodeWithContentDescription("Add custom notification").performScrollTo().performClick()
        compose.onNodeWithText("At start").assertIsNotEnabled()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Add notification").assertDoesNotExist()
        compose.onNodeWithText("1 minute before").performScrollTo().performClick()
        compose.onNodeWithText("At start").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertEquals(listOf(0) + (2..25), times) }
    }

    @Test fun allDefaultsApplyToBothAndKeepSpecificAlertsWhenRemoved() {
        val rule = CalendarRule(timedReminders = listOf(5), allDayReminders = listOf(-510))
        val shared = ReminderGroup.ALL.replace(rule, listOf(0, 60))
        assertEquals(listOf(0, 5, 60), shared.timedReminders)
        assertEquals(listOf(-510, 0, 60), shared.allDayReminders)
        assertEquals(listOf(0, 60), ReminderGroup.ALL.offsets(shared))
        assertEquals(listOf(5), ReminderGroup.TIMED.offsets(shared))
        assertEquals(listOf(-510), ReminderGroup.ALL_DAY.offsets(shared))
        val modified = ReminderGroup.TIMED.replace(shared, listOf(10, 30))
        assertEquals(listOf(0, 10, 30, 60), modified.timedReminders)
        assertEquals(shared.allDayReminders, modified.allDayReminders)
        assertEquals(rule, ReminderGroup.ALL.replace(shared, emptyList()))
        val promoted = ReminderGroup.ALL.replace(shared, listOf(5))
        assertEquals(listOf(5), promoted.timedReminders)
        assertEquals(listOf(-510, 5), promoted.allDayReminders)
        assertNotNull(ReminderGroup.TIMED.issue(shared, listOf(60)))
    }

    @Test fun sharedDefaultsCannotPushEitherCalendarListOverTheLimit() {
        val rule = CalendarRule(timedReminders = (1 until MAX_REMINDERS).toList(), allDayReminders = listOf(-540))
        assertNull(ReminderGroup.ALL.issue(rule, listOf(30)))
        assertNotNull(ReminderGroup.ALL.issue(rule, listOf(30, 60)))
        assertNull(ReminderGroup.ALL.issue(rule, listOf(15, 60)))
        assertNull(ReminderGroup.ALL_DAY.issue(rule, listOf(-540, 0, 15)))
        assertNotNull(ReminderGroup.ALL.issue(rule.copy(allDayReminders = (30..54).toList()), listOf(60)))
    }
}
