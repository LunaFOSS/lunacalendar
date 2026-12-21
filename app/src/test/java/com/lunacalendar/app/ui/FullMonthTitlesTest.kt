package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.CalendarView
import com.lunacalendar.app.model.Preferences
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
@Config(sdk = [35], qualifiers = "en-rUS-w448dp-h942dp-night-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class FullMonthTitlesTest {
    @get:Rule val compose = createComposeRule()
    private val first = LocalDate.of(2026, 12, 1)
    private var preferences by mutableStateOf(Preferences(view = CalendarView.FULL_MONTH,
        firstDay = DayOfWeek.SUNDAY, weekNumbers = true))

    private fun entry(day: Int, title: String, days: Long = 1) = Event(
        calendarId = 1, title = title, color = 0xff537380.toInt(), allDay = true,
        start = first.withDayOfMonth(day).atStartOfDay(), end = first.withDayOfMonth(day).plusDays(days).atStartOfDay(),
    )

    private fun month(events: List<Event>) {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val date = first.withDayOfMonth(13)
        val base = CalendarState(today = date, date = date, preferences = preferences, unlocked = true,
            vaultExists = events.any { it.encrypted })
        val schedule = base.window.byDay(events)
        compose.setContent {
            LunaTheme(preferences) {
                Surface { CalendarScreen(base.copy(schedule = schedule, preferences = preferences), model) }
            }
        }
    }

    private fun titleLayout(title: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(title, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get -> assertTrue(get(results)) }
        return results.single()
    }

    private fun bar(title: String) = compose.onNodeWithText(title).getUnclippedBoundsInRoot()

    @Test fun eachTitleUsesTheSmallestFittingHeightEvenWithABusyNeighbor() {
        month(listOf(entry(2, "Market"), entry(7, "Bill due"), entry(8, "Reading Week"), entry(8, "Zoom"),
            entry(10, "Celebration"), entry(11, "Evening committee planning session"), entry(21, "Winter party"),
            entry(24, "Piano"), entry(24, "Visit"), entry(24, "Trip"), entry(24, "Books"), entry(24, "Dinner"),
            entry(24, "Film"), entry(24, "Club"), entry(24, "Taxi"), entry(24, "Tea"),
            entry(28, "Winter break", 3)))
        assertEquals(1, titleLayout("Bill due").lineCount)
        assertEquals(bar("Market").height.value, bar("Bill due").height.value, .01f)
        assertEquals(bar("Piano").height.value, bar("Bill due").height.value, .01f)
        assertTrue(bar("Bill due").height < 21.dp)
        assertEquals(2, titleLayout("Reading Week").lineCount)
        assertEquals(2, titleLayout("Winter party").lineCount)
        assertFalse(titleLayout("Winter party").isLineEllipsized(1))
        assertTrue(bar("Zoom").top > bar("Reading Week").bottom)
        assertTrue(titleLayout("Celebration").isLineEllipsized(0))
        val long = "Evening committee planning session"
        assertTrue(titleLayout(long).isLineEllipsized(1))
        assertEquals(bar("Winter party").height.value, bar(long).height.value, .01f)
        assertEquals(bar("Bill due").height.value, bar("Winter break").height.value, .01f)
        assertTrue(bar("Winter break").width > bar("Bill due").width * 2)

        compose.runOnIdle { preferences = preferences.copy(wrapMonthTitles = false) }
        assertTrue(titleLayout(long).isLineEllipsized(0))
        assertEquals(bar("Bill due").height.value, bar(long).height.value, .01f)
        assertTrue(titleLayout("Reading Week").isLineEllipsized(0))
        assertEquals(bar("Bill due").height.value, bar("Winter party").height.value, .01f)
        assertEquals(bar("Bill due").height.value, bar("Reading Week").height.value, .01f)
        assertTrue(bar("Zoom").top > bar("Reading Week").bottom)
    }

    @Test @Config(qualifiers = "en-rUS-w432dp-h852dp-night-400dpi")
    fun holidayShowsItsSecondWordBeforeEllipsisEvenWithOtherEventsOnTheSameDate() {
        val holiday = "Christmas Eve (Government Holiday)"
        val birthday = "Washington’s Birthday"
        fun appointment(day: Int, name: String) = entry(day, name).copy(color = 0xffa78f55.toInt())
        fun observance(day: Int, name: String) = entry(day, name).copy(color = 0xff38ab5d.toInt())
        month(listOf(appointment(21, "School concert rehearsal"), entry(21, "Rehearsal notes").copy(color = 0xff3974c1.toInt()),
            appointment(24, "Brunch"), observance(24, holiday), appointment(24, "Study"), observance(24, birthday),
            observance(25, "Christmas Day")))
        val layout = titleLayout(holiday)
        assertEquals(2, layout.lineCount)
        assertEquals("Christmas ", holiday.substring(0, layout.getLineStart(1)))
        assertTrue(layout.isLineEllipsized(1))
        assertFalse(layout.isLineEllipsized(0))
        assertTrue(titleLayout("School concert rehearsal").isLineEllipsized(1))
        assertFalse(titleLayout("Christmas Day").isLineEllipsized(1))
        assertEquals(1, titleLayout("Brunch").lineCount)
        assertTrue(bar(holiday).top > bar("Brunch").bottom)
        assertTrue(bar("Study").top > bar(holiday).bottom)
        assertTrue(bar(birthday).top > bar("Study").bottom)
        assertTrue(bar(birthday).bottom < bar("31").top)
    }

    @Test fun measuredWidthsAccountForLockAndTimedEntriesKeepTheirTime() {
        val time = first.withDayOfMonth(10).atTime(8, 0)
        month(listOf(entry(7, "Sun Moon"), entry(8, "Sun Noon").copy(calendarId = 0),
            entry(9, "Run"), entry(10, "Walk").copy(allDay = false, start = time, end = time.plusHours(1))))
        assertEquals(1, titleLayout("Sun Moon").lineCount)
        assertEquals(2, titleLayout("Sun Noon").lineCount)
        compose.onNode(hasText("Sun Noon") and hasContentDescription("Encrypted")).assertIsDisplayed()
        assertTrue(bar("Walk").height > bar("Run").height)
    }

    @Test @Config(qualifiers = "en-rUS-w390dp-h620dp-mdpi")
    fun aSpanningBarCannotDisplaceTheCompactEventsBelowIt() {
        month(listOf(entry(8, "An afternoon at the park", 2), entry(8, "Alpha"), entry(8, "Beta"),
            entry(8, "Gamma"), entry(8, "Omega"), entry(9, "Games")))
        val span = bar("An afternoon at the park")
        assertTrue(bar("Alpha").top > span.bottom)
        assertTrue(bar("Games").top > span.bottom)
        assertTrue(bar("Beta").top > bar("Alpha").bottom)
        assertTrue(bar("Beta").bottom < bar("15").top)
        compose.onNodeWithText("Gamma").assertDoesNotExist()
        compose.onNodeWithText("+2").assertIsDisplayed()
    }
}
