package com.lunacalendar.app.ui

import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.model.CalendarImportOptions
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.Prompt
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.Event
import com.lunacalendar.core.ImportedCalendar
import com.lunacalendar.core.SkipReason
import com.lunacalendar.core.SkippedEntry
import com.lunacalendar.core.vault.VaultCalendar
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
@Config(sdk = [35], qualifiers = "en-rUS-w320dp-h620dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CalendarCategoriesTest {
    @get:Rule val compose = createComposeRule()
    private val start = LocalDate.of(2027, 2, 1).atStartOfDay()
    private val event = Event(calendarId = -1, title = "Class", start = start, end = start.plusDays(1), allDay = true)
    private val imported = ImportedCalendar("Schedule", null, listOf(
        event.copy(categories = listOf("Studio", "Workshop")),
        event.copy(categories = listOf("Studio")),
        event,
    ), listOf(SkippedEntry(4, "Workshop", start.toLocalDate(), SkipReason.CANCELLED)))

    @Test fun importCountsEachSelectedEventOnceAndDisablesAnEmptySelection() {
        var options by mutableStateOf(CalendarImportOptions("Schedule"))
        var saved: CalendarImportOptions? = null
        compose.setContent {
            LunaTheme(Preferences()) {
                CalendarOptions(options, { options = it }, imported = imported) { saved = it }
            }
        }
        compose.onNodeWithText("3 events · 1 skipped").assertIsDisplayed()
        compose.onNodeWithText("Categories").performClick()
        compose.onNodeWithText("Studio").assertIsOn().assert(hasText("2"))
        compose.onNodeWithText("Workshop").assertIsOn().assert(hasText("1"))
        compose.onNodeWithText("Uncategorized").assertIsOn()
        compose.onNodeWithText("None").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("0 events · 1 skipped").assertIsDisplayed()
        compose.onNodeWithText("Import").assertIsNotEnabled()
        compose.onNodeWithText("Categories").performClick()
        compose.onNodeWithText("Workshop").assertIsOff().performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("1 event · 1 skipped").assertIsDisplayed()
        compose.onNodeWithText("1 of 3").assertIsDisplayed()
        compose.onNodeWithText("Import").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(CalendarImportOptions("Schedule", CalendarRule(hiddenCategories = setOf("Studio", ""))), saved)
        }
    }

    @Test fun importsWithoutLabelsNeedNoCategorySelection() {
        compose.setContent {
            LunaTheme(Preferences()) {
                CalendarOptions(CalendarImportOptions("Schedule"), {}, imported = imported.copy(events = listOf(event))) {}
            }
        }
        compose.onNodeWithText("Categories").assertDoesNotExist()
        compose.onNodeWithText("Import").assertIsEnabled()
    }

    @Test fun entirelySkippedFilesOpenTheReportAndBackReleasesIt() {
        val app = RuntimeEnvironment.getApplication()
        val model = CalendarViewModel(app)
        val uri = Uri.parse("content://test/skipped.ics")
        val data = "BEGIN:VCALENDAR\n" + (1..8).joinToString("\n") {
            "BEGIN:VEVENT\nDTSTART:2027020$it\nSUMMARY:Event $it\nSTATUS:CANCELLED\nEND:VEVENT"
        } + "\nEND:VCALENDAR"
        shadowOf(app.contentResolver).registerInputStream(uri, data.byteInputStream())
        compose.setContent {
            val state by model.state.collectAsState()
            LunaTheme(state.preferences) { SettingsScreen(state, model, {}, { model.readCalendar(uri) }, {}) }
        }
        compose.onNodeWithText("Import calendar").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5000) {
            compose.onAllNodesWithText("Skipped events").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Import").assertDoesNotExist()
        compose.onNodeWithText("Search skipped events").performTextInput("event 8")
        compose.onNodeWithText("Event 8").assertIsDisplayed()
        compose.onNodeWithText("Feb 8, 2027 · Event 8").assertIsDisplayed()
        compose.onNodeWithText("Cancelled event").assertIsDisplayed()
        compose.onNodeWithText("1 of 8").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Skipped events").assertDoesNotExist()
        assertNull(model.state.value.importing)
    }

    @Test fun encryptedImportWithoutCalendarAccessSurvivesCancelledAuthentication() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(*calendarPermissions)
        val model = CalendarViewModel(app)
        val uri = Uri.parse("content://test/schedule.ics")
        val file = """
            BEGIN:VCALENDAR
            NAME:Schedule
            BEGIN:VEVENT
            DTSTART:20270201
            CATEGORIES:Studio
            BEGIN:VALARM
            ACTION:DISPLAY
            TRIGGER:-PT15M
            END:VALARM
            END:VEVENT
            BEGIN:VEVENT
            DTSTART:20270202
            CATEGORIES:Workshop
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        shadowOf(app.contentResolver).registerInputStream(uri, file.byteInputStream())
        var access = 0
        var notifications = 0
        compose.setContent {
            val state by model.state.collectAsState()
            LunaTheme(state.preferences) {
                if (state.prompt == Prompt.CREATE) PasswordPrompt(Prompt.CREATE, state, model)
                else SettingsScreen(state, model, { access++ }, { model.readCalendar(uri) }, { notifications++ })
            }
        }
        compose.onNodeWithText("Import calendar").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5000) {
            compose.onAllNodesWithText("Encrypted").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Import").assertIsNotEnabled()
        compose.onNodeWithText("Allow calendar access").performClick()
        compose.onNodeWithText("Encrypted").assertIsNotSelected().performClick()
        compose.onNodeWithText("Allow calendar access").assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("Calendar name")).performTextReplacement("Evening classes")
        compose.onNodeWithText("Categories").performClick()
        compose.onNodeWithText("Workshop").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Import").assertIsEnabled().performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Encrypted").assertIsSelected()
        compose.onNodeWithText("Evening classes").assertIsDisplayed()
        compose.onNodeWithText("1 of 2").assertIsDisplayed()
        compose.onNodeWithText("Apps with calendar access can read these events.").assertDoesNotExist()
        assertEquals(1, access)
        assertEquals(0, notifications)
        assertEquals(setOf("Workshop"), model.state.value.importOptions?.rule?.hiddenCategories)
    }

    @Test fun privateCalendarOptionsStaySeparateFromAMatchingSystemIdAndCloseOnLock() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val system = DeviceCalendar(9, "School", true, 0)
        val privateCalendar = VaultCalendar("Studio", 0xff225599.toInt(), id = 9,
            timedReminders = listOf(30), hiddenCategories = setOf("Workshops"), visible = false)
        var state by mutableStateOf(CalendarState(calendarAccess = true, calendars = listOf(system),
            encryptedCalendars = listOf(privateCalendar), encryptedCategoryCounts = mapOf(9L to mapOf("Classes" to 2)),
            vaultExists = true, unlocked = true))
        compose.setContent {
            LunaTheme(state.preferences) { SettingsScreen(state, model, {}, {}, {}) }
        }
        compose.onNodeWithContentDescription("Show School").assertIsOn()
        compose.onNodeWithContentDescription("Show encrypted calendar Studio").assertIsOff()
        compose.onNode(hasText("Studio") and hasText("Encrypted")).performClick()
        compose.onNode(hasText("Encrypted") and isSelectable()).assertDoesNotExist()
        compose.onNodeWithText("30 minutes before").assertIsDisplayed()
        compose.onNodeWithText("Categories").performClick()
        compose.onNodeWithText("Workshops").assertIsOff().performClick()
        compose.onNodeWithText("Classes").assertIsOn().performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Remove calendar").performScrollTo().performClick()
        compose.onNodeWithText("Remove calendar?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Save").performClick()
        assertTrue(model.state.value.preferences.calendarRules.isEmpty())
        compose.onNodeWithText("School").performClick()
        compose.onNodeWithText("30 minutes before").assertDoesNotExist()
        compose.onNodeWithText("Categories").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Studio").performClick()
        compose.onNodeWithText("Categories").performClick()
        compose.runOnIdle { state = state.copy(unlocked = false) }
        compose.onNodeWithText("Workshops").assertDoesNotExist()
        compose.onNodeWithText("Studio").assertDoesNotExist()
        compose.onNodeWithText("School").assertIsDisplayed()
    }

    @Test fun editingCategoryVisibilityCanBeCancelledAndPreservesColorAndReminders() {
        val calendar = DeviceCalendar(9, "Schedule", true, 0, imported = true,
            categoryCounts = mapOf("Studio" to 2, "Workshop" to 1, "" to 1))
        val initial = CalendarRule(0xff225599.toInt(), listOf(30), hiddenCategories = setOf("Studio"))
        var options by mutableStateOf(CalendarImportOptions(calendar.name, initial))
        var saved: CalendarRule? = null
        compose.setContent {
            LunaTheme(Preferences()) {
                CalendarOptions(options, { options = it }, calendar = calendar) { saved = it.rule }
            }
        }
        compose.onNodeWithText("2 of 3").assertIsDisplayed()
        compose.onNodeWithText("Categories").performClick()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Categories").performClick()
        compose.onNodeWithText("Studio").assertIsOff().performClick()
        compose.onNodeWithText("Workshop").assertIsOn().performClick()
        compose.onNodeWithText("Uncategorized").assertIsOn().performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("1 of 3").assertIsDisplayed()
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(initial.copy(hiddenCategories = setOf("Workshop", "")), saved) }
    }

    @Test fun searchRestrictsBulkChangesToMatchingCategories() {
        val names = (1..10).associate { "Group $it" to it }
        var saved: Set<String>? = null
        compose.setContent {
            LunaTheme(Preferences()) { CategoryPicker(names, names.keys, close = {}) { saved = it } }
        }
        val search = compose.onNode(hasSetTextAction())
        search.performTextReplacement("group 1")
        compose.onNodeWithText("None").performClick()
        compose.onNodeWithText("Group 1").assertIsOff()
        compose.onNodeWithText("Group 10").assertIsOff()
        search.performTextReplacement("10")
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertEquals(names.keys - "Group 1", saved) }
    }

    @Test fun eventPickerAddsTrimmedCustomLabelsAlongsideExistingOnes() {
        var saved: Set<String>? = null
        compose.setContent {
            LunaTheme(Preferences()) {
                CategoryPicker(mapOf("Studio" to 0), setOf("Studio"), allowNew = true, close = {}) { saved = it }
            }
        }
        val field = compose.onNode(hasSetTextAction())
        val add = compose.onNodeWithContentDescription("Add category")
        field.performTextReplacement(" ")
        add.assertIsNotEnabled()
        field.performTextReplacement("  Design, research  ")
        add.performClick()
        compose.onNodeWithText("Design, research").assertIsOn()
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertEquals(setOf("Studio", "Design, research"), saved) }
    }
}
