package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CalendarSettingsScreenTest {
    @get:Rule val compose = createComposeRule()
    private val calendar = DeviceCalendar(2, "Luna Calendar", true, 0)

    @Test fun holidayCalendarFromSettingsToDayDetails() {
        var requested = false
        var exported = false
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val date = LocalDate.of(2027, 12, 25)
        model.select(date)
        model.settings(true)
        compose.setContent {
            val state by model.state.collectAsState()
            LunaTheme(state.preferences) {
                Surface {
                    if (state.settings) SettingsScreen(state, model, {}, {}, {})
                    else if (state.editor?.draft?.holidayKey != null) {
                        HolidayEditor(state, model, {}, { requested = true }) { exported = true }
                    }
                    else CalendarScreen(state, model)
                }
            }
        }
        compose.onNodeWithText("Holidays").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextReplacement("US-NY")
        compose.onNodeWithText("United States · New York").performClick()
        compose.onNodeWithText("Public").assertIsOn()
        compose.onNodeWithText("Add").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) { !model.state.value.loading }
        compose.onNodeWithText("Christmas Day").assertIsDisplayed()
        compose.onNodeWithText("Holiday").assertIsDisplayed()
        compose.onNodeWithText("Christmas Day").performClick()
        compose.onNodeWithText("New York · Public", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Add notification").assertIsDisplayed()
        compose.onNodeWithText("Location & URL").assertIsDisplayed()
        compose.onNodeWithText("Location & URL").performClick()
        fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))
        field("Location").performTextInput("Maple Street")
        compose.onNodeWithText("Export .ics").performScrollTo().performClick()
        compose.onNodeWithText("Unsaved changes are excluded.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertFalse(exported)
        field("URL").performTextInput("https://example.org/dinner")
        compose.onNodeWithText("Notes").performScrollTo().performClick()
        field("Notes").performScrollTo().performTextInput("Bring dessert")
        compose.onNodeWithText("Add notification").performScrollTo().performClick()
        compose.onNodeWithText("On the day").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Save").performClick()
        fun reopen() {
            compose.waitUntil(10_000) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                model.state.value.editor == null && !model.state.value.loading
            }
            compose.onNodeWithText("Christmas Day").performClick()
        }
        reopen()
        assertTrue(requested)
        compose.onNodeWithText("Use defaults").assertIsDisplayed()
        compose.onNodeWithText("On the day at 9:00 AM").assertIsDisplayed()
        field("Location").assertTextContains("Maple Street")
        field("URL").assertTextContains("https://example.org/dinner")
        field("Notes").assertTextContains("Bring dessert")
        compose.onNodeWithText("Export .ics").performScrollTo().performClick()
        compose.onNodeWithText("Anyone with the .ics file", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Export").performClick()
        assertTrue(exported)
        compose.onNodeWithText("Clear personal details").performScrollTo().performClick()
        compose.onNodeWithText("Clear").performClick()
        reopen()
        compose.onNodeWithText("No default notifications").assertIsDisplayed()
        compose.onNodeWithText("Clear personal details").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertNull(model.state.value.editor) }
    }

    @Test fun accountCalendarsSwitchControlsReadOnlySources() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val account = DeviceCalendar(5, "Work", false, 0xff4867a1.toInt(), isAccount = true)
        compose.setContent {
            val current by model.state.collectAsState()
            val state = current.copy(calendarAccess = true, calendars = listOf(calendar), accountCalendars = listOf(account))
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
        }
        val toggle = compose.onNodeWithText("Show account calendars")
        toggle.performScrollTo().assertIsOn()
        val row = compose.onNode(hasText("Work") and hasText("Account") and hasText("Read only"))
        row.performScrollTo().assertIsDisplayed()
        row.performClick()
        compose.onNodeWithText("Read-only account calendar.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Default notifications").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        toggle.performScrollTo().performClick().assertIsOff()
        row.assertDoesNotExist()
        compose.onNodeWithContentDescription("Show Luna Calendar").assertExists()
        toggle.performClick().assertIsOn()
        row.assertExists()
    }

    @Test fun eventStorageHelpAndCalendarLabels() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val state = CalendarState(calendarAccess = true, calendars = listOf(calendar),
            privateCalendars = listOf(DeviceCalendar(-2, "Personal", true, 0xff3277c8.toInt())),
            encryptedCalendars = listOf(com.lunacalendar.core.vault.VaultCalendar("Travel", 0xff3277c8.toInt(), 3L)),
            vaultExists = true, unlocked = true)
        compose.setContent {
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
        }
        compose.onNode(hasText("Personal") and hasText("Private")).assertIsDisplayed()
        compose.onNode(hasText("Travel") and hasText("Encrypted")).assertIsDisplayed()
        compose.onNodeWithText("Event storage").performScrollTo().performClick()
        compose.onNodeWithText("Access").assertIsDisplayed()
        compose.onNodeWithText("Notifications and widgets").assertIsDisplayed()
        compose.onNodeWithText("through Android’s calendar provider.", substring = true).assertExists()
        compose.onNodeWithText("Encrypted alerts say “Encrypted event.”", substring = true).assertExists()
        compose.onNodeWithText("Files and backups").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Event storage").assertIsDisplayed()
    }

    @Test fun settingsSectionsAndCalendarOptions() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val imported = DeviceCalendar(5, "School", true, 0xff575dc3.toInt(), imported = true)
        val prefs = Preferences().withRule(5, CalendarRule(timedReminders = listOf(30), allDayReminders = listOf(930)))
        val state = CalendarState(preferences = prefs, calendarAccess = true, vaultExists = true, unlocked = true,
            calendars = listOf(calendar.copy(color = 0xff00857b.toInt()), imported))
        var requested = false
        compose.setContent {
            LunaTheme(prefs) { Surface { SettingsScreen(state, model, {}, { requested = true }, {}) } }
        }
        for (title in listOf("Display", "Calendars", "Show account calendars")) {
            compose.onNodeWithText(title).assertIsDisplayed()
        }
        compose.onNodeWithText("Encrypted events").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Appearance").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Import settings").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Export settings").assertIsDisplayed()
        compose.onNodeWithText("School").performScrollTo()
        compose.onNodeWithText("Import calendar").performScrollTo().performClick()
        assertTrue(requested)
        compose.onNodeWithText("School").performClick()
        compose.onNodeWithText("Default notifications").assertIsDisplayed()
        compose.onNodeWithText("30 minutes before").assertIsDisplayed()
        compose.onNodeWithText("1 day before at 8:30 AM").assertIsDisplayed()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("Applies to both types. All-day events start at midnight.").assertIsDisplayed()
        compose.onNodeWithText("1 hour").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Timed").performClick()
        compose.onNodeWithText("15 min").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("All-day").performClick()
        compose.onNodeWithText("On the day").performClick()
        compose.onNodeWithText("On the day at 8:30 AM").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithContentDescription("Remove 30 minutes before").performClick()
        compose.onNodeWithText("30 minutes before").assertDoesNotExist()
        compose.onNodeWithText("Color").performClick()
        compose.onNodeWithContentDescription("Rose").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Remove calendar").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals(CalendarRule(0xffc74679.toInt(), listOf(15, 60), listOf(-510, 60, 930)), model.state.value.preferences.calendarRules[5L])
    }

    @Test fun appearanceOffersDirectThemeAndAccentChoices() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        compose.setContent {
            val state by model.state.collectAsState()
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
        }
        compose.onNodeWithText("Dark").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Violet accent").performScrollTo().performClick().assertIsSelected()
        assertEquals(ThemeMode.DARK, model.state.value.preferences.theme)
        assertEquals(Accent.VIOLET, model.state.value.preferences.accent)
        compose.onNodeWithContentDescription("Interface size").performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(1.2f) }
        assertEquals(120, model.state.value.preferences.interfaceSize)
    }
}
