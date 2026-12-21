package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import com.lunacalendar.app.model.*
import com.lunacalendar.core.Event
import java.time.DayOfWeek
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
@Config(sdk = [35], qualifiers = "en-rUS-w420dp-h840dp-night-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MonthMarkerTest {
    @get:Rule val compose = createComposeRule()
    private val day = LocalDate.of(2026, 12, 24)
    private var markers by mutableStateOf(EventMarkers())

    private fun showCalendar() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        fun event(date: Int, title: String, id: Long, color: Long, hour: Int? = null): Event {
            val start = day.withDayOfMonth(date).atTime(hour ?: 0, 0)
            return Event(calendarId = id, title = title, color = color.toInt(), allDay = hour == null,
                start = start, end = if (hour == null) start.plusDays(1) else start.plusHours(1),
                holidayKey = "US".takeIf { id == -1L })
        }
        val gold = 0xffbfa15a
        val blue = 0xff3670ba
        val green = 0xff3ba566
        val events = listOf(
            event(15, "Dentist", 0, blue, 9),
            event(24, "Class", 2, gold), event(24, "Groceries", -2, blue),
            event(24, "Rent due", 0, gold), event(24, "Christmas Eve", -1, green),
        )
        val base = CalendarState(date = day, today = day, unlocked = true, vaultExists = true,
            preferences = Preferences(view = CalendarView.FULL_MONTH, firstDay = DayOfWeek.SUNDAY))
        val schedule = base.window.byDay(events)
        compose.setContent {
            val prefs = base.preferences.copy(eventMarkers = markers)
            LunaTheme(prefs) { Surface { CalendarScreen(base.copy(preferences = prefs, schedule = schedule), model) } }
        }
    }

    private fun layout(title: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(title, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            assertTrue(it(results))
        }
        return results.single()
    }

    private fun width(title: String) = layout(title).layoutInput.constraints.maxWidth

    @Test fun switchingStylesRemeasuresTitlesAndKeepsStorageAccessible() {
        showCalendar()
        val baseline = width("Class")
        for (style in MarkerStyle.entries) {
            compose.runOnIdle { markers = EventMarkers(style) }
            assertEquals(baseline, width("Class"))
            for ((title, kind) in listOf("Groceries" to MarkerKind.PRIVATE, "Rent due" to MarkerKind.ENCRYPTED,
                    "Christmas Eve" to MarkerKind.HOLIDAY, "Dentist" to MarkerKind.ENCRYPTED)) {
                compose.onNode(hasText(title) and hasContentDescription(kind.label)).assertIsDisplayed()
                val actual = layout(title)
                assertTrue(actual.lineCount in 1..2)
                if (style == MarkerStyle.HIDDEN) assertEquals(baseline, actual.layoutInput.constraints.maxWidth)
            }
            if (style == MarkerStyle.COMPACT || style == MarkerStyle.FULL_ICONS) {
                assertEquals(baseline, width("Dentist"))
                assertTrue(width("Rent due") < baseline)
                // The reserved width also governs the wrapping pass when a
                // style changes without loading a new schedule.
                val compact = style == MarkerStyle.COMPACT
                assertEquals(if (compact) 1 else 2, layout("Rent due").lineCount)
                assertEquals(if (compact) 2 else 1, layout("Christmas Eve").lineCount)
                assertEquals(!compact, layout("Groceries").isLineEllipsized(0))
            }
        }
    }

    @Test fun individualStylesUseTheirOwnWidthEvenAfterTheDefaultChanges() {
        showCalendar()
        val encrypted = width("Rent due")
        val system = width("Class")
        compose.runOnIdle {
            markers = EventMarkers(MarkerStyle.CORNERS, privateStyle = MarkerStyle.HIDDEN,
                encryptedStyle = MarkerStyle.COMPACT, holidayStyle = MarkerStyle.FULL_ICONS)
        }
        assertEquals(system, width("Groceries"))
        assertEquals(encrypted, width("Rent due"))
        val holiday = width("Christmas Eve")
        assertTrue(holiday < encrypted)
        compose.runOnIdle { markers = markers.copy(defaultStyle = MarkerStyle.BACKGROUNDS) }
        assertEquals(system, width("Groceries"))
        assertEquals(encrypted, width("Rent due"))
        assertEquals(holiday, width("Christmas Eve"))
        compose.runOnIdle { markers = markers.copy(privateStyle = null) }
        assertTrue(width("Groceries") < system)
    }
}
