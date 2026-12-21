package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.CategoryPlan
import com.lunacalendar.core.vault.VaultCalendar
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
class BulkCategoriesTest {
    @get:Rule val compose = createComposeRule()
    private val calendar = CategoryCalendar(CalendarSource(4, true), "School", setOf("Exam"), true)
    private val events = mapOf(
        1L to listOf("Class"), 2L to listOf("Lab", "Class"), 3L to listOf("Exam"),
        4L to emptyList(), 5L to listOf("Lab"), 6L to listOf("Exam", "Class"),
    )
    private var saved: CategoryPlan? = null

    private fun open(rows: Map<Long, List<String>> = events) {
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface { BulkCategories(calendar, false, {}, { rows }) { saved = it } }
            }
        }
        waitFor("New category")
    }

    private fun waitFor(text: String) {
        compose.waitUntil(timeoutMillis = 5000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun addingSeveralLabelsShowsCountsAndVisibilityBeforeCommitting() {
        open()
        compose.onNodeWithContentDescription("Encrypted").assertIsDisplayed()
        compose.onNodeWithText("Apply").assertIsNotEnabled()
        compose.onNodeWithText("Class").performClick().assertIsOn()
        waitFor("3 of 6 events will change")
        compose.onNodeWithText("New category").performTextInput("Spring term")
        compose.onNodeWithContentDescription("Add category").performClick()
        waitFor("6 events will change")
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Update 6 events?").assertIsDisplayed()
        compose.onNodeWithText("1 event will become visible.").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertNull(saved)
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Update").performClick()
        assertEquals(6, saved!!.changes.size)
        assertEquals(listOf("Lab", "Class", "Spring term"), saved!!.changes[2L])
    }

    @Test fun restrictedReplaceCanTargetUntaggedAndMultipleExistingCategories() {
        open()
        compose.onNodeWithText("Replace").performClick()
        compose.onNodeWithText("All events").performClick()
        compose.onNodeWithContentDescription("Only Uncategorized").performClick()
        compose.onNodeWithText("Uncategorized").assertIsOn()
        compose.onNodeWithText("Exam").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Lab").performClick()
        waitFor("3 of 6 events will change")
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Replace all categories with Lab").assertIsDisplayed()
        compose.onNodeWithText("Update").performClick()
        assertEquals(setOf(3L, 4L, 6L), saved!!.changes.keys)
        assertTrue(saved!!.changes.values.all { it == listOf("Lab") })
    }

    @Test fun removeAllCountsOnlyPreviouslyTaggedEvents() {
        open()
        compose.onNodeWithText("Remove").performClick()
        compose.onNodeWithText("All").performClick()
        waitFor("5 of 6 events will change")
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Update").performClick()
        assertEquals(5, saved!!.changes.size)
        assertTrue(saved!!.changes.values.all { it.isEmpty() })
    }

    @Test fun renameCanMergeTwoLabelsAcrossTheWholeCalendar() {
        open()
        compose.onNodeWithText("Rename").performClick()
        compose.onNodeWithText("Lab").performClick()
        compose.onNodeWithText("Rename to").performTextInput("Class")
        waitFor("2 of 6 events will change")
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Merge Lab into Class").assertIsDisplayed()
        compose.onNodeWithText("Update").performClick()
        assertEquals(mapOf(2L to listOf("Class"), 5L to listOf("Class")), saved!!.changes)
    }

    @Test fun untaggedCalendarCanReceiveItsFirstLabelWithoutAnExtraTap() {
        open(events.mapValues { emptyList() })
        compose.onNodeWithText("Remove").assertDoesNotExist()
        compose.onNodeWithText("New category").performTextInput("First")
        waitFor("6 events will change")
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Update").performClick()
        assertTrue(saved!!.changes.values.all { it == listOf("First") })
    }

    @Test fun settingsOnlyExposeEditableScopesAndClosePrivatePageOnLock() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        var state by mutableStateOf(CalendarState(calendarAccess = true, vaultExists = true, unlocked = true,
            calendars = listOf(DeviceCalendar(4, "Reference", false, 0), DeviceCalendar(5, "Office", true, 0)),
            encryptedCalendars = listOf(VaultCalendar("Class", 0, id = 4)),
            encryptedCategoryCounts = mapOf(0L to emptyMap(), 4L to mapOf("Lab" to 1))))
        compose.setContent { LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } } }
        compose.onNodeWithText("Reference").performScrollTo().performClick()
        compose.onNodeWithText("Edit categories").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Office").performScrollTo().performClick()
        compose.onNodeWithText("Edit categories").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Edit Personal categories").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Class").performScrollTo().performClick()
        compose.onNodeWithText("Edit categories").performClick()
        compose.runOnIdle { state = state.copy(unlocked = false) }
        compose.onNodeWithText("Edit categories").assertDoesNotExist()
        compose.onNodeWithText("Class").assertDoesNotExist()
        compose.onNodeWithText("Edit Personal categories").assertDoesNotExist()
    }
}
