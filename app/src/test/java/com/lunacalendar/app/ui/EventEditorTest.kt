package com.lunacalendar.app.ui

import com.lunacalendar.core.EventStorage
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.SeriesScope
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
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class EventEditorTest {
    @get:Rule val compose = createComposeRule()
    private val start = LocalDate.of(2027, 5, 14).atTime(9, 0)
    private val event = Event(calendarId = 5, title = "", start = start, end = start.plusHours(1))
    private val calendars = listOf(DeviceCalendar(3, "Read", false, 0), DeviceCalendar(5, "Write", true, 0))
    private val saves = mutableListOf<Event>()
    private val scopes = mutableListOf<SeriesScope>()
    private val deletes = mutableListOf<Event>()

    @Composable
    private fun Editor(initial: Event, onExport: (() -> Unit)? = null) {
        var draft by remember { mutableStateOf(initial) }
        MaterialTheme {
            EventEditor(initial, calendars, true, false, null,
                onStorage = { draft = draft.copy(calendarId = if (it == EventStorage.ENCRYPTED) 0 else 5) },
                onCalendarAccess = {}, onSave = { value, scope -> saves.add(value); scopes.add(scope) },
                onDelete = { value, scope -> deletes.add(value); scopes.add(scope) },
                onClose = {}, onDraft = { draft = it }, draft = draft, onExport = onExport)
        }
    }

    @Test fun secondarySectionsStartClosedAndKeepTheirEditsAcrossPickers() {
        compose.setContent { Editor(event.copy(title = "Lunch")) }
        compose.onNodeWithText("Schedule").assert(hasStateDescription("Expanded"))
        compose.onNodeWithText("Location & URL").assert(hasStateDescription("Collapsed"))
        compose.onNodeWithText("URL").assertDoesNotExist()
        compose.onNodeWithText("Notes").assert(hasStateDescription("Collapsed"))
        compose.onNodeWithText("Schedule").performClick()
        compose.onNodeWithText("Start").assertDoesNotExist()
        compose.onNodeWithText("Location & URL").performClick()
        compose.onNode(hasSetTextAction() and hasText("Location")).performScrollTo().performTextInput("Park")
        compose.onNodeWithContentDescription("Event color").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        compose.onNodeWithText("Park").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Location & URL").performClick()
        compose.onNode(hasSetTextAction() and hasText("Location")).assertDoesNotExist()
        compose.onNodeWithText("Park").assertIsDisplayed()
        compose.onNodeWithText("Schedule").assert(hasStateDescription("Collapsed"))
        compose.onNodeWithText("Notes").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("Notes")).performScrollTo().performTextInput("Bring blanket")
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals("Park", saves.single().location)
            assertEquals("Bring blanket", saves.single().notes)
        }
    }

    @Test fun hiddenChangesStillPromptBeforeDiscard() {
        compose.setContent { Editor(event) }
        compose.onNodeWithText("Export .ics").assertDoesNotExist()
        compose.onNodeWithText("Notes").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("Notes")).performScrollTo().performTextInput("Notes draft")
        compose.onNode(hasText("Notes") and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Discard changes?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Notes draft").assertExists()
        assertTrue(saves.isEmpty())
    }

    @Test fun savedEventExportUsesOneTapUnlessThereAreEdits() {
        var exports = 0
        compose.setContent { Editor(event.copy(id = 1, title = "Class")) { exports++ } }
        compose.onNodeWithText("Export .ics").performClick()
        compose.onNode(hasSetTextAction() and hasText("Title")).performTextReplacement("Unsaved")
        compose.onNodeWithText("Export .ics").performClick()
        compose.onNodeWithText("Unsaved changes are excluded.").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(1, exports) }
        compose.onNodeWithText("Export .ics").performClick()
        compose.onNodeWithText("Export").performClick()
        compose.runOnIdle { assertEquals(2, exports) }
        compose.onNodeWithText("Unsaved").assertIsDisplayed()
        assertTrue(saves.isEmpty())
    }

    @Test fun savedPrivateSeriesConfirmsReadableCopyBeforeExporting() {
        var exports = 0
        compose.setContent { Editor(event.copy(id = 21, calendarId = -2, repeat = Repeat.DAILY)) { exports++ } }
        compose.onNodeWithText("Export .ics").performClick()
        compose.onNodeWithText("Export saved series?").assertIsDisplayed()
        compose.onNodeWithText("Anyone with the .ics file", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Export").performClick()
        compose.runOnIdle { assertEquals(1, exports) }
    }

    @Test fun savedEncryptedSeriesAlwaysConfirmsPlaintextBeforeExporting() {
        var exports = 0
        compose.setContent { Editor(event.copy(id = 21, calendarId = 0, repeat = Repeat.DAILY)) { exports++ } }
        compose.onNodeWithText("Export .ics").performClick()
        compose.onNodeWithText("Export saved series?").assertIsDisplayed()
        compose.onNodeWithText("Anyone with the .ics file", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(0, exports) }
        compose.onNodeWithText("Export .ics").performClick()
        compose.onNodeWithText("Export").performClick()
        compose.runOnIdle { assertEquals(1, exports) }
    }

    @Test fun longReminderListsCanBeCollapsedWithoutModifyingTheEvent() {
        val initial = event.copy(title = "Class", reminders = (1..25).toList())
        compose.setContent { Editor(initial) }
        compose.onNodeWithText("Notifications").assert(hasStateDescription("Collapsed")).performClick()
        compose.onNodeWithText("25 minutes before").assertExists()
        compose.onNodeWithContentDescription("Add notification").assertDoesNotExist()
        compose.onNodeWithText("Notifications").performClick()
        compose.onNodeWithText("25 notifications").assertIsDisplayed()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(initial, saves.single()) }
    }

    @Test fun switchingOffEncryptionRequiresConfirmationAndDoesNotSaveTheDraft() {
        compose.setContent { Editor(event) }
        compose.onNodeWithText("Encrypted").assertIsNotSelected().performClick()
        compose.onNodeWithText("Write").assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("Title")).performTextInput("Practice")
        compose.onNodeWithText("System").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Encrypted").assertIsSelected()
        compose.onNodeWithText("System").performClick()
        compose.onNodeWithText("Switch").performClick()
        compose.onNodeWithText("Encrypted").assertIsNotSelected()
        compose.onNodeWithText("Write").assertIsDisplayed()
        assertTrue(saves.isEmpty())
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(event.copy(title = "Practice"), saves.single()) }
    }

    @Test fun canEncryptWithoutCalendarAccessAndWaitsForUnlock() {
        val initial = event.copy(calendarId = -1)
        var draft by mutableStateOf(initial)
        var open by mutableStateOf(false)
        val requests = mutableListOf<EventStorage>()
        compose.setContent {
            MaterialTheme {
                EventEditor(initial, emptyList(), open, false, null, { requests.add(it) },
                    { fail("Unexpected calendar permission request") }, { value, _ -> saves.add(value) }, { _, _ -> }, {}, { draft = it }, draft)
            }
        }
        compose.onNode(hasSetTextAction() and hasText("Title")).performTextInput("Practice")
        compose.onNodeWithText("Encrypted").performClick()
        compose.onNodeWithText("Encrypted").assertIsNotSelected()
        compose.runOnIdle {
            assertEquals(listOf(EventStorage.ENCRYPTED), requests)
            assertTrue(saves.isEmpty())
            open = true
            draft = draft.copy(calendarId = 0)
        }
        compose.onNodeWithText("Encrypted").assertIsSelected()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(event.copy(calendarId = 0, title = "Practice"), saves.single()) }
    }

    @Test fun permissionGrantKeepsTextAndScheduleEnteredBeforeAccess() {
        val initial = event.copy(calendarId = -1)
        var draft by mutableStateOf(initial)
        var devices by mutableStateOf(emptyList<DeviceCalendar>())
        compose.setContent {
            MaterialTheme {
                EventEditor(initial, devices, false, false, null, {}, onCalendarAccess = {
                    devices = calendars
                    draft = draft.copy(calendarId = 5)
                }, { value, _ -> saves.add(value) }, { _, _ -> }, {}, { draft = it }, draft)
            }
        }
        compose.onNode(hasSetTextAction() and hasText("Title")).performTextInput("Breakfast")
        compose.onNodeWithText("All day").performClick()
        compose.onNodeWithText("Add notification").performScrollTo().performClick()
        compose.onNodeWithText("1 day").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Allow calendar access").performClick()
        compose.onNodeWithText("Write").assertIsDisplayed()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(event.asAllDay().copy(title = "Breakfast", reminders = listOf(900)), saves.single())
        }
    }

    @Test fun choosingADifferentCalendarPreservesTheDraftAndOnlyOffersWritableDestinations() {
        val destinations = calendars + DeviceCalendar(6, "Weekend", true, 0)
        compose.setContent {
            var draft by remember { mutableStateOf(event) }
            MaterialTheme {
                EventEditor(event, destinations, false, false, null, {}, {}, { value, _ -> saves.add(value) },
                    { _, _ -> }, {}, { draft = it }, draft)
            }
        }
        compose.onNode(hasSetTextAction() and hasText("Title")).performTextInput("Meeting")
        val trigger = compose.onNodeWithText("Write")
        val anchor = trigger.fetchSemanticsNode().layoutInfo.coordinates
        val right = anchor.positionOnScreen().x + anchor.size.width
        trigger.performClick()
        val menu = compose.onNode(isPopup()).fetchSemanticsNode().layoutInfo.coordinates
        assertEquals(right, menu.positionOnScreen().x + menu.size.width, 1f)
        compose.onNodeWithText("Read").assertDoesNotExist()
        compose.onNodeWithText("Weekend").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(event.copy(title = "Meeting", calendarId = 6), saves.single()) }
    }

    @Test fun arbitraryOpaqueColorsAreIndependentOfEncryptionAndCanBeReset() {
        compose.setContent { Editor(event.copy(title = "Dentist")) }
        compose.onNodeWithContentDescription("Event color").performClick()
        val hex = compose.onNode(hasSetTextAction() and hasText("Hex color"))
        hex.performTextReplacement("#wrong")
        compose.onNodeWithText("Apply").assertIsNotEnabled()
        hex.performTextReplacement("#12aBcD")
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Encrypted").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(0xff12abcd.toInt(), saves.single().color) }
        compose.onNodeWithContentDescription("Event color").performClick()
        compose.onNodeWithContentDescription("Blue").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertNotEquals(saves.first().color, saves.last().color) }
        compose.onNodeWithContentDescription("Event color").performClick()
        compose.onNodeWithText("Default").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(3, saves.size)
            assertTrue(saves.all { it.encrypted })
            assertNull(saves.last().color)
        }
    }

    @Test fun switchingCalendarsPrefillsEditableListsAndRemovingEverythingSavesAnEmptyList() {
        val initial = event.copy(title = "Class", reminders = listOf(30))
        val rules = mapOf(
            5L to CalendarRule(0xff00857b.toInt(), listOf(30), listOf(900)),
            6L to CalendarRule(timedReminders = listOf(15, 1440), allDayReminders = listOf(-540)),
        )
        val destinations = calendars + DeviceCalendar(6, "School", true, 0)
        compose.setContent {
            var draft by remember { mutableStateOf(initial) }
            MaterialTheme {
                EventEditor(initial, destinations, false, false, null, {}, {}, { value, _ -> saves.add(value) },
                    { _, _ -> }, {}, { draft = it }, draft, rules)
            }
        }
        compose.onNodeWithContentDescription("Event color").assert(hasStateDescription("#00857B"))
        compose.onNodeWithText("30 minutes before").assertIsDisplayed()
        compose.onNodeWithText("Write").performClick()
        compose.onNodeWithText("School").performClick()
        compose.onNodeWithText("30 minutes before").assertDoesNotExist()
        compose.onNodeWithText("15 minutes before").assertIsDisplayed()
        compose.onNodeWithText("1 day before").assertIsDisplayed()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("15 minutes before").performClick()
        compose.onNodeWithText("10 min").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithContentDescription("Remove 1 day before").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("All day").performClick()
        compose.onNodeWithText("On the day at 9:00 AM").assertIsDisplayed()
        compose.onNodeWithText("10 minutes before").assertDoesNotExist()
        compose.onNodeWithContentDescription("Remove On the day at 9:00 AM").performClick()
        compose.onNodeWithText("Add notification").performClick()
        compose.onNodeWithText("1 day").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("All day").performClick()
        compose.onNodeWithText("10 minutes before").assertIsDisplayed()
        compose.onNodeWithContentDescription("Remove 10 minutes before").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("All day").performClick()
        compose.onNodeWithText("1 day before at 9:00 AM").assertIsDisplayed()
        compose.onNodeWithText("All day").performClick()
        compose.onNodeWithText("School").performClick()
        compose.onNodeWithText("Write").performClick()
        compose.onNodeWithText("30 minutes before").assertIsDisplayed()
        compose.runOnIdle {
            val school = initial.copy(calendarId = 6)
            assertEquals(listOf(school.copy(reminders = listOf(15, 1440)), school.copy(reminders = listOf(10)),
                school.copy(reminders = emptyList())), saves)
        }
    }

    @Test fun existingSeriesHasFixedStorageAndDeletesOnlyAfterConfirmation() {
        val series = event.copy(id = 9, calendarId = 0, title = "Reading", repeat = Repeat.WEEKLY)
        compose.setContent { Editor(series) }
        compose.onNode(hasText("Encrypted") and isSelectable()).assertDoesNotExist()
        compose.onNodeWithText("Encrypted").assertIsDisplayed()
        compose.onNodeWithContentDescription("Delete event").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(deletes.isEmpty())
        compose.onNodeWithContentDescription("Delete event").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle {
            assertEquals(series, deletes.single())
            assertEquals(SeriesScope.THIS, scopes.single())
        }
        compose.onNodeWithContentDescription("Delete event").performClick()
        compose.onNodeWithText("Entire series").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle { assertEquals(SeriesScope.ALL, scopes.last()) }
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("This event only").assertIsSelected()
        compose.onNodeWithText("This and past events").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle { assertEquals(SeriesScope.PAST, scopes.last()) }
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("This and future events").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle { assertEquals(SeriesScope.FUTURE, scopes.last()) }
    }

    @Test fun readOnlyEventsShowTheirCalendarWithoutMutationControls() {
        compose.setContent { Editor(event.copy(id = 11, calendarId = 3, title = "Trip", editable = false)) }
        compose.onNodeWithText("Read").assertIsDisplayed()
        compose.onNodeWithText("Trip").assertIsDisplayed()
        compose.onNode(hasText("Encrypted") and isSelectable()).assertDoesNotExist()
        compose.onNodeWithText("Save").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete event").assertDoesNotExist()
        compose.onNodeWithContentDescription("Event color").assertIsNotEnabled()
    }

    @Test fun encryptedTextDoesNotSurviveSavedInstanceState() {
        val tester = StateRestorationTester(compose)
        tester.setContent { Editor(event.copy(calendarId = 0)) }
        compose.onNode(hasSetTextAction() and hasText("Title")).performTextInput("Private draft")
        compose.onNodeWithText("Save").assertIsEnabled()
        tester.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Private draft").assertDoesNotExist()
        compose.onNodeWithText("Save").assertIsNotEnabled()
    }
}
