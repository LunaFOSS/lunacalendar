package com.lunacalendar.app.ui

import android.graphics.Rect
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.data.CalendarPreferences
import com.lunacalendar.app.model.*
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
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
class EventMarkerSettingsTest {
    @get:Rule val compose = createComposeRule()
    private val mixed = EventMarkers(MarkerStyle.CORNERS, privateStyle = MarkerStyle.HIDDEN,
        encryptedStyle = MarkerStyle.COMPACT, holidayStyle = MarkerStyle.FULL_ICONS)

    @Test fun mixStylesThenChangeTheDefaultAndClearIndividualOverrides() {
        val app = RuntimeEnvironment.getApplication()
        val model = CalendarViewModel(app)
        fun saved() = compose.runOnIdle { CalendarPreferences(app).load().eventMarkers }
        compose.setContent {
            val state by model.state.collectAsState()
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
        }
        compose.onNodeWithText("Event markers").performScrollTo().performClick()
        compose.onNodeWithText("Compact").assertIsSelected()
        compose.onAllNodesWithText("Use default").assertCountEquals(3)
        fun choose(label: String, item: String) {
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNode(hasText(item) and hasAnyAncestor(isPopup())).performScrollTo().performClick()
        }
        choose("Encrypted", "Compact")
        choose("Private", "Hidden")
        choose("Holiday", "Full icons")
        compose.onNodeWithText("Corners").performScrollTo().performClick()
        assertEquals(mixed, saved())
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNode(hasText("Event markers") and hasText("Custom")).performClick()
        choose("Private", "Use default")
        compose.onNodeWithText("Backgrounds").performScrollTo().performClick()
        assertEquals(MarkerStyle.BACKGROUNDS, saved().style(MarkerKind.PRIVATE))
        assertEquals(MarkerStyle.COMPACT, saved().style(MarkerKind.ENCRYPTED))
        assertEquals(MarkerStyle.FULL_ICONS, saved().style(MarkerKind.HOLIDAY))
        compose.onNodeWithText("Clear overrides").performScrollTo().performClick()
        assertEquals(EventMarkers(MarkerStyle.BACKGROUNDS), saved())
        compose.onNodeWithText("Clear overrides").assertDoesNotExist()
    }

    @Test fun sameColorMarkersKeepAccessibleStorageLabelsWhenStylesChange() {
        val day = LocalDate.of(2026, 12, 24)
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        fun event(id: Long, title: String) = Event(calendarId = id, title = title, color = 0xff3670ba.toInt(),
            allDay = true, start = day.atStartOfDay(), end = day.plusDays(1).atStartOfDay(),
            holidayKey = "US".takeIf { id == -1L })
        val events = listOf(event(2, "Class"), event(-2, "Groceries"), event(0, "Rent due"), event(-1, "Christmas Eve"))
        val base = CalendarState(today = day, date = day, schedule = mapOf(day to events), unlocked = true, vaultExists = true)
        var markers by mutableStateOf(EventMarkers())
        compose.setContent {
            val prefs = Preferences(eventMarkers = markers, firstDay = DayOfWeek.SUNDAY)
            LunaTheme(prefs) { Surface { CalendarScreen(base.copy(preferences = prefs), model) } }
        }
        for (option in MarkerStyle.entries.map { EventMarkers(it) } + mixed) {
            compose.runOnIdle { markers = option }
            compose.onNode(hasText("Groceries") and hasContentDescription("Private")).assertIsDisplayed()
            compose.onNode(hasText("Rent due") and hasContentDescription("Encrypted")).assertIsDisplayed()
            compose.onNodeWithText("Christmas Eve").assertIsDisplayed()
            compose.onNodeWithText("Class").assertIsDisplayed()
        }
    }

    @Test @Config(qualifiers = "en-rUS-w390dp-h844dp-xhdpi")
    fun agendaCornerLockFollowsRepeatAndReminderOnTheSameCenterline() {
        val day = LocalDate.of(2026, 12, 24)
        val event = Event(calendarId = 0, title = "Guitar lesson", location = "Studio B", repeat = Repeat.WEEKLY,
            start = day.atTime(9, 0), end = day.atTime(10, 0), reminders = listOf(15))
        val prefs = Preferences(eventMarkers = EventMarkers(encryptedStyle = MarkerStyle.CORNERS))
        val state = CalendarState(date = day, preferences = prefs, unlocked = true)
        compose.setContent {
            LunaTheme(prefs) { Surface { EventRow(event, day, DateTimeFormatter.ofPattern("h:mm a"), state) {} } }
        }
        val row = compose.onNode(hasText(event.title) and hasText(event.location) and hasContentDescription("Encrypted"))
        val bounds = row.fetchSemanticsNode().boundsInRoot
        fun icon(label: String) = compose.onNodeWithContentDescription(label, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val repeat = icon("Repeats")
        val bell = icon("Reminder")
        assertTrue(repeat.right < bell.left)
        val image = row.captureToImage().asAndroidBitmap()
        val lock = Rect()
        for (x in (bell.right - bounds.left).toInt() until image.width) for (y in 0 until image.height) {
            if (image.getPixel(x, y) != image.getPixel(0, 0)) lock.union(x, y, x + 1, y + 1)
        }
        assertFalse("Missing trailing lock", lock.isEmpty)
        assertEquals(bell.center.x + (bell.center.x - repeat.center.x), lock.exactCenterX() + bounds.left, 2f)
        assertEquals(bell.center.y, lock.exactCenterY() + bounds.top, 2f)
        assertEquals(repeat.center.y, bell.center.y, 1f)
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h600dp-night-mdpi")
    fun darkMarkersOnSmallScreens() {
        var options by mutableStateOf(mixed)
        compose.setContent {
            LunaTheme(Preferences(theme = ThemeMode.DARK)) {
                Surface { MarkerSettings(options, {}) { options = it } }
            }
        }
        compose.onNodeWithText("Clear overrides").performScrollTo().performClick()
        compose.onAllNodesWithText("Use default").assertCountEquals(3)
        compose.onNodeWithText("Hidden").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(EventMarkers(MarkerStyle.HIDDEN), options) }
    }

    @Test @Config(qualifiers = "en-rUS-w390dp-h844dp-night-xxxhdpi")
    fun oneToFourSymbolsStayCenteredAndVisuallyBalanced() {
        val day = LocalDate.of(2026, 12, 24)
        val events = listOf(1L, -2L, 0L, -1L).map { id ->
            Event(calendarId = id, title = "Example", start = day.atStartOfDay(), end = day.plusDays(1).atStartOfDay(),
                holidayKey = "US".takeIf { id == -1L }, color = 0xffffffff.toInt())
        }
        compose.setContent {
            LunaTheme(Preferences(theme = ThemeMode.DARK)) {
                Surface(color = Color.Black) {
                    Row(Modifier.padding(12.dp)) {
                        for (count in 1..4) {
                            Column(Modifier.width(52.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text((20 + count).toString(), color = Color.White)
                                Box(Modifier.testTag("row$count")) { DateMarkers(events.take(count), EventMarkers()) }
                            }
                        }
                    }
                }
            }
        }
        val dimensions = mutableListOf<Int>()
        val slot = with(compose.density) { 8.dp.roundToPx() }
        for (n in 1..4) {
            val view = compose.onNodeWithTag("row$n").captureToImage().asAndroidBitmap()
            val first = (view.width - n * slot) / 2
            val shapes = List(n) { index ->
                val left = first + index * slot
                val shape = Rect()
                for (y in 0 until view.height) for (x in left until left + slot) {
                    if (android.graphics.Color.red(view.getPixel(x, y)) >= 32) shape.union(x, y, x + 1, y + 1)
                }
                assertFalse("Missing marker", shape.isEmpty)
                assertEquals(left + slot / 2f, shape.exactCenterX(), 1f)
                assertEquals(view.height / 2f, shape.exactCenterY(), 1.5f)
                dimensions += listOf(shape.width(), shape.height())
                shape
            }
            assertEquals(view.width / 2f, (shapes.first().left + shapes.last().right) / 2f, 2f)
        }
        assertTrue("Marker sizes $dimensions", dimensions.max() - dimensions.min() <= slot * 1.5f / 8f)
    }

    @Test fun crowdedDaysReserveSpaceForEachShape() {
        val entries = listOf("a", "b", "c", "d", "Private", "Lock", "Star")
        fun kind(name: String) = when (name) {
            "Private" -> MarkerKind.PRIVATE
            "Lock" -> MarkerKind.ENCRYPTED
            "Star" -> MarkerKind.HOLIDAY
            else -> MarkerKind.SYSTEM
        }
        assertEquals(listOf("a", "Private", "Lock", "Star"), entries.visibleDots(4, ::kind))
        assertEquals(listOf("a", "b", "Lock", "Star"), entries.visibleDots(4) { mixed.copy(holidayStyle = null).dotKind(kind(it)) })
        assertEquals(emptyList<String>(), entries.visibleDots(0, ::kind))
    }
}
