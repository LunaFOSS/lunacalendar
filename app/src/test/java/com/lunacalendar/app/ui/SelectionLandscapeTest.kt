package com.lunacalendar.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.SettingRow
import com.lunacalendar.app.model.Transfer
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
@Config(sdk = [35], qualifiers = "en-rUS-w812dp-h375dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class SelectionLandscapeTest {
    @get:Rule val compose = createComposeRule()

    private fun assertAlongside(left: String, right: String) {
        val a = compose.onNodeWithText(left).assertIsDisplayed().getUnclippedBoundsInRoot()
        val b = compose.onNodeWithText(right).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(a.right <= b.left && a.top < b.bottom && b.top < a.bottom)
    }

    @Test fun eventSearchKeepsActionsAndMatchingRowsInView() {
        val day = LocalDate.of(2027, 2, 3)
        val items = List(20) { EventChoice(it, "Meeting $it", day.plusDays(it.toLong())) }
        var result: Set<Int>? = null
        compose.setContent {
            LunaTheme(Preferences()) { Surface { EventSelection(items, emptySet(), {}) { result = it } } }
        }
        assertAlongside("Search events", "None")
        assertAlongside("Meeting 0", "Meeting 1")
        compose.onNodeWithText("Search events").performTextInput("Meeting 1")
        compose.onNodeWithText("None").performClick()
        compose.onNodeWithText("Meeting 10").assertIsOff().performClick()
        compose.onNodeWithText("Done").performClick()
        assertEquals((11..19).toSet() + 1, result)
    }

    @Test fun categorySelectionSurvivesAWindowResize() {
        val counts = (1..10).associate { "Class $it" to it }
        var width by mutableStateOf(812.dp)
        var result: Set<String>? = null
        compose.setContent {
            LunaTheme(Preferences()) {
                Box(Modifier.width(width)) { CategoryPicker(counts, counts.keys, close = {}) { result = it } }
            }
        }
        assertAlongside("Search", "All")
        compose.onNode(hasSetTextAction()).performTextInput("class 1")
        assertAlongside("Class 1", "Class 10")
        compose.onNodeWithText("Class 10").performClick()
        compose.runOnIdle { width = 360.dp }
        val first = compose.onNodeWithText("Class 1").assertIsOn().getUnclippedBoundsInRoot()
        val second = compose.onNodeWithText("Class 10").assertIsOff().getUnclippedBoundsInRoot()
        assertTrue(second.top >= first.bottom)
        compose.onNodeWithText("Done").performClick()
        assertEquals(counts.keys - "Class 10", result)
    }

    @Test fun settingsRowsShareWidthAndKeepSectionSelection() {
        val rows = listOf(SettingRow("view", "Display", "View", "Day", changed = true),
            SettingRow("weekNumbers", "Display", "Week numbers", "On", changed = true))
        var page by mutableStateOf(Transfer.Settings(true, rows))
        compose.setContent {
            LunaTheme(Preferences()) { Surface { SettingsReview(page, false) { page = page.copy(selected = it) } } }
        }
        assertAlongside("Changes (2)", "None")
        assertAlongside("View", "Week numbers")
        compose.onNodeWithText("Display").performClick()
        compose.onNodeWithText("Week numbers").assertIsOff().performClick()
        assertEquals(setOf("weekNumbers"), page.selected)
    }
}
