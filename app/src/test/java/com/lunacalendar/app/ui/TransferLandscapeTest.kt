package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.EventStorage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w740dp-h340dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class TransferLandscapeTest {
    @get:Rule val compose = createComposeRule()
    private val calendar = DeviceCalendar(2, "Work", true, -1, imported = true)

    private fun sideBySide(first: String, second: String) {
        val left = compose.onNodeWithText(first).assertIsDisplayed().getUnclippedBoundsInRoot()
        val right = compose.onNodeWithText(second).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(right.left > left.right)
    }

    @Test fun calendarIdentityAndRemindersAreVisibleTogether() {
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface { CalendarOptions(CalendarImportOptions(calendar.name), {}, calendar) {} }
            }
        }
        sideBySide("Calendar name", "Default notifications")
        compose.onNodeWithText("Timed").performClick()
        compose.onNodeWithText("Done").assertIsDisplayed().performClick()
        compose.onNodeWithText("Remove calendar").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
    }

    @Test fun exportSelectionAndFormatAreVisibleTogether() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        model.transfers.exportMenu()
        model.transfers.setExportOptions(ExportOptions())
        compose.setContent {
            val current by model.state.collectAsState()
            val state = current.copy(calendarAccess = true, calendars = listOf(calendar))
            LunaTheme(state.preferences) { Surface { TransferScreen(state, model, {}) {} } }
        }
        sideBySide("Format", "System calendars")
        compose.onNodeWithText("Work").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText("Export").assertIsNotEnabled()
    }

    @Test fun restoreSelectionAndDestinationAreVisibleTogether() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val groups = listOf(RestoreGroup("Work", -1, EventStorage.SYSTEM, 5, 0),
            RestoreGroup("Travel", -1, EventStorage.ENCRYPTED, 10, 1))
        val state = CalendarState(calendarAccess = true, transfer = Transfer.Restore(groups, false))
        compose.setContent { LunaTheme(state.preferences) { Surface { TransferScreen(state, model, {}) {} } } }
        sideBySide("Destination", "Encrypted backup")
        compose.onNodeWithText("All calendars").performClick()
        compose.onNodeWithText("Import").assertIsNotEnabled()
        compose.onNodeWithText("Travel").performClick()
        compose.onNodeWithText("Import").assertIsEnabled()
    }

    @Test fun mergeShowsBothCalendarsAndKeepsTheRemovalChoiceWithTheSource() {
        val state = CalendarState(calendarAccess = true, mergeSelection = MergeSelection(CalendarSource(2, false)),
            calendars = listOf(calendar, calendar.copy(id = 3, name = "School")))
        compose.setContent {
            LunaTheme(state.preferences) {
                Surface { MergeCalendars(state, {}, { MergePreview(2, emptyList()) }, {}, {}) {} }
            }
        }
        sideBySide("From", "Into")
        sideBySide("Remove the empty source calendar", "School")
        compose.onNodeWithText("School").performClick()
        compose.onNodeWithText("Merge").assertIsEnabled()
    }
}
