package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import java.time.LocalDateTime
import java.time.ZoneId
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
class ExportSchedulesScreenTest {
    @get:Rule val compose = createComposeRule()
    private val folder = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FBackups"
    private val start = LocalDateTime.of(2026, 12, 15, 18, 30)
    private var plan by mutableStateOf(ExportPlan(start = start, options = ExportOptions(encryptedCalendars = emptySet())))
    private var state by mutableStateOf(CalendarState(calendarAccess = true,
        calendars = listOf(DeviceCalendar(2, "Home", true, 0xff00857b.toInt()),
            DeviceCalendar(3, "School", true, 0xff575dc3.toInt())),
        vaultExists = true, unlocked = true, encryptedCategoryCounts = mapOf(0L to emptyMap())))
    private var submitted = false
    private var password: CharArray? = null
    private var confirmed = false

    private fun editor(original: ExportPlan? = null) {
        compose.setContent {
            LunaTheme(state.preferences) {
                Surface {
                    ExportPlanEditor(state, plan, original, false, {}, { plan = it }, {},
                        { state = state.copy(unlocked = true) }, { plan = plan.copy(folder = folder) }) { secret, consent ->
                        password = secret
                        confirmed = consent
                        submitted = true
                    }
                }
            }
        }
    }

    @Test fun choosingFrequencyFolderAndPasswordDoesNotChangeSources() {
        editor()
        val save = compose.onNodeWithText("Save")
        save.assertIsNotEnabled()
        compose.onNodeWithText("Backup password").assertDoesNotExist()
        compose.onNodeWithText("Every").performTextReplacement("2")
        compose.onNodeWithText("days").performClick()
        compose.onNodeWithText("weeks").performClick()
        compose.onNodeWithText("Choose folder").performClick()
        assertEquals(2, plan.every)
        assertEquals(ExportUnit.WEEKS, plan.unit)
        assertEquals(folder, plan.folder)
        compose.onNodeWithText("Internal storage/Documents/Backups").assertIsDisplayed()
        compose.onNodeWithText("School").performScrollTo().performClick().assertIsOff()
        compose.onNodeWithText("Include attachments").performScrollTo().performClick().assertIsOff()
        compose.onNodeWithText("Backup password").performScrollTo().performTextInput("password")
        compose.onNodeWithText("Confirm password").performScrollTo().performTextInput("mistyped")
        compose.onNodeWithText("Passwords differ").assertExists()
        save.assertIsNotEnabled()
        compose.onNodeWithText("Confirm password").performTextReplacement("password")
        compose.onNodeWithText("Every").performScrollTo().performTextReplacement("0")
        save.assertIsNotEnabled()
        compose.onNodeWithText("Every").performTextReplacement("2")
        save.assertIsEnabled().performClick()
        assertTrue(submitted)
        assertFalse(confirmed)
        assertArrayEquals("password".toCharArray(), password)
        assertEquals(ExportOptions(system = setOf(2L), encryptedCalendars = emptySet(), attachments = false), plan.options)
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-mdpi")
    fun encryptedCalendarNeedsUnlockAndExplicitConsentEveryTime() {
        state = state.copy(unlocked = false, calendarAccess = false, calendars = emptyList())
        plan = plan.copy(folder = folder, options = ExportOptions(TransferFile.ICS, emptySet(), setOf(0L)))
        editor()
        compose.onNodeWithText("Save").assertDoesNotExist()
        compose.onAllNodesWithText("Unlock").onFirst().performClick()
        compose.onNodeWithText(".ics").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Format").assertExists()
        compose.onNodeWithText("Include attachments").assertDoesNotExist()
        compose.onNodeWithText("Personal").performScrollTo().assertIsOn()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Anyone with access to this folder", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertFalse(submitted)
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Schedule plaintext exports").performClick()
        assertTrue(confirmed)
        assertNull(password)
    }

    @Test fun privateCalendarExportNeedsConsentWithoutUnlockOrSystemPermissions() {
        state = CalendarState(privateCalendars = listOf(DeviceCalendar(-2, "Personal", true, 0)))
        plan = plan.copy(folder = folder,
            options = ExportOptions(TransferFile.ICS, emptySet(), emptySet(), privateCalendars = setOf(-2L)))
        editor()
        compose.onNodeWithText("Personal").performScrollTo().assertIsOn()
        compose.onNodeWithText("Unlock").assertDoesNotExist()
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        compose.onNodeWithText("can read your private events", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Schedule plaintext exports").performClick()
        assertTrue(confirmed)
        assertNull(password)
    }

    @Test fun holidayDetailsAreSelectedByCountryAndRequireConsentEvenWithoutOtherSources() {
        state = CalendarState(holidayCountries = setOf("US", "CA"))
        plan = plan.copy(folder = folder, options = state.defaultExportOptions().copy(format = TransferFile.ICS))
        editor()
        compose.onNodeWithText("Holiday details").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("All").performScrollTo().assertIsOn().performClick()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Canada").performScrollTo().assertIsOff().performClick()
        assertEquals(setOf("CA"), plan.options.holidayCountries)
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        compose.onNodeWithText("can read your holiday details in every export", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Schedule plaintext exports").performClick()
        assertTrue(confirmed)
        assertNull(password)
    }

    @Test fun unavailableHolidayCountriesMustBeRemovedWithoutAddingNewCountries() {
        state = CalendarState(holidayCountries = setOf("CA", "CH"))
        plan = plan.copy(folder = folder, options = ExportOptions(TransferFile.ICS, emptySet(), emptySet(),
            holidayCountries = setOf("US", "CA")))
        editor(plan)
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Remove unavailable calendars").performScrollTo().performClick()
        assertEquals(setOf("CA"), plan.options.holidayCountries)
        compose.onNodeWithText("Save").assertIsEnabled()
    }

    @Test @Config(qualifiers = "en-rUS-w860dp-h450dp-land-night-mdpi")
    fun editingAnEncryptedBackupCanKeepItsPasswordAndPauseState() {
        plan = plan.copy(folder = folder, enabled = false)
        editor(plan)
        compose.onNodeWithText("Edit schedule").assertIsDisplayed()
        compose.onNodeWithText("Encrypted backup").assertIsDisplayed()
        compose.onNodeWithText("Backup password").assertIsDisplayed()
        compose.onNodeWithText("Save").performClick()
        assertTrue(submitted)
        assertFalse(plan.enabled)
        assertNull(password)
    }

    @Test fun settingsNeedNeitherCalendarAccessNorAPassword() {
        state = CalendarState(vaultExists = true)
        plan = plan.copy(folder = folder, options = ExportOptions(TransferFile.SETTINGS))
        editor()
        compose.onNodeWithText("Backup password").assertDoesNotExist()
        compose.onNodeWithText("Allow calendar access").assertDoesNotExist()
        compose.onNodeWithText("Save").performClick()
        assertTrue(submitted)
        assertFalse(confirmed)
        assertNull(password)
    }

    @Test fun replacingAnEncryptedScheduleStillRequiresUnlockAfterFolderPicker() {
        state = CalendarState(vaultExists = true)
        val original = plan.copy(folder = folder, options = ExportOptions(TransferFile.PLAIN, emptySet(), setOf(0L)))
        plan = original.copy(options = ExportOptions(TransferFile.SETTINGS))
        editor(original)
        compose.onNodeWithText("Save").assertDoesNotExist()
        compose.onAllNodesWithText("Unlock").onFirst().performClick()
        compose.onNodeWithText("Save").performClick()
        assertTrue(submitted)
        assertFalse(confirmed)
    }

    @Test fun missingCalendarsMustBeRemovedExplicitlyAndEmptyVaultNeedsNoPlaintextConsent() {
        state = state.copy(encryptedCategoryCounts = emptyMap())
        plan = plan.copy(folder = folder, options = ExportOptions(TransferFile.PLAIN, system = setOf(2L, 44L)))
        editor(plan)
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Remove unavailable calendars").performClick()
        assertEquals(setOf(2L), plan.options.system)
        compose.onNodeWithText("Save").performClick()
        assertTrue(submitted)
        assertFalse(confirmed)
    }

    @Test fun anEmptySystemCalendarListDoesNotPreventEncryptedSelection() {
        state = state.copy(calendars = emptyList())
        plan = plan.copy(folder = folder, options = ExportOptions(TransferFile.PLAIN, encryptedCalendars = setOf(0L)))
        editor()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("your encrypted events and their attachments", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertFalse(submitted)
    }

    @Test fun scheduleActionsTargetOnlyTheirRowAndDeletionRequiresConfirmation() {
        state = state.copy(unlocked = false)
        val last = start.minusDays(1).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val backup = plan.copy(folder = folder, last = last, options = ExportOptions(system = setOf(3L), encryptedCalendars = emptySet()))
        val paused = ExportPlan(start = start, enabled = false, folder = folder, options = ExportOptions(TransferFile.SETTINGS))
        val waiting = ExportPlan(start = start.minusDays(3), folder = folder, options = ExportOptions(TransferFile.ICS, emptySet(), setOf(0L)),
            issue = "Waiting for vault unlock")
        var toggled: ExportPlan? = null
        var running: ExportPlan? = null
        var editing: ExportPlan? = null
        var deleted: ExportPlan? = null
        compose.setContent {
            LunaTheme(state.preferences) {
                Surface {
                    ExportPlanList(state, listOf(backup, paused, waiting), emptySet(), false, {}, {},
                        { editing = it }, { plan, value -> toggled = plan.copy(enabled = value) },
                        { running = it }, { deleted = it })
                }
            }
        }
        compose.onNodeWithText("Waiting for vault unlock").assertIsDisplayed()
        compose.onNodeWithText("Every day · System · School").assertIsDisplayed()
        compose.onNodeWithText("Last", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Resume schedule").assertIsOff().performClick()
        assertEquals(paused.copy(enabled = true), toggled)
        compose.onAllNodesWithText("Run now")[1].performClick()
        assertEquals(paused, running)
        compose.onAllNodesWithContentDescription("Edit schedule")[0].performClick()
        assertEquals(backup, editing)
        compose.onAllNodesWithContentDescription("Delete schedule")[2].performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertNull(deleted)
        compose.onAllNodesWithContentDescription("Delete schedule")[2].performClick()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(waiting, deleted)
    }
}
