package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.CalendarImportOptions
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.core.readICalendar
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
class PartialImportTest {
    @get:Rule val compose = createComposeRule()
    private val partials = """
        BEGIN:VEVENT
        SUMMARY:Lab hours
        DTSTART:20261215T100000
        DTEND:20261215T110000
        RRULE:FREQ=HOURLY
        LOCATION:Room 4
        CATEGORIES:Classes
        END:VEVENT
        BEGIN:VEVENT
        SUMMARY:Workshop
        DTSTART:20261217T130000
        DTEND:20261217T140000
        BEGIN:VALARM
        ACTION:DISPLAY
        TRIGGER:-PT15M
        END:VALARM
        BEGIN:VALARM
        ACTION:DISPLAY
        TRIGGER:-PT30S
        END:VALARM
        END:VEVENT
        BEGIN:VEVENT
        SUMMARY:Tutorial
        STATUS:CANCELLED
        DTSTART:20261218
        END:VEVENT
    """.trimIndent()
    private var options by mutableStateOf(CalendarImportOptions("School"))
    private var saved: CalendarImportOptions? = null

    private fun preview(events: String) {
        val data = "BEGIN:VCALENDAR\n$events\nEND:VCALENDAR"
        val calendar = readICalendar(data.byteInputStream(), ZoneId.of("America/New_York"))
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface { CalendarOptions(options, { options = it }, imported = calendar) { saved = it } }
            }
        }
    }

    @Test fun approvingAPartialOffersItInTheNormalPickerAndPreservesLaterExclusions() {
        preview(partials)
        compose.onNodeWithText("Apply").assertIsNotEnabled()
        compose.onNodeWithText("Cancelled event").assertIsDisplayed()
        compose.onNodeWithText("Tutorial").assertHasNoClickAction()
        compose.onNodeWithText("Lab hours").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("First occurrence only", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Unsupported reminders omitted").assertIsDisplayed()
        compose.onNodeWithText("Apply").assertIsEnabled().performClick()
        compose.onNodeWithText("1 event · 2 skipped").assertIsDisplayed()
        compose.onNodeWithText("Categories").assertIsDisplayed()
        compose.onNodeWithText("1 event · 2 skipped").performClick()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("2 events · 1 skipped").assertIsDisplayed()
        compose.onNodeWithText("Events").performClick()
        compose.onNodeWithText("Workshop").assertIsOn().performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Import").performClick()
        assertEquals(setOf(1, 2), saved?.approvedPartials)
        assertEquals(setOf(-2), saved?.excludedEvents)
    }

    @Test fun closingReviewDiscardsTentativeApprovals() {
        preview("BEGIN:VEVENT\nSUMMARY:Test\nDTSTART:20260104\nEND:VEVENT\n$partials")
        compose.onNodeWithText("1 event · 3 skipped").assertIsDisplayed().performClick()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("1 event · 3 skipped").assertIsDisplayed()
        compose.onNodeWithText("Import").performClick()
        assertTrue(saved!!.approvedPartials.isEmpty())
    }

    @Test fun detailsRevealTheActualRetainedDataWithoutFollowingLinksOrApproving() {
        preview("""
            BEGIN:VEVENT
            SUMMARY:Workshop
            DTSTART:20261215T100000
            DTEND:20261215T110000
            RRULE:FREQ=WEEKLY;COUNT=6
            EXDATE:20261222T100000
            LOCATION:Room 4
            DESCRIPTION:Bring a notebook
            URL:https://example.org/workshop
            CATEGORIES:Classes,Projects
            BEGIN:VALARM
            ACTION:DISPLAY
            TRIGGER:-PT15M
            END:VALARM
            BEGIN:VALARM
            ACTION:DISPLAY
            TRIGGER:-PT10S
            END:VALARM
            END:VEVENT
        """.trimIndent())
        compose.onNodeWithText("Room 4").assertDoesNotExist()
        compose.onNodeWithText("Details").performClick()
        compose.onNodeWithText("Room 4").assertIsDisplayed()
        compose.onNodeWithText("Bring a notebook").assertIsDisplayed()
        compose.onNodeWithText("https://example.org/workshop").assertHasNoClickAction()
        compose.onNodeWithText("Classes, Projects").assertIsDisplayed()
        compose.onNodeWithText("Weekly · 6 occurrences").assertIsDisplayed()
        compose.onNodeWithText("Dec 22, 2026").assertIsDisplayed()
        compose.onNodeWithText("15 minutes before").assertIsDisplayed()
        compose.onNodeWithText("Apply").assertIsNotEnabled()
        compose.onNodeWithText("Hide details").performClick()
        compose.onNodeWithText("Room 4").assertDoesNotExist()
        compose.onNodeWithText("Workshop").assertIsOff()
    }
}
