package com.lunacalendar.app.widget

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.model.MarkerStyle
import com.lunacalendar.app.model.HolidayCalendar
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.app.ui.LunaTheme
import com.lunacalendar.core.vault.VaultCalendar
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class WidgetOptionsTest {
    @get:Rule val compose = createComposeRule()
    private var state by mutableStateOf(CalendarState(calendarAccess = true, vaultExists = true,
        preferences = Preferences(hiddenCalendars = setOf(3L)),
        calendars = listOf(DeviceCalendar(1, "Home", true, 0xff00857b.toInt()),
            DeviceCalendar(2, "School", true, 0xff575dc3.toInt()), DeviceCalendar(3, "Hidden system", true, 0)),
        privateCalendars = listOf(DeviceCalendar(-2, "Activities", true, 0xff167f71.toInt())),
        encryptedCalendars = listOf(VaultCalendar("Travel", 0xffc74679.toInt(), 1),
            VaultCalendar("Hidden encrypted", 0, 2, visible = false))))
    private var config by mutableStateOf(WidgetConfig())
    private var saved: WidgetConfig? = null
    private var canceled = false
    private var requested = false

    private fun show(kind: WidgetKind = WidgetKind.MONTH) {
        val editor = WidgetMarkerEditor()
        compose.setContent {
            LunaTheme(state.preferences) {
                Surface {
                    WidgetOptions(kind, state, config, { config = it }, { state = state.copy(unlocked = true) },
                        { requested = true }, { canceled = true }, { saved = config }, editor)
                }
            }
        }
    }

    @Test fun monthMarkersStartFromAppAndAllowIndependentOverrides() {
        val app = EventMarkers(MarkerStyle.CORNERS, encryptedStyle = MarkerStyle.COMPACT)
        state = state.copy(preferences = state.preferences.copy(eventMarkers = app))
        config = WidgetConfig(wrapTitles = true, privacy = WidgetPrivacy.BUSY, privateCalendars = setOf(-2L))
        val initial = config
        show()
        compose.onNode(hasText("Event markers") and hasText("Follow app")).performClick()
        compose.onNodeWithText("Follow app").assertIsSelected()
        compose.onNodeWithText("Full month").assertDoesNotExist()
        compose.onNodeWithText("Month").assertIsDisplayed()
        compose.onNodeWithText("Agenda").assertIsDisplayed()
        compose.onNodeWithText("Default style").assertDoesNotExist()
        compose.onNodeWithText("This widget").performClick()
        compose.runOnIdle { assertEquals(app, config.eventMarkers) }
        fun choose(label: String, value: String) {
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNode(hasText(value) and hasAnyAncestor(isPopup())).performScrollTo().performClick()
        }
        choose("Private", "Hidden")
        choose("Holiday", "Full icons")
        val custom = app.copy(privateStyle = MarkerStyle.HIDDEN, holidayStyle = MarkerStyle.FULL_ICONS)
        compose.onNodeWithText("Follow app").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(initial, config)
            state = state.copy(preferences = state.preferences.copy(eventMarkers = EventMarkers()))
        }
        compose.onNodeWithText("This widget").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNode(hasText("Event markers") and hasText("Custom")).assertIsDisplayed()
        assertNull(saved)
        assertFalse(canceled)
        compose.onNodeWithText("Save").performClick()
        assertEquals(initial.copy(eventMarkers = custom), saved)
        assertEquals(EventMarkers(), state.preferences.eventMarkers)
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-night-mdpi")
    fun agendaCanChooseItsOwnStyleAndRejoinTheApp() {
        config = WidgetConfig(agendaDays = 1)
        show(WidgetKind.AGENDA)
        compose.onNodeWithText("Event markers").performClick()
        compose.onNodeWithText("This widget").performClick()
        compose.onNodeWithText("Month").assertDoesNotExist()
        compose.onNodeWithText("Full month").assertDoesNotExist()
        compose.onNodeWithText("Backgrounds").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNode(hasText("Event markers") and hasText("Backgrounds")).performClick()
        compose.onNodeWithText("This widget").assertIsSelected()
        compose.onNodeWithText("Follow app").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNode(hasText("Event markers") and hasText("Follow app")).assertIsDisplayed()
        compose.onNodeWithText("Save").performClick()
        assertEquals(WidgetConfig(agendaDays = 1), saved)
    }

    @Test fun agendaDisplayOptionsAreSavedForThisWidget() {
        show(WidgetKind.AGENDA)
        compose.onNodeWithText("2 weeks").assertIsDisplayed()
        compose.onNodeWithText("Wrap titles to two lines").assertIsOff().performClick().assertIsOn()
        val range = compose.onNodeWithContentDescription("Agenda range")
        range.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(1f) }
        compose.onNodeWithText("1 day").assertIsDisplayed()
        range.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(31f) }
        compose.onNodeWithText("1 month").assertIsDisplayed()
        compose.onNodeWithText("Save").performClick()
        assertEquals(WidgetConfig(agendaDays = AGENDA_MONTH, wrapTitles = true), saved)
    }

    @Test fun defaultHiddenCanOfferTemporaryRevealWithoutPersistentDetails() {
        show()
        compose.onNodeWithText("Month widget").assertIsDisplayed()
        compose.onNodeWithContentDescription("Agenda range").assertDoesNotExist()
        compose.onNodeWithText("Wrap titles to two lines").assertIsOff()
        compose.onNodeWithText("Hidden").assertIsSelected()
        compose.onNodeWithText("Off").assertIsSelected()
        compose.onNodeWithText("Activities").assertIsOff()
        compose.onNodeWithText("Travel").assertDoesNotExist()
        compose.onNodeWithText("Encrypted calendars").assertDoesNotExist()
        compose.onNodeWithText("5 min").performScrollTo().performClick()
        compose.onNodeWithText("after the reveal ends", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Travel").assertDoesNotExist()
        compose.onNodeWithText("Unlock to choose calendars").performScrollTo().performClick()
        compose.onNodeWithText("Personal").performScrollTo().assertIsOn().performClick()
        compose.onNodeWithText("Travel").performScrollTo().assertIsOn()
        compose.onNodeWithText("Hidden encrypted").assertDoesNotExist()
        compose.onNodeWithText("Hidden system").assertDoesNotExist()
        compose.onNodeWithText("Save").performClick()
        assertEquals(WidgetConfig(encryptedCalendars = setOf(1L), revealMinutes = 5), saved)
    }

    @Test @Config(qualifiers = "en-rUS-w844dp-h430dp-land-night-mdpi")
    fun overlappingSystemAndVaultIdsRemainIndependentWhenChoosingOnlyNoneAndAll() {
        state = state.copy(unlocked = true)
        config = WidgetConfig(privacy = WidgetPrivacy.BUSY)
        show(WidgetKind.AGENDA)
        compose.onNodeWithText("Agenda widget").assertIsDisplayed()
        compose.onNodeWithContentDescription("Only Home").performScrollTo().performClick()
        compose.onNodeWithText("All system calendars").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Indeterminate))
        compose.onNodeWithText("All encrypted calendars").performScrollTo().assertIsOn().performClick()
        compose.onNodeWithText("Personal").assertIsOff()
        assertEquals(emptySet<Long>(), config.encryptedCalendars)
        compose.onNodeWithText("All encrypted calendars").performClick()
        assertNull(config.encryptedCalendars)
        compose.onNodeWithContentDescription("Only Personal").performScrollTo().performClick()
        compose.onNodeWithText("Home").assertIsOn()
        compose.onNodeWithText("Travel").assertIsOff()
        compose.onNodeWithText("All system calendars").performScrollTo().performClick().assertIsOn().performClick().assertIsOff()
        assertNull(saved)
        compose.onNodeWithText("Save").performClick()
        assertEquals(WidgetConfig(system = emptySet(), encryptedCalendars = setOf(0L), privacy = WidgetPrivacy.BUSY), saved)
        compose.runOnIdle { state = state.copy(unlocked = false) }
        compose.onNodeWithText("Travel").assertDoesNotExist()
        compose.onNodeWithText("Personal").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-mdpi")
    fun narrowScreenCanChooseEveryModeAndFullDoesNotOfferReveal() {
        state = state.copy(unlocked = true)
        config = WidgetConfig(encryptedCalendars = setOf(0L), revealMinutes = 15)
        show()
        for (privacy in WidgetPrivacy.entries) {
            compose.onNodeWithText(privacy.label).performScrollTo().performClick().assertIsSelected()
            assertEquals(privacy, config.privacy)
            assertEquals(setOf(0L), config.encryptedCalendars)
        }
        assertEquals(0, config.revealMinutes)
        compose.onNodeWithText("Temporary reveal").assertDoesNotExist()
        compose.onNodeWithText("launcher", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Travel").performScrollTo().assertIsOff()
        compose.onNodeWithContentDescription("Back").performClick()
        assertTrue(canceled)
        assertNull(saved)
    }

    @Test fun permanentModeAndTemporaryRevealHaveSeparateDisclosures() {
        show(WidgetKind.AGENDA)
        compose.onNodeWithText("Titles").performScrollTo().performClick()
        compose.onNodeWithText("1 min").performScrollTo().performClick()
        compose.onNodeWithText("stay visible", substring = true).assertIsDisplayed()
        compose.onNodeWithText("after the reveal ends", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("15 min").performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals(WidgetConfig(privacy = WidgetPrivacy.TITLES, revealMinutes = 15), saved)
    }

    @Test fun holidayChoicesAreIndependentAndOmitHiddenCalendars() {
        state = state.copy(vaultExists = false, preferences = state.preferences.copy(holidays = listOf(
            HolidayCalendar("US-NY", "New York"), HolidayCalendar("CA", "Canada"),
            HolidayCalendar("FR", "France", visible = false))))
        show()
        compose.onNodeWithText("All holiday calendars").performScrollTo().assertIsOn().performClick().assertIsOff()
        assertEquals(emptySet<String>(), config.holidayCalendars)
        compose.onNodeWithText("All holiday calendars").performClick().assertIsOn()
        assertNull(config.holidayCalendars)
        compose.onNodeWithContentDescription("Only New York").performScrollTo().performClick()
        compose.onNodeWithText("Canada").performScrollTo().assertIsOff()
        compose.onNodeWithText("New York").assertIsOn()
        compose.onNodeWithText("France").assertDoesNotExist()
        compose.onNodeWithText("All system calendars").assertIsOn()
        compose.onNodeWithText("Save").performClick()
        assertEquals(WidgetConfig(holidayCalendars = setOf("US-NY")), saved)
    }

    @Test fun accountCalendarsAreExplicitPerWidgetAndLimitedToVisibleSelections() {
        val account = DeviceCalendar(5, "Office", false, 0xff458178.toInt(), isAccount = true)
        state = state.copy(vaultExists = false, accountCalendars = listOf(account,
            account.copy(id = 6, name = "Team"), account.copy(id = 7, name = "Hidden work")),
            preferences = state.preferences.copy(hiddenCalendars = setOf(3L, 7L)))
        show()
        compose.onNodeWithText("All system calendars").assertIsOn()
        compose.onNodeWithText("Hidden work").assertDoesNotExist()
        compose.onNodeWithText("All account calendars").performScrollTo().assertIsOff().performClick()
        assertEquals(setOf(5L, 6L), config.accountCalendars)
        assertNull(config.system)
        compose.onNodeWithContentDescription("Only Office").performScrollTo().performClick()
        compose.onNodeWithText("Team").assertIsOff()
        compose.onNodeWithText("Office").assertIsOn()
        compose.runOnIdle { state = state.copy(preferences = state.preferences.copy(showAccountCalendars = false)) }
        compose.onNodeWithText("Account calendars").assertDoesNotExist()
        compose.onNodeWithText("Office").assertDoesNotExist()
        compose.onNodeWithText("Save").performClick()
        assertEquals(WidgetConfig(accountCalendars = setOf(5L)), saved)
    }

    @Test fun ordinaryCalendarNeedsNoVaultAndCanRequestPermission() {
        state = CalendarState()
        show()
        compose.onNodeWithText("Encrypted events").assertDoesNotExist()
        compose.onNodeWithText("Allow calendar access").performClick()
        assertTrue(requested)
        compose.runOnIdle { state = state.copy(calendarBusy = true) }
        compose.onNodeWithText("Allow calendar access").assertIsNotEnabled()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Back").assertIsNotEnabled()
    }

    @Test fun privateCalendarsAreOptInWithoutProviderAccessOrVault() {
        state = state.copy(calendarAccess = false, vaultExists = false,
            preferences = Preferences(hiddenCalendars = setOf(-4L)),
            privateCalendars = state.privateCalendars + listOf(DeviceCalendar(-3L, "Study", true, 0),
                DeviceCalendar(-4L, "Hidden private", true, 0)))
        show()
        compose.onNodeWithText("even when the vault is locked", substring = true).assertIsDisplayed()
        compose.onNodeWithText("All private calendars").assertIsOff().performClick()
        assertNull(config.privateCalendars)
        compose.onNodeWithText("Activities").assertIsOn()
        compose.onNodeWithText("Hidden private").assertDoesNotExist()
        compose.onNodeWithContentDescription("Only Study").performClick()
        compose.onNodeWithText("Activities").assertIsOff()
        compose.onNodeWithText("Study").assertIsOn()
        compose.onNodeWithText("Save").performClick()
        assertEquals(WidgetConfig(privateCalendars = setOf(-3)), saved)
        assertFalse(requested)
        assertFalse(state.unlocked)
    }
}
