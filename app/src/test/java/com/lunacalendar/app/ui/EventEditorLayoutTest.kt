package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.Repeat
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
class EventEditorLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val day = LocalDate.of(2026, 12, 15)
    private val calendar = DeviceCalendar(2, "Luna Calendar", true, 0)
    private val personal = Event(1, title = "Dentist", start = day.atTime(9, 30), end = day.atTime(10, 15),
        location = "West 23rd St", reminders = listOf(15), color = 0xff3277c8.toInt())
    private val shared = Event(1, 2, "Team lunch", day.atTime(12, 0), day.atTime(13, 0),
        location = "Café", repeat = Repeat.WEEKLY, color = personal.color)

    @Test fun savingAnUnencryptedAttachmentCopyRequiresConfirmation() {
        val file = Attachment("example", "Registration.pdf", "application/pdf", 240000, "test")
        val event = personal.copy(attachments = listOf(file), categories = listOf("Health"),
            url = "https://example.org/appointment")
        val requests = mutableListOf<Attachment?>()
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface {
                    EventEditor(event, listOf(calendar), true, false, null, {}, {}, { _, _ -> }, { _, _ -> }, {}, {}, event,
                        onDocument = { requests.add(it) }, onExport = {})
                }
            }
        }
        compose.onNodeWithContentDescription("Open URL").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Attach file").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Registration.pdf").performScrollTo().performClick()
        compose.onNodeWithText("Save unencrypted copy?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(requests.isEmpty())
        compose.onNodeWithText("Registration.pdf").performClick()
        compose.onNodeWithText("Save a copy").performClick()
        assertEquals(listOf(file), requests)
    }

    @Test fun encryptedCalendarChangeShowsNewNameAndLossOfProtection() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val source = CalendarSource(5L, true)
        val work = com.lunacalendar.core.vault.VaultCalendar("Work", 0xff3277c8.toInt(), id = source.id)
        val state = CalendarState(unlocked = true, encryptedCalendars = listOf(work),
            privateCalendars = listOf(DeviceCalendar(-2, "Work", true, 0)),
            storageChange = StorageChange(source, true, com.lunacalendar.core.SeriesScope.ALL,
                EventStorage.PRIVATE, count = 10, pausesExports = true))
        compose.setContent {
            LunaTheme(state.preferences) { StorageChangeDialog(state, model) {} }
        }
        compose.onNodeWithText("lose vault protection", substring = true).assertIsDisplayed()
        compose.onNodeWithText("10 events will move to a new calendar named “Work (2)”", substring = true).assertIsDisplayed()
        compose.onNodeWithText("pause for review", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Move to Private").assertIsEnabled()
    }

    @Test fun storageChangeDialogShowsSeriesScopeAndWarnsBeforeUnlock() {
        val app = RuntimeEnvironment.getApplication() as LunaApplication
        val model = CalendarViewModel(app)
        val event = app.graph.privateCalendars.save(shared.copy(id = 0, calendarId = -2))
        model.resume()
        model.open(event)
        compose.setContent {
            val state by model.state.collectAsState()
            LunaTheme(state.preferences) {
                Surface {
                    state.editor?.let { editor ->
                        EventEditor(editor.original, emptyList(), state.unlocked, false, null, {}, {},
                            { _, _ -> }, { _, _ -> }, {}, {}, editor.draft, onMove = { model.moves.open() },
                            privateCalendars = state.privateCalendars)
                    }
                    if (state.storageChange != null) StorageChangeDialog(state, model) {}
                }
            }
        }
        // IO completion resumes on the paused Android main looper, independently
        // of Compose's frame clock.
        compose.waitUntil(10000) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            model.state.value.run { !loading && editor != null }
        }
        compose.onNodeWithText("Change storage").performClick()
        compose.waitUntil(10000) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            model.state.value.storageChange?.let { it.count != null || it.error != null } == true
        }
        assertNull(model.state.value.storageChange?.error)
        compose.onNodeWithText("This event only").performClick()
        compose.onNodeWithText("This and future events").performClick()
        compose.onNodeWithText("Encrypted").performClick()
        compose.onNodeWithText("Luna Calendar encrypts events and attachments in the vault.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("past access", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Set password").assertIsEnabled()
        compose.onNodeWithText("Move to Encrypted").assertDoesNotExist()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertNull(model.state.value.storageChange)
            assertEquals(event.id, model.state.value.editor?.original?.id)
            model.background()
        }
    }

    @Test fun leavingReminderPickerPreservesExistingReminders() {
        val event = shared.copy(reminders = listOf(0, 15, 120))
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface { EventEditor(event, listOf(calendar), false, false, null, {}, {}, { _, _ -> }, { _, _ -> }, {}, {}, event, onExport = {}) }
            }
        }
        compose.onNodeWithText("15 minutes before").assertIsDisplayed()
        compose.onNodeWithContentDescription("Add notification").performClick()
        compose.onNodeWithText("Date & time").assertExists()
        compose.onNodeWithText("Custom").assertIsDisplayed()
        compose.onNodeWithText("Before").performTextInput("33")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("2 hours before").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "en-rUS-w390dp-h844dp-night-mdpi")
    fun selectingADifferentCalendarChangesTheVisibleNotificationsOnANewDraft() {
        val school = DeviceCalendar(5, "School", true, 0xff358755.toInt())
        val calendars = listOf(calendar.copy(color = 0xff3277c8.toInt()), school)
        val rules = mapOf(
            calendar.id to CalendarRule(timedReminders = listOf(15, 1440)),
            school.id to CalendarRule(timedReminders = listOf(15, 30), allDayReminders = listOf(-540, 900)),
        )
        val event = shared.copy(id = 0, title = "", location = "", repeat = Repeat.NONE, color = null)
            .forCalendar(calendar.id, rules)
        var draft by mutableStateOf(event)
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface { EventEditor(event, calendars, false, false, null, {}, {}, { _, _ -> }, { _, _ -> }, {}, { draft = it }, draft, rules) }
            }
        }
        compose.onNodeWithText("1 day before").assertIsDisplayed()
        compose.onNodeWithText("Luna Calendar").performClick()
        compose.onNodeWithText("School").performClick()
        compose.onNodeWithText("1 day before").assertDoesNotExist()
        compose.onNodeWithText("30 minutes before").assertIsDisplayed()
        compose.onNodeWithText("All day").performClick()
        compose.onNodeWithText("1 day before at 9:00 AM").assertIsDisplayed()
        compose.onNodeWithText("On the day at 9:00 AM").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-night-mdpi")
    fun compactEventEditor() {
        val event = shared.copy(id = 0, title = "", repeat = Repeat.NONE, location = "")
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface { EventEditor(event, listOf(calendar), true, false, null, {}, {}, { _, _ -> }, { _, _ -> }, {}, {}, event) }
            }
        }
        compose.onNodeWithText("Schedule").assertIsDisplayed()
        compose.onNodeWithText("Time zone").assertIsDisplayed()
        compose.onNodeWithText("Location & URL").assertIsDisplayed()
        compose.onNodeWithText("Notes").assertIsDisplayed()
        compose.onNodeWithText("Schedule").performClick()
        compose.onNodeWithText("Attach file").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "en-rUS-w812dp-h375dp-land-mdpi")
    fun landscapeEventEditor() {
        val event = shared.copy(id = 0, repeat = Repeat.NONE, reminders = listOf(15))
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface { EventEditor(event, listOf(calendar), true, false, null, {}, {}, { _, _ -> }, { _, _ -> }, {}, {}, event) }
            }
        }
        val schedule = compose.onNodeWithText("Schedule").getUnclippedBoundsInRoot()
        val details = compose.onNodeWithText("Location & URL").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(details.left > schedule.right)
        compose.onNodeWithText("Café").assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("Location")).assertDoesNotExist()
    }

    @Test fun privateDraftWithoutCalendarAccessAndStorageDowngradeConfirmation() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val privateCalendar = DeviceCalendar(-2, "Personal", true, 0xff3277c8.toInt())
        val prefs = Preferences().withRule(-2, CalendarRule(timedReminders = listOf(30)))
        model.setPreferences(prefs)
        model.new(day, 10)
        compose.setContent {
            val state by model.state.collectAsState()
            val editor = checkNotNull(state.editor)
            LunaTheme(prefs) {
                Surface {
                    EventEditor(editor.original, emptyList(), false, false, null,
                        model::changeStorage, { fail("Calendar permission") }, { _, _ -> }, { _, _ -> }, {},
                        model::draft, editor.draft, prefs.calendarRules, privateCalendars = listOf(privateCalendar))
                }
            }
        }
        compose.onNodeWithText("System").assertIsSelected()
        compose.onNodeWithText("Private").performClick()
        compose.onNodeWithText("Allow calendar access").assertDoesNotExist()
        compose.onNodeWithText("Private").assertIsSelected()
        compose.onNodeWithText("30 minutes before").assertIsDisplayed()
        compose.onNodeWithText("Luna Calendar shows event titles", substring = true).assertIsDisplayed()
        compose.onNode(hasText("Title") and hasSetTextAction()).performTextInput("Guitar lesson")
        compose.onNodeWithText("System").performClick()
        compose.onNodeWithText("Switch to System?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Private").assertIsSelected()
        compose.onNodeWithText("Guitar lesson").assertIsDisplayed()
    }
}
