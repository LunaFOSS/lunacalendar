package com.lunacalendar.app.ui

import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.lunacalendar.app.MainActivity
import com.lunacalendar.app.data.CalendarPreferences
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.CalendarView
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.steppedDate
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CalendarScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun awaitText(text: String) = compose.waitUntil(12_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun more(item: String) {
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText(item).performClick()
    }

    @Test fun openWithPreviewsTheReceivedFileAndProtectsAnOpenDraft() {
        val uri = Uri.parse("content://external/attachment/736")
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "text/calendar")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val document = """
            BEGIN:VCALENDAR
            NAME:Travel
            BEGIN:VEVENT
            DTSTART:20270403
            SUMMARY:Arrive
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        val model = compose.runOnIdle {
            val activity = compose.activity
            shadowOf(activity.contentResolver).registerInputStream(uri, document.byteInputStream())
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(activity, intent)
            ViewModelProvider(activity)[CalendarViewModel::class.java]
        }
        awaitText("Travel")
        compose.onNodeWithText("Encrypted").assertIsNotSelected()
        compose.onNodeWithText("Import").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals("Arrive", model.state.value.importing?.events?.single()?.title)
            assertTrue(model.state.value.schedule.isEmpty())
            assertTrue(!model.state.value.vaultExists)
        }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("New event").performClick()
        compose.onNode(hasText("Title") and hasSetTextAction()).performTextInput("Unsaved title")
        compose.runOnIdle {
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(compose.activity, intent)
        }
        compose.onNodeWithText("Unsaved title").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(null, model.state.value.importing)
            assertTrue(!model.state.value.calendarBusy)
        }
    }

    @Test fun screenshotBlockingIsOptInAndChangesTheWindowImmediately() {
        fun blocked() = compose.runOnIdle {
            compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        }
        assertEquals(false, blocked())
        more("Settings")
        compose.onNodeWithText("All-day reminder time").assertDoesNotExist()
        val toggle = compose.onNodeWithText("Block screenshots")
        toggle.performScrollTo().assertIsOff().performClick()
        toggle.assertIsOn()
        assertEquals(true, blocked())
        fun saved() = compose.runOnIdle {
            CalendarPreferences(compose.activity.application).load().blockScreenshots
        }
        assertTrue(saved())
        toggle.performClick()
        assertEquals(false, blocked())
        assertEquals(false, saved())
    }

    @Test fun createLockSearchAndDeleteAnEncryptedEvent() {
        compose.onNodeWithContentDescription("New event").performClick()
        compose.onNode(hasText("Title") and hasSetTextAction()).performTextInput("Checkup")
        compose.onNodeWithText("Encrypted").assertIsNotSelected().performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Checkup").assertIsDisplayed()
        compose.onNodeWithText("Encrypted").assertIsNotSelected().performClick()
        compose.onNode(hasText("Password") and hasSetTextAction()).performTextInput("example passphrase")
        compose.onNode(hasText("Confirm password") and hasSetTextAction()).performTextInput("example passphrase")
        compose.onNodeWithText("Set password").performClick()
        awaitText("Encrypted")
        compose.onNodeWithText("Encrypted").assertIsSelected()
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        compose.waitUntil(12_000) {
            compose.onAllNodesWithContentDescription("Lock encrypted events").fetchSemanticsNodes().isNotEmpty()
        }
        awaitText("Checkup")
        compose.onNode(hasText("Checkup") and hasContentDescription("Encrypted")).assertIsDisplayed()
        compose.onNodeWithContentDescription("Lock encrypted events").performClick()
        awaitText("No events")
        compose.onNodeWithText("Checkup").assertDoesNotExist()
        compose.onNodeWithContentDescription("Unlock encrypted events").performClick()
        compose.onNode(hasText("Password") and hasSetTextAction()).performTextInput("example passphrase")
        compose.onNodeWithText("Unlock").performClick()
        awaitText("Checkup")
        val filters = compose.onNodeWithContentDescription("Filter events")
        filters.performClick()
        compose.onNode(hasText("Personal") and hasContentDescription("Encrypted")).assertIsOn().performClick()
        compose.onNodeWithText("No events").assertIsDisplayed()
        compose.onNodeWithTag("Calendar pages").performTouchInput { swipeLeft() }
        compose.onNode(hasText("Personal") and hasContentDescription("Encrypted")).assertIsOff()
        compose.onNodeWithContentDescription("Today").performClick()
        compose.onNodeWithContentDescription("Close filters").performClick()
        more("Search")
        awaitText("No matches")
        filters.performClick()
        compose.onNodeWithText("Reset").performClick()
        awaitText("Checkup")
        compose.onNodeWithContentDescription("Close filters").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("unrelated")
        awaitText("No matches")
        compose.onNodeWithText("Checkup").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextReplacement("check")
        awaitText("Checkup")
        compose.onNodeWithText("Checkup").performClick()
        compose.onNodeWithContentDescription("Delete event").performClick()
        compose.onNodeWithText("Delete").performClick()
        awaitText("No events")
        compose.onNodeWithText("Checkup").assertDoesNotExist()
    }

    @Test fun pagingNeverRepeatsTheSelectedDayInAnotherMonth() {
        val model = compose.runOnIdle { ViewModelProvider(compose.activity)[CalendarViewModel::class.java] }
        val pages = compose.onNodeWithTag("Calendar pages")
        val day = LocalDate.of(2032, 12, 17)
        for (view in listOf(CalendarView.MONTH, CalendarView.FULL_MONTH)) {
            compose.runOnIdle {
                model.setPreferences(model.state.value.preferences.copy(view = view))
                model.select(day)
            }
            compose.onNodeWithText("17").assertIsSelected()
            pages.performTouchInput { swipeLeft() }
            compose.onNodeWithText("17").assertIsNotSelected()
            compose.runOnIdle { assertEquals(day.plusMonths(1), model.state.value.date) }
            pages.performTouchInput { swipeRight() }
            compose.onNodeWithText("17").assertIsSelected()
            pages.performTouchInput { swipeLeft() }
            compose.onNodeWithText("17").assertIsNotSelected().performClick()
            if (view == CalendarView.FULL_MONTH) compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithText("17").assertIsSelected()
            pages.performTouchInput { swipeLeft() }
            compose.onNodeWithText("17").assertIsNotSelected()
            compose.onNodeWithContentDescription("Today").performClick()
            compose.runOnIdle { assertEquals(model.state.value.today, model.state.value.selectedDay) }
        }
    }

    @Test fun todayAndSelectionBelongToOneMonthEvenAcrossShortMonthsAndYearBoundaries() {
        val today = LocalDate.of(2026, 12, 31)
        for (view in listOf(CalendarView.MONTH, CalendarView.FULL_MONTH)) {
            val initial = CalendarState(today = today, preferences = Preferences(view = view))
            val january = initial.copy(date = initial.steppedDate(1))
            assertTrue(today in january.window)
            assertEquals(null, january.visibleToday)
            assertEquals(null, january.selectedDay)
            assertEquals(null, initial.copy(date = today.plusYears(1)).selectedDay)
            val february = january.copy(date = january.steppedDate(1))
            val back = february.copy(date = february.steppedDate(-2))
            assertEquals(today, back.selectedDay)
            assertEquals(today, back.visibleToday)
        }
    }

    @Test fun navigationAndViewSelectorWorkWithoutAccounts() {
        val model = compose.runOnIdle { ViewModelProvider(compose.activity)[CalendarViewModel::class.java] }
        val day = LocalDate.of(2026, 12, 15)
        compose.runOnIdle { model.select(day) }
        compose.onNodeWithContentDescription("Today").performClick()
        compose.runOnIdle {
            assertEquals(model.state.value.today, model.state.value.date)
            model.select(day)
        }
        val destinations = listOf("Full month" to day.plusMonths(1), "Week" to day.plusWeeks(1),
            "Agenda" to day.plusDays(30), "Day" to day.plusDays(1), "Month" to day.plusMonths(1))
        for ((view, expected) in destinations) {
            compose.onNodeWithContentDescription("Change view").performClick()
            compose.onNodeWithText(view).performClick()
            compose.onNodeWithContentDescription("New event").assertIsDisplayed()
            val pages = compose.onNodeWithTag("Calendar pages")
            pages.performTouchInput { swipeLeft() }
            compose.runOnIdle { assertEquals(view, expected, model.state.value.date) }
            pages.performTouchInput { swipeRight() }
            compose.runOnIdle { assertEquals(view, day, model.state.value.date) }
            if (view == "Day") {
                pages.performTouchInput { swipeUp() }
                compose.runOnIdle { assertEquals(day, model.state.value.date) }
            }
            if (view == "Full month") {
                compose.onNodeWithText("15").performClick()
                compose.onNodeWithText("Encrypted").assertIsNotSelected()
                compose.onNodeWithContentDescription("Back").performClick()
            }
        }
        compose.onNodeWithText("18").performClick()
        compose.runOnIdle { assertEquals(day.withDayOfMonth(18), model.state.value.date) }
        more("Settings")
        compose.onNodeWithText("View").performClick()
        compose.onNodeWithText("Full month").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("New event").performClick()
        compose.onNodeWithText("Encrypted").assertIsNotSelected()
        compose.onNode(hasText("Title") and hasSetTextAction()).assertIsEnabled()
    }
}
