package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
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
@Config(sdk = [35], qualifiers = "en-rUS-w800dp-h360dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class SettingsLandscapeTest {
    @get:Rule val compose = createComposeRule()
    private val model by lazy { CalendarViewModel(RuntimeEnvironment.getApplication()) }

    @Test fun sectionsShareTheFirstScreenAndSearchAndNavigationKeepTheirPlace() {
        val calendars = List(12) { DeviceCalendar(it + 1L, "Work $it", true, 0) }
        compose.setContent {
            val live by model.state.collectAsState()
            val state = live.copy(calendarAccess = true, calendars = calendars)
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
        }
        val display = compose.onNodeWithText("Display").assertIsDisplayed().getUnclippedBoundsInRoot()
        val sources = compose.onNodeWithText("Calendars").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(sources.left > display.right)
        assertEquals(display.top, sources.top)
        compose.onNodeWithText("Week numbers").performClick().assertIsOn()
        val appearance = compose.onNodeWithText("Appearance").performScrollTo().getUnclippedBoundsInRoot()
        val last = compose.onNodeWithText("Work 11").getUnclippedBoundsInRoot()
        assertTrue(appearance.right < last.left && appearance.top < last.top)
        compose.onNodeWithText("Event markers").performScrollTo().performClick()
        compose.onNodeWithText("By event type").assertIsDisplayed()
        compose.onNodeWithText("Compact").assertIsSelected().assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Event markers").assertIsDisplayed()
        compose.onNodeWithContentDescription("Search settings").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("numbers")
        compose.onNodeWithText("Calendars").assertDoesNotExist()
        val result = compose.onNodeWithText("Week numbers").performScrollTo().assertIsOn().getUnclippedBoundsInRoot()
        assertEquals(400.dp, (result.left + result.right) / 2)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Event markers").assertIsDisplayed()
        compose.onNodeWithText("Scheduled exports").performScrollTo().assertIsDisplayed()
    }

    @Test fun largerTextKeepsFullWidthControlsAndTheLastActionReachable() {
        val state = CalendarState(calendarAccess = false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
            }
        }
        val display = compose.onNodeWithText("Display").getUnclippedBoundsInRoot()
        val calendars = compose.onNodeWithText("Calendars").getUnclippedBoundsInRoot()
        assertEquals(display.left, calendars.left)
        assertTrue(calendars.top >= display.bottom)
        compose.onNodeWithText("Import settings").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("View").performScrollTo().performClick()
        compose.onNodeWithText("Day").performScrollTo().performClick()
        assertEquals(CalendarView.DAY, model.state.value.preferences.view)
    }

    @Test @Config(qualifiers = "en-rUS-w640dp-h320dp-land-mdpi")
    fun shortcutsAndCustomNotificationsCanBeUsedTogetherOnAShortScreen() {
        var result: List<Int>? = null
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface { ReminderPicker(emptyList(), true, null, {}) { result = it } }
            }
        }
        val days = compose.onNodeWithText("Days before").assertIsDisplayed().getUnclippedBoundsInRoot()
        val custom = compose.onNodeWithText("Custom").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(custom.left > days.right)
        compose.onNodeWithText("1 day").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("10")
        compose.onNodeWithContentDescription("Add custom notification").performClick()
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf(900, 13860), result)
    }
}
