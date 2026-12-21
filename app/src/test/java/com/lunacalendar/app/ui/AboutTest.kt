package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.content.pm.PackageInfoCompat
import com.lunacalendar.app.model.CalendarState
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
class AboutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aboutShowsVersionBuildAndBundledLicensesWithoutDates() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        val model = CalendarViewModel(app)
        val state = CalendarState(vaultExists = true)
        compose.setContent {
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
        }
        val link = compose.onNodeWithText("Open source licenses")
        compose.onNodeWithText("About").performScrollTo().performClick()
        compose.onNodeWithText("Luna Calendar ${info.versionName.orEmpty()}").assertIsDisplayed()
        compose.onNodeWithText("Build ${PackageInfoCompat.getLongVersionCode(info)}", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Installed", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Updated", substring = true).assertDoesNotExist()
        compose.onNodeWithText("https://github.com/LunaFOSS/lunacalendar").assertIsDisplayed()
        link.performClick()
        await("Jetpack Compose").assertIsDisplayed()
        compose.onNodeWithContentDescription("Find").performClick()
        compose.onNodeWithTag("findField").performTextInput("luna explorer contributors")
        await("Luna Explorer contributors").assertIsDisplayed()
        compose.onNodeWithTag("findField").performTextReplacement("Vacanza Team")
        await("Copyright (c) Vacanza Team").assertIsDisplayed()
        compose.onNodeWithTag("findField").performTextReplacement("Version 2.0, January")
        await("Version 2.0, January 2004").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close find").performClick()
        compose.onNodeWithText("App license").performClick()
        await("Luna Calendar contributors").assertIsDisplayed()
        compose.onNodeWithTag("licenses-list").performScrollToNode(hasText("why-not-lgpl.html", substring = true))
        compose.onNodeWithContentDescription("Back").performClick()
        link.assertIsDisplayed()
    }

    @Test @Config(sdk = [26], qualifiers = "en-rUS-w320dp-h540dp-night-mdpi")
    fun narrowScreenCanSwitchBetweenTexts() {
        compose.setContent { Surface { LunaLicenses {} } }
        await("Jetpack Compose").assertIsDisplayed()
        compose.onNodeWithText("App license").performClick()
        await("Luna Calendar contributors").assertIsDisplayed()
        compose.onNodeWithText("Third-party notices").performClick()
        await("Material icons").assertIsDisplayed()
    }

    @Test fun searchFindsBuildAndNoticesAndReturnsToTheResults() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        compose.setContent { Surface { SettingsScreen(CalendarState(), model, {}, {}, {}) } }
        compose.onNodeWithContentDescription("Search settings").performClick()
        for (term in listOf("installed", "updated", "date")) {
            compose.onNode(hasSetTextAction()).performTextReplacement(term)
            compose.onNodeWithText("About").assertDoesNotExist()
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("build number")
        compose.onNodeWithText("About").performClick()
        compose.onNodeWithText("GPL-3.0-only").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("third-party notices")
        compose.onNodeWithText("Open source licenses").performClick()
        await("Jetpack Compose").assertIsDisplayed()
    }

    private fun await(text: String): SemanticsNodeInteraction {
        compose.waitUntil(12_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithText(text, substring = true)
    }
}
