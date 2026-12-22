package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.ImportedCalendar
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.SkipReason
import com.lunacalendar.core.SkippedEntry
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
class CalendarTransferScreenTest {
    @get:Rule val compose = createComposeRule()
    private val day = LocalDate.of(2026, 12, 15)
    private val calendar = DeviceCalendar(2, "Luna Calendar", true, 0)
    private val shared = Event(1, 2, "Team lunch", day.atTime(12, 0), day.atTime(13, 0),
        location = "Café", repeat = Repeat.WEEKLY, color = 0xff3277c8.toInt())

    @Test fun exportUsesOneActionForThreeFormatsAndIndependentSourceChoices() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        model.transfers.exportMenu()
        model.transfers.setExportOptions(ExportOptions(privateCalendars = setOf(-2L)))
        var selected: TransferFile? = null
        compose.setContent {
            val live by model.state.collectAsState()
            val state = live.copy(calendarAccess = true, calendars = listOf(calendar, calendar.copy(id = 5,
                name = "School", color = 0xff38805d.toInt())), vaultExists = true,
                privateCalendars = listOf(calendar.copy(id = -2, name = "Personal")))
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}, { selected = it }) } }
        }
        compose.onNodeWithText("Encrypted backup").assertIsSelected()
        compose.onNodeWithText(".ics").assertIsDisplayed()
        compose.onNodeWithText("Plaintext backup").performClick()
        compose.onNodeWithText("Include attachments").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText("School").performClick().assertIsOff()
        compose.onNodeWithText("Personal").performScrollTo().assertIsOn()
        compose.onNodeWithText("Export").performClick()
        assertEquals(TransferFile.PLAIN, selected)
        assertEquals(setOf(calendar.id), model.state.value.exportOptions.system)
        compose.onNodeWithText(".ics").performScrollTo().performClick()
        compose.onNodeWithText("Include attachments").assertDoesNotExist()
        compose.onNodeWithText("Personal").performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("All encrypted events").performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Export").performClick()
        assertEquals(TransferFile.ICS, selected)
        assertTrue(model.state.value.exportOptions.includesEncrypted)
        assertEquals(setOf(-2L), model.state.value.exportOptions.privateCalendars)
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-mdpi")
    fun encryptedBackupRestoreDisclosesDestinations() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val groups = listOf(RestoreGroup("Work", 0xff407acf.toInt(), EventStorage.SYSTEM, 18, 2),
            RestoreGroup("School", 0xff338053.toInt(), EventStorage.PRIVATE, 6, 0),
            RestoreGroup("Personal", 0xff407acf.toInt(), EventStorage.ENCRYPTED, 12, 1))
        val state = model.state.value.copy(settings = true, transfer = Transfer.Restore(groups, false), calendarAccess = true)
        compose.setContent {
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
        }
        compose.onNodeWithText("Original").assertIsSelected()
        compose.onNodeWithText("Merge matching calendars").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText("Include attachments").assertIsOn()
        compose.onNode(hasText("System") and isSelectable()).performClick()
        compose.onNodeWithText("Apps with calendar access", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Import").performClick()
        compose.onNodeWithText("Import to system calendars?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNode(hasText("Private") and isSelectable()).performClick()
        compose.onNodeWithText("Import").performClick()
        compose.onNodeWithText("Import without encryption?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNode(hasText("Encrypted") and isSelectable()).performClick()
        compose.onNodeWithText("Stores imported events in the encrypted vault.").assertIsDisplayed()
        compose.onNodeWithText("Merge matching calendars").assertIsOff()
        compose.onNodeWithText("All calendars").performScrollTo().performClick()
        compose.onNodeWithText("Import").assertIsNotEnabled()
        compose.onNodeWithText("Work").performScrollTo().performClick()
        compose.onNodeWithText("Merge matching calendars").assertDoesNotExist()
        compose.onNodeWithText("Import").assertIsEnabled()
    }

    @Test fun settingsExportUsesOnlyCheckedPreferences() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        var file: TransferFile? = null
        compose.setContent {
            val state by model.state.collectAsState()
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}, { file = it }) } }
        }
        compose.onNodeWithText("Export settings").performScrollTo().performClick()
        compose.onNodeWithText("None").performClick()
        compose.onNodeWithText("Export").assertIsNotEnabled()
        compose.onNodeWithText("Display").performClick()
        compose.onNodeWithText("Week numbers").assertIsOn().performClick()
        compose.onNodeWithText("View").assertIsOn()
        compose.onNodeWithText("Export").performClick()
        assertEquals(TransferFile.SETTINGS, file)
        val settings = model.state.value.transfer as Transfer.Settings
        assertTrue("view" in settings.selected)
        assertFalse("weekNumbers" in settings.selected)
        assertFalse("theme" in settings.selected)
    }

    @Test fun warningsRequireOptInAndFilteringLeavesHiddenSelectionsAlone() {
        val prefs = Preferences(blockScreenshots = true)
        val file = java.io.ByteArrayOutputStream()
        com.lunacalendar.app.data.writeSettings(file, prefs.copy(blockScreenshots = false, weekNumbers = true), emptyList())
        val review = com.lunacalendar.app.data.reviewSettings(file.toByteArray().inputStream(), prefs, emptyList())
        var page by mutableStateOf(Transfer.Settings(true, review.rows))
        compose.setContent {
            LunaTheme(prefs) { Surface { SettingsReview(page, false) { page = page.copy(selected = it) } } }
        }
        compose.onNodeWithText("Changes (2)").performClick()
        compose.onNodeWithText("Week numbers").assertIsOn()
        compose.onNodeWithText("Block screenshots").assertIsOff()
        compose.onNodeWithText("Warnings (1)").performClick()
        compose.onNodeWithText("Week numbers").assertDoesNotExist()
        compose.onNodeWithText("All").performClick()
        assertEquals(setOf("weekNumbers", "blockScreenshots"), page.selected)
        compose.onNodeWithText("None").performClick()
        assertEquals(setOf("weekNumbers"), page.selected)
    }

    @Test fun chooseEventsByNameWithinAnIcsImport() {
        val days = List(18) { index ->
            val start = day.plusDays(index.toLong()).atTime(10, 0)
            shared.copy(title = if (index % 3 == 0) "Training" else "Standup", start = start, end = start.plusHours(1))
        }
        val schedule = ImportedCalendar("Work", null, days)
        var options by mutableStateOf(CalendarImportOptions("Work"))
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface { CalendarOptions(options, { options = it }, imported = schedule) {} }
            }
        }
        compose.onNodeWithText("Events").performClick()
        compose.onNodeWithText("None").performClick()
        compose.onNodeWithText("Search events").performTextInput("train")
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("6 of 18").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("6 events").assertIsDisplayed()
        assertEquals((0..17).filterNot { it % 3 == 0 }.toSet(), options.excludedEvents)
    }

    @Test fun individualEncryptedCalendarsCanBeExcludedFromABackup() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        model.transfers.exportMenu()
        model.transfers.setExportOptions(ExportOptions())
        compose.setContent {
            val snapshot by model.state.collectAsState()
            val state = snapshot.copy(settings = true, calendarAccess = true, calendars = listOf(calendar),
                vaultExists = true, unlocked = true, encryptedCategoryCounts = mapOf(0L to emptyMap()),
                encryptedCalendars = listOf(com.lunacalendar.core.vault.VaultCalendar("Work", 0xff427658.toInt(), 2L)))
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
        }
        compose.onNodeWithText("Personal").assertIsOn().performClick()
        compose.onNodeWithText("Plaintext backup").performClick()
        compose.onNodeWithText("Include attachments").performClick()
        compose.onNodeWithText("Work").assertIsOn()
        compose.onNodeWithText("Luna Calendar").assertIsOn()
        assertEquals(ExportOptions(TransferFile.PLAIN, encryptedCalendars = setOf(2L), attachments = false),
            model.state.value.exportOptions)
    }

    @Test fun calendarPreviewSupportsCustomAlertsAndNameBeforeImport() {
        val pending = ImportedCalendar("School", 0xff575dc3.toInt(), listOf(shared), listOf(
            SkippedEntry(2, "Lab hours", day, SkipReason.SERIES_EXCEPTION),
            SkippedEntry(3, "Tutorial", day.plusDays(2), SkipReason.CANCELLED),
        ))
        var options by mutableStateOf(CalendarImportOptions("School"))
        var result: CalendarImportOptions? = null
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface {
                    CalendarOptions(options, { options = it }, imported = pending) { result = it }
                }
            }
        }
        compose.onNodeWithText("1 event · 2 skipped").assertIsDisplayed().performClick()
        compose.onNodeWithText("Lab hours").assertIsDisplayed()
        compose.onNodeWithText("Series has individual changes or exceptions").assertIsDisplayed()
        compose.onNodeWithText("Tutorial").assertIsDisplayed()
        compose.onNodeWithText("Cancelled event").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Encrypted").assertIsNotSelected()
        compose.onNodeWithText("Apps with calendar access can read these events.").assertIsDisplayed()
        compose.onNodeWithText("Timed").performScrollTo().performClick()
        compose.onNodeWithText("15 min").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNode(hasText("Calendar name") and hasSetTextAction()).performTextReplacement("Class")
        compose.onNodeWithText("Encrypted").performClick().assertIsSelected()
        compose.onNodeWithText("Apps with calendar access can read these events.").assertDoesNotExist()
        compose.onNodeWithText("The original file stays unchanged.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Import").performClick()
        assertEquals(CalendarImportOptions("Class", CalendarRule(timedReminders = listOf(15)), EventStorage.ENCRYPTED), result)
    }
}
