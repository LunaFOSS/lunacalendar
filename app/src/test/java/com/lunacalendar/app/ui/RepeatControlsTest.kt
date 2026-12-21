package com.lunacalendar.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.RepeatRule
import com.lunacalendar.core.dayBit
import java.time.DayOfWeek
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
@Config(sdk = [35], qualifiers = "en-rUS-w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class RepeatControlsTest {
    @get:Rule val compose = createComposeRule()
    private val start = LocalDate.of(2026, 3, 2).atTime(9, 0)
    private val original = Event(title = "Weekly", start = start, end = start.plusHours(1), zoneId = "UTC")
    private var event by mutableStateOf(original)

    private fun show() {
        compose.setContent {
            MaterialTheme {
                EventEditor(original, emptyList(), true, false, null, {}, {}, { _, _ -> }, { _, _ -> }, {}, { event = it }, event)
            }
        }
    }

    @Test fun searchableZoneChoiceKeepsWallClockTimesAndOnlyAppearsForTimedEvents() {
        show()
        compose.onNodeWithText("Time zone").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("Search time zones")).performTextInput("new york")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("America/New York").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("America/New York").performClick()
        compose.runOnIdle { assertEquals(original.copy(zoneId = "America/New_York"), event) }
        compose.onNodeWithText("All day").performScrollTo().performClick()
        compose.onNodeWithText("Time zone").assertDoesNotExist()
        compose.onNodeWithText("All day").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("America/New_York", event.zoneId) }
    }

    @Test fun customWeeklyIntervalAndOccurrenceCountCanBeResetToSimplePreset() {
        show()
        compose.onNodeWithText("Repeat").performScrollTo().performClick()
        compose.onNodeWithText("Custom").performClick()
        compose.onNode(hasSetTextAction() and hasText("Every")).performTextReplacement("2")
        compose.onNodeWithText("Wed").performScrollTo().performClick()
        compose.onNodeWithText("After").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("Occurrences")).performScrollTo().performTextReplacement("4")
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle {
            val days = DayOfWeek.MONDAY.dayBit or DayOfWeek.WEDNESDAY.dayBit
            assertEquals(original.copy(repeat = Repeat.WEEKLY, repeatRule = RepeatRule(2, days, count = 4)), event)
        }
        compose.onNodeWithText("Repeat").performScrollTo().performClick()
        compose.onNodeWithText("Daily").performClick()
        compose.runOnIdle { assertEquals(original.copy(repeat = Repeat.DAILY), event) }
    }

    @Test fun monthlyPatternPreviewsTheFirstMatchingDateAndCancelLeavesDraftAlone() {
        event = original.copy(repeat = Repeat.MONTHLY)
        show()
        compose.onNodeWithText("Repeat").performScrollTo().performClick()
        compose.onNodeWithText("Custom").performClick()
        compose.onNodeWithText("Day 2").performClick()
        compose.onNodeWithText("Last Monday").performScrollTo().performClick()
        compose.onNodeWithText("Starts Mar 30, 2026").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(original.copy(repeat = Repeat.MONTHLY), event) }
        compose.onNodeWithText("Repeat").performScrollTo().performClick()
        compose.onNodeWithText("Custom").performClick()
        compose.onNodeWithText("Day 2").performClick()
        compose.onNodeWithText("Last Monday").performScrollTo().performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle {
            assertEquals(start.plusWeeks(4), event.start)
            assertEquals(original.end.plusWeeks(4), event.end)
            assertEquals(RepeatRule(monthOrdinal = -1), event.repeatRule)
        }
    }
}
