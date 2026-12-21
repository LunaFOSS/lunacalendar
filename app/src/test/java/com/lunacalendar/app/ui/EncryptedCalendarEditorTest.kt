package com.lunacalendar.app.ui

import com.lunacalendar.core.EventStorage
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.Event
import com.lunacalendar.core.vault.VaultCalendar
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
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
class EncryptedCalendarEditorTest {
    @get:Rule val compose = createComposeRule()
    private val start = LocalDateTime.of(2027, 3, 2, 11, 0)
    private val event = Event(calendarId = 5L, title = "Visit", start = start, end = start.plusHours(1),
        reminders = listOf(10))
    private val phone = DeviceCalendar(5L, "Phone", true, 0xff112233.toInt(), categoryCounts = mapOf("Public" to 1))
    private val devices = listOf(phone, DeviceCalendar(6L, "Work", true, 0xff223344.toInt()))
    private val rules = mapOf(5L to CalendarRule(timedReminders = listOf(10), allDayReminders = listOf(1440)),
        6L to CalendarRule(timedReminders = listOf(60), allDayReminders = listOf(720)))
    private val trips = VaultCalendar("Trips", 0xffc14255.toInt(), 5L, listOf(30), listOf(-540))
    private val groups = listOf(trips, VaultCalendar("Concerts", 0xff234567.toInt(), 6L, listOf(15), listOf(900)))
    private val categories = mapOf(5L to mapOf("City tours" to 1), 6L to mapOf("Music" to 1), 0L to mapOf("Home" to 1))
    private var draft by mutableStateOf(event)
    private val saved = mutableListOf<Event>()

    private fun show(initial: Event = event) {
        draft = initial
        compose.setContent {
            MaterialTheme {
                EventEditor(initial, devices, true, false, null,
                    onStorage = { draft = draft.copy(calendarId = if (it == EventStorage.ENCRYPTED) 0L else 5L, importId = null) },
                    onCalendarAccess = {}, onSave = { value, _ -> saved.add(value) }, onDelete = { _, _ -> }, onClose = {},
                    onDraft = { draft = it }, draft = draft, rules = rules,
                    encryptedCalendars = groups, encryptedCategoryCounts = categories)
            }
        }
    }

    @Test fun calendarMenusAreSeparateAndSwitchingGroupsRefreshesBothTimingModes() {
        show()
        compose.onNodeWithText("Phone").performClick()
        compose.onNodeWithText("Trips").assertDoesNotExist()
        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithText("Phone").performClick()
        compose.onNodeWithText("Encrypted").performClick()
        compose.onNodeWithText("Personal").performClick()
        compose.onNodeWithText("Phone").assertDoesNotExist()
        compose.onNodeWithText("Work").assertDoesNotExist()
        compose.onNodeWithText("Trips").performClick()
        compose.onNodeWithContentDescription("Event color").assert(hasStateDescription("#C14255"))
        compose.runOnIdle {
            assertEquals(event.copy(calendarId = 0L, importId = 5L, reminders = listOf(30)), draft)
        }
        compose.onNodeWithText("All day").performClick()
        compose.runOnIdle { assertEquals(listOf(-540), draft.reminders) }
        compose.onNodeWithText("Trips").performClick()
        compose.onNodeWithText("Concerts").performClick()
        compose.runOnIdle { assertEquals(listOf(900), draft.reminders) }
        compose.onNodeWithText("All day").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(event.copy(calendarId = 0L, importId = 6L, reminders = listOf(15)), saved.single())
        }
        compose.onNodeWithText("Concerts").performClick()
        compose.onNodeWithText("Personal").performClick()
        compose.runOnIdle { assertEquals(event.copy(calendarId = 0L), draft) }
        compose.onNodeWithText("All day").performClick()
        compose.runOnIdle {
            assertNull(draft.importId)
            assertEquals(listOf(1440), draft.reminders)
        }
    }

    @Test fun turningOffEncryptionAndChangingCalendarsCannotRestoreAnImportedGroup() {
        show()
        compose.onNodeWithText("Encrypted").performClick()
        compose.onNodeWithText("Personal").performClick()
        compose.onNodeWithText("Trips").performClick()
        compose.onNodeWithText("All day").performClick()
        compose.onNodeWithText("System").performClick()
        compose.onNodeWithText("Switch").performClick()
        compose.onNodeWithText("Phone").performClick()
        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithText("All day").performClick()
        compose.runOnIdle { assertEquals(event.copy(calendarId = 6L, reminders = listOf(60)), draft) }
    }

    @Test fun savedEncryptedEventsKeepTheirGroupAndOfferOnlyItsCategorySuggestions() {
        val existing = event.copy(id = 9, calendarId = 0, importId = trips.id, color = 0xff00857b.toInt())
        show(existing)
        compose.onNodeWithContentDescription("Encrypted").assertIsDisplayed()
        compose.onNodeWithText("Trips").assertHasNoClickAction()
        compose.onNode(hasText("Encrypted") and isSelectable()).assertDoesNotExist()
        compose.onNodeWithContentDescription("Event color").assert(hasStateDescription("#00857B"))
        compose.onNodeWithText("Categories").performScrollTo().performClick()
        compose.onNodeWithText("Public").assertDoesNotExist()
        compose.onNodeWithText("Music").assertDoesNotExist()
        compose.onNodeWithText("Home").assertDoesNotExist()
        compose.onNodeWithText("City tours").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(existing.copy(categories = listOf("City tours")), saved.single()) }
    }

    @Test fun agendaShowsCorrectLabelsAndLockEvenWithMatchingCalendarIds() {
        val state = CalendarState(unlocked = true, calendars = listOf(phone), encryptedCalendars = listOf(trips))
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        compose.setContent {
            MaterialTheme {
                Column {
                    EventRow(event.copy(location = "Studio"), event.firstDay, clock, state) {}
                    EventRow(event.copy(calendarId = 0, importId = trips.id, location = "Park"),
                        event.firstDay, clock, state) {}
                }
            }
        }
        compose.onNodeWithText("Phone · Studio").assertIsDisplayed()
        compose.onNodeWithText("Trips · Park").assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Encrypted").assertCountEquals(1)
    }
}
