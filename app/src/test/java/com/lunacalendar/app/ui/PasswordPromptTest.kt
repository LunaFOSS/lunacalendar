package com.lunacalendar.app.ui

import android.app.KeyguardManager
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.model.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PasswordPromptTest {
    @get:Rule val compose = createComposeRule()

    @Test fun savingPasswordWithDeviceCredentialRequiresOptIn() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val state = CalendarState(deviceSecure = true, prompt = Prompt.CREATE)
        compose.setContent { LunaTheme(state.preferences) { Surface { PasswordPrompt(Prompt.CREATE, state, model) } } }
        val option = compose.onNodeWithText("Save password with device credential")
        option.assertIsOff()
        option.performClick().assertIsOn()
    }

    @Test fun passwordVisibilityIsIndependentPerInputAndResetsWhenBusy() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        var state by mutableStateOf(CalendarState(prompt = Prompt.CHANGE))
        compose.setContent { LunaTheme(state.preferences) { Surface { PasswordPrompt(Prompt.CHANGE, state, model) } } }
        fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))
        fun shown(label: String) = compose.onNodeWithText(label).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        val labels = listOf("Current password", "New password", "Confirm password")
        for (label in labels) field(label).performTextInput("example")
        assertTrue(labels.all { shown(it) == "•".repeat(7) })
        compose.onNodeWithContentDescription("Show new password").performClick()
        field("New password").performTextInput("1")
        assertEquals("example1", shown("New password"))
        assertEquals("•".repeat(7), shown("Confirm password"))
        compose.onNodeWithContentDescription("Show password confirmation").performClick()
        compose.onNodeWithContentDescription("Hide new password").performClick()
        assertEquals("example", shown("Confirm password"))
        assertEquals("•".repeat(8), shown("New password"))
        assertEquals("•".repeat(7), shown("Current password"))
        compose.runOnIdle { state = state.copy(working = true) }
        compose.onNodeWithContentDescription("Show password confirmation").assertIsNotEnabled()
        assertEquals("•".repeat(7), shown("Confirm password"))
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-mdpi")
    fun savingAnExistingPasswordUsesOnlyOneInput() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val state = CalendarState(deviceSecure = true, prompt = Prompt.SAVE_CREDENTIAL)
        compose.setContent {
            LunaTheme(state.preferences) { Surface { PasswordPrompt(Prompt.SAVE_CREDENTIAL, state, model) } }
        }
        compose.onNodeWithText("Save password with device credential").assertIsDisplayed()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(1)
        compose.onAllNodes(isToggleable()).assertCountEquals(0)
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("example")
        compose.onNodeWithContentDescription("Show password").performClick()
        compose.onNodeWithContentDescription("Hide password").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsEnabled()
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-mdpi")
    fun deviceCredentialOptionsOnSmallScreens() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        var state by mutableStateOf(CalendarState(deviceSecure = false, prompt = Prompt.UNLOCK))
        compose.setContent { LunaTheme(state.preferences) { Surface { PasswordPrompt(Prompt.UNLOCK, state, model) } } }
        val save = compose.onNodeWithText("Save password with device credential")
        val retry = compose.onNodeWithText("Use device credential")
        save.assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Set a PIN, pattern or password in Settings.").assertIsDisplayed()
        retry.assertDoesNotExist()
        compose.runOnIdle { state = state.copy(deviceSecure = true, passwordSaved = true) }
        save.assertDoesNotExist()
        retry.assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle { state = state.copy(working = true) }
        retry.assertIsNotEnabled()
    }

    @Test fun deviceCredentialAndVaultRemovalBothRequireConfirmation() {
        val app = RuntimeEnvironment.getApplication() as LunaApplication
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        app.graph.vault.create("example password".toCharArray())
        app.graph.vault.lock()
        val model = CalendarViewModel(app)
        compose.setContent {
            val state by model.state.collectAsState()
            LunaTheme(state.preferences) {
                Surface {
                    if (state.prompt == Prompt.SAVE_CREDENTIAL) PasswordPrompt(Prompt.SAVE_CREDENTIAL, state, model)
                    else SettingsScreen(state, model, {}, {}, {})
                }
            }
        }
        val credential = compose.onNodeWithText("Use device credential")
        credential.performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText("Save password with device credential").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("example password")
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            val request = checkNotNull(model.state.value.credentialRequest)
            assertFalse(model.state.value.passwordSaved)
            model.credentialResult(request, false)
        }
        compose.onNodeWithText("Cancel").performClick()
        credential.performScrollTo().assertIsOff()
        compose.onNodeWithText("Delete encrypted vault").performScrollTo().performClick()
        compose.onNodeWithText("Delete encrypted vault?").assertIsDisplayed()
        compose.onNodeWithText("Delete vault").assertIsEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Delete encrypted vault?").assertDoesNotExist()
        assertTrue(app.graph.vault.exists())
        assertFalse(model.state.value.passwordSaved)
    }

    @Test fun backupPasswordMustMatchAndCanBeRevealed() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val state = model.state.value.copy(settings = true, transfer = Transfer.SaveBackup, calendarAccess = true)
        compose.setContent {
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
        }
        compose.onNodeWithText("Backup password").performTextInput("test password")
        compose.onNodeWithContentDescription("Show backup password").performClick()
        compose.onNodeWithContentDescription("Hide backup password").assertIsDisplayed()
        compose.onNodeWithText("Confirm password").performTextInput("different")
        compose.onNodeWithText("Save backup").performClick()
        compose.onNodeWithText("Passwords differ").assertIsDisplayed()
    }
}
