package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.data.CalendarPreferences
import com.lunacalendar.app.model.*
import kotlin.random.Random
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
class CustomThemeTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun customChoicesPreviewBeforeApplyingAndPersistWhenSwitchingModes() {
        val model = CalendarViewModel(context)
        compose.setContent {
            val state by model.state.collectAsState()
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
        }
        fun item(label: String) = compose.onNodeWithText(label).performScrollTo()
        fun choose(label: String, hex: String) {
            item(label).performClick()
            compose.onNodeWithText("Hex color").performTextReplacement(hex)
            item("Apply").performClick()
        }
        val stored = CalendarPreferences(context)
        compose.onNode(hasText("System") and hasClickAction()).performScrollTo().assertIsSelected()
        item("Custom").performClick().assertIsSelected()
        item("Background").performClick()
        compose.onNodeWithContentDescription("Paper").performClick()
        assertEquals(CustomTheme(), stored.load().customTheme)
        item("Cancel").performClick()
        assertEquals(CustomTheme(), stored.load().customTheme)
        choose("Background", "#1B2731")
        choose("Cards", "#293943")
        choose("Accent", "#A3DAD3")
        choose("Text", "#F3F7F9")
        val custom = CustomTheme(0xff1b2731.toInt(), 0xff293943.toInt(), 0xffa3dad3.toInt(), 0xfff3f7f9.toInt())
        assertEquals(custom, stored.load().customTheme)
        item("Accent").performClick()
        compose.onNodeWithContentDescription("Black").performClick()
        compose.onNodeWithText("Adjusted for contrast").assertIsDisplayed()
        compose.onNodeWithContentDescription("Teal").performClick()
        item("Cancel").performClick()
        item("Light").performClick()
        compose.onNodeWithContentDescription("Rose accent").performScrollTo().performClick().assertIsSelected()
        item("Dark").performClick()
        compose.onNodeWithText("Background").assertDoesNotExist()
        item("Custom").performClick()
        assertEquals(Accent.ROSE, stored.load().accent)
        assertEquals(custom, stored.load().customTheme)
        item("Cards").performClick()
        item("Default").performClick()
        assertEquals(custom.copy(cards = null), stored.load().customTheme)
        item("Reset").performClick()
        assertEquals(CustomTheme(), stored.load().customTheme)
        assertEquals(ThemeMode.CUSTOM, stored.load().theme)
    }

    @Test fun systemTracksNightModeAndFixedModesIgnoreIt() {
        val day = lunaColors(context, Preferences(), false)
        val night = lunaColors(context, Preferences(), true)
        assertTrue(day.background.luminance() > night.background.luminance())
        val custom = CustomTheme(background = 0xff123456.toInt())
        for (dark in listOf(true, false)) {
            val prefs = Preferences(customTheme = custom)
            assertEquals(day.background, lunaColors(context, prefs.copy(theme = ThemeMode.LIGHT), dark).background)
            assertEquals(night.background, lunaColors(context, prefs.copy(theme = ThemeMode.DARK), dark).background)
            assertEquals(custom.background, lunaColors(context, prefs.copy(theme = ThemeMode.CUSTOM), dark).surface.toArgb())
        }
    }

    @Test fun evenConflictingColorsKeepTextAndControlsReadable() {
        val prefs = Preferences(theme = ThemeMode.CUSTOM, accent = Accent.TEAL)
        val random = Random(79)
        fun next() = random.nextInt() or 0xff000000.toInt()
        fun readable(background: Color, ink: Color) {
            val a = background.luminance()
            val b = ink.luminance()
            assertTrue("$background and $ink", (maxOf(a, b) + .05f) / (minOf(a, b) + .05f) >= 4.5f)
        }
        val grays = (0..255).map { Color(it, it, it).toArgb() }
        val examples = grays.map { CustomTheme(it, it.inv() or 0xff000000.toInt(), it, it) } +
            List(400) { CustomTheme(next(), next(), next(), next()) }
        for (requested in examples) {
            val colors = lunaColors(context, prefs.copy(customTheme = requested), true)
            assertEquals(requested.background, colors.background.toArgb())
            for (surface in listOf(colors.background, colors.surfaceContainer, colors.surfaceContainerLow,
                colors.surfaceContainerHigh, colors.surfaceContainerHighest)) {
                for (ink in listOf(colors.primary, colors.onSurface, colors.onSurfaceVariant, colors.error)) {
                    readable(surface, ink)
                }
            }
            readable(colors.primary, colors.onPrimary)
            readable(colors.secondaryContainer, colors.onSecondaryContainer)
            readable(colors.primaryContainer, colors.onPrimaryContainer)
        }
    }
}
