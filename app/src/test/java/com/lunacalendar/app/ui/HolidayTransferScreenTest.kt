package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.EventStorage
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
class HolidayTransferScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fullBackupsIncludeHolidayDetailsAndSharingSystemEventsRequiresOptIn() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val state = CalendarState(calendarAccess = true, calendars = listOf(DeviceCalendar(7, "Home", true, 0)),
            holidayCountries = setOf("US", "CA"), transfer = Transfer.Export)
        model.transfers.exportMenu()
        model.transfers.setExportOptions(state.defaultExportOptions())
        var selected: TransferFile? = null
        compose.setContent {
            val live by model.state.collectAsState()
            LunaTheme(state.preferences) {
                Surface { TransferScreen(state.copy(exportOptions = live.exportOptions), model, {}) { selected = it } }
            }
        }
        compose.onNodeWithText("Canada").performScrollTo().assertIsOn()
        compose.onNodeWithText("United States").performScrollTo().assertIsOn()
        compose.onNodeWithText(".ics").performScrollTo().performClick()
        compose.onNodeWithText("Include attachments").assertDoesNotExist()
        compose.onNodeWithText("Canada").assertIsOff()
        compose.onNodeWithText("Home").performScrollTo().assertIsOn().performClick()
        compose.onNodeWithText("Export").assertIsNotEnabled()
        compose.onNodeWithText("United States").performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText("Export").assertIsEnabled().performClick()
        assertEquals(TransferFile.ICS, selected)
        val options = model.state.value.exportOptions
        assertTrue(options.confirmPlaintext)
        assertEquals(setOf("US"), options.holidayCountries)
        assertEquals("your holiday details", options.plaintextContents())
    }

    @Test fun holidayOnlyBackupDefaultsToOriginalAndReplacementIsOptIn() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val group = RestoreGroup("Canada", DEFAULT_HOLIDAY_COLOR, EventStorage.PRIVATE, 2, 1, "CA")
        val state = CalendarState(transfer = Transfer.Restore(listOf(group), false))
        compose.setContent {
            LunaTheme(state.preferences) { Surface { TransferScreen(state, model, {}, {}) } }
        }
        compose.onNodeWithText("Original").assertIsSelected()
        compose.onNodeWithText("Holiday details").assertIsDisplayed()
        compose.onNodeWithText("Import").assertIsEnabled()
        compose.onNodeWithText("Include attachments").assertIsOn()
        val replace = compose.onNodeWithText("Replace existing holiday details")
        replace.assertIsOff()
        replace.performClick().assertIsOn()
        compose.onNode(hasText("Private") and isSelectable()).performClick()
        replace.assertDoesNotExist()
        compose.onNodeWithText("Holidays become separate all-day events.").assertIsDisplayed()
        compose.onNodeWithText("Original").performClick()
        replace.assertIsOff()
        compose.onNodeWithText("Canada").performClick()
        compose.onNodeWithText("Import").assertIsNotEnabled()
    }
}
