package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.*
import com.lunacalendar.core.Event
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
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class HolidaysScreenTest {
    @get:Rule val compose = createComposeRule()
    private val us = HolidayRegion("US", "United States", null, setOf("public", "government", "unofficial"))
    private val ny = HolidayRegion("US-NY", "United States", "New York", us.categories)
    private val qc = HolidayRegion("CA-QC", "Canada", "Québec", setOf("public", "government"))
    private val regions = listOf(us, ny, qc, HolidayRegion("CA", "Canada", null, setOf("public")),
        HolidayRegion("JP", "Japan", null, setOf("public", "bank")),
        HolidayRegion("GB", "United Kingdom", null, setOf("public")),
        HolidayRegion("DE", "Germany", null, setOf("public")),
        HolidayRegion("DE-BE", "Germany", "Berlin", setOf("public", "school"), mapOf("school" to 2020..2029)),
        HolidayRegion("FR", "France", null, setOf("public")),
        HolidayRegion("AU", "Australia", null, setOf("public")),
        HolidayRegion("ES", "Spain", null, setOf("public")))
    private var saved by mutableStateOf(emptyList<HolidayCalendar>())

    private var permissions = 0
    private val christmas = HolidayChoiceDates("Christmas Day", (2025..2029).map { LocalDate.of(it, 12, 25) }, "public")
    private val observed = HolidayChoiceDates("Christmas Day (observed)", listOf(LocalDate.of(2027, 12, 24)), "public")
    private val governmentDay = christmas.copy(category = "government")
    private val unofficial = listOf(
        HolidayChoiceDates("Christmas Eve", (2025..2029).map { LocalDate.of(it, 12, 24) }, "unofficial"),
        HolidayChoiceDates("Halloween", (2025..2029).map { LocalDate.of(it, 10, 31) }, "unofficial"),
        HolidayChoiceDates("Valentine's Day", (2025..2029).map { LocalDate.of(it, 2, 14) }, "unofficial"),
    )
    private val choices = listOf(christmas, observed, governmentDay, HolidayChoiceDates("Labor Day",
        listOf(LocalDate.of(2026, 9, 7), LocalDate.of(2027, 9, 6)), "public")) + unofficial

    private fun render(load: suspend () -> List<HolidayRegion> = { regions }) {
        compose.setContent {
            LunaTheme(Preferences()) {
                Surface {
                    HolidaysScreen(saved, load, {}, loadHolidays = { _, types -> choices.filter { it.category in types } },
                        requestNotifications = { permissions++ }) { saved = it }
                }
            }
        }
    }

    @Test @Config(qualifiers = "en-rUS-w812dp-h375dp-land-mdpi")
    fun landscapeHolidayShowsRemindersBesidePersonalDetails() {
        val model = CalendarViewModel(RuntimeEnvironment.getApplication())
        val start = LocalDate.of(2027, 12, 25).atStartOfDay()
        val holiday = Event(1, -1, "Christmas Day", start, start.plusDays(1), allDay = true, holidayKey = "US",
            categories = listOf("Public"))
        val state = CalendarState(editor = Editor(holiday), preferences = Preferences(holidays = listOf(HolidayCalendar("US", us.name))))
        var attached = false
        compose.setContent {
            LunaTheme(state.preferences) {
                Surface { HolidayEditor(state, model, { attached = true }, {}, {}) }
            }
        }
        val reminders = compose.onNodeWithText("Add notification").assertIsDisplayed().getUnclippedBoundsInRoot()
        val details = compose.onNodeWithText("Location & URL").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(details.left > reminders.right)
        compose.onNodeWithText("Attach file").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(attached) }
        compose.onNodeWithText("Export .ics").performClick()
        compose.onNodeWithText("Export saved holiday?").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "en-rUS-w812dp-h375dp-land-mdpi")
    fun landscapeRegionOptionsAndIndividualDatesShareAvailableWidth() {
        render()
        fun bounds(label: String) = compose.onNodeWithText(label).assertIsDisplayed().getUnclippedBoundsInRoot()
        val heading = bounds("Holidays")
        val search = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertTrue(heading.top < search.bottom && search.top < heading.bottom)
        assertTrue(bounds("Australia").left > bounds("United States").right)
        compose.onNodeWithText("United States").performClick()
        assertTrue(bounds("Notifications").left > bounds("Categories").right)
        compose.onNodeWithText("Choose holidays").performScrollTo().performClick()
        assertTrue(bounds(observed.title).left > bounds(christmas.title).right)
        compose.onNodeWithContentDescription("Show dates for Christmas Day").performClick()
        assertTrue(bounds("Dec 25, 2026").left > bounds("Dec 25, 2025").right)
        compose.onNodeWithText("Dec 25, 2026").performClick().assertIsOff()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Add").performClick()
        compose.runOnIdle {
            assertEquals(setOf(holidayDateKey(christmas.dates[1], christmas.key)), saved.single().hiddenDates)
        }
    }

    @Test fun chooseRegionCategoriesAndColorThenHideEditAndRemove() {
        render()
        compose.onNodeWithText("$HOLIDAY_FIRST_YEAR–$HOLIDAY_LAST_YEAR").assertIsDisplayed()
        compose.onNodeWithText("United States").performClick()
        compose.onNodeWithText("Nationwide").performClick()
        compose.onNodeWithText("New York").performClick()
        compose.onNodeWithText(holidayCategoryLabel("unofficial")).assertIsOff()
        val public = compose.onNodeWithText(holidayCategoryLabel("public"))
        val government = compose.onNodeWithText(holidayCategoryLabel("government"))
        public.assertIsOn().performClick()
        compose.onNodeWithText("Add").assertIsNotEnabled()
        government.performClick()
        public.performClick()
        compose.onNodeWithText("Color").performClick()
        compose.onNodeWithContentDescription("Indigo").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Add").performClick()
        val entry = HolidayCalendar(ny.key, ny.name, setOf("government", "public"), 0xff575dc3.toInt())
        compose.runOnIdle { assertEquals(listOf(entry), saved) }
        val shown = compose.onNodeWithContentDescription("Show ${ny.name}")
        shown.assertIsOn().performClick()
        compose.onNodeWithText(ny.name).performClick()
        government.performClick()
        compose.onNodeWithText("Save").performClick()
        shown.assertIsOff()
        compose.runOnIdle { assertEquals(listOf(entry.copy(categories = setOf("public"), visible = false)), saved) }
        compose.onNodeWithText(ny.name).performClick()
        compose.onNodeWithText("Remove calendar").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(1, saved.size) }
        compose.onNodeWithText("Remove calendar").performScrollTo().performClick()
        compose.onNodeWithText("Remove").performClick()
        shown.assertDoesNotExist()
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
    }

    @Test fun searchByCodeOrUnaccentedRegionKeepsDistinctCalendarsAndExcludesDuplicates() {
        render()
        val search = compose.onNode(hasSetTextAction())
        search.performTextReplacement("US-NY")
        compose.onNodeWithText(ny.name).performClick()
        compose.onNodeWithText("Add").performClick()
        search.performTextReplacement("Quebec")
        compose.onNodeWithText(qc.name).performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        search.assert(hasText("Quebec"))
        compose.onNodeWithText(qc.name).performClick()
        compose.onNodeWithText("Add").performClick()
        compose.runOnIdle { assertEquals(listOf(ny.key, qc.key), saved.map { it.key }) }
        search.performTextReplacement("US-NY")
        compose.onNodeWithText("Add calendar").assertDoesNotExist()
        compose.onNodeWithText(ny.name).performClick()
        compose.onNodeWithText("Save").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        search.performTextReplacement("Berlin")
        compose.onNodeWithText("Germany · Berlin").performClick()
        compose.onNodeWithText("2020–2029").assertIsDisplayed()
        compose.onNodeWithText(holidayCategoryLabel("school")).assertIsOff()
        compose.onNodeWithContentDescription("Back").performClick()
        search.performTextReplacement("nowhere")
        compose.onNodeWithText("No matches").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithText(ny.name).assertIsDisplayed()
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h620dp-night-mdpi")
    fun missingCatalogCanBeRetriedAndUnavailableSelectionsRemoved() {
        var failed = false
        saved = listOf(HolidayCalendar("XX", "Old country"))
        render {
            if (!failed) {
                failed = true
                error("Missing catalog")
            }
            regions
        }
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("Unavailable").performClick()
        compose.onNodeWithText("Remove").performClick()
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
        compose.onNodeWithText("United States").performClick()
        compose.onNodeWithText("Add").performClick()
        compose.runOnIdle { assertEquals("US", saved.single().key) }
    }

    @Test fun chooseByNameAndDateSearchBulkChangeAndCancel() {
        render()
        compose.onNodeWithText("United States").performClick()
        compose.onNodeWithText("Choose holidays").performClick()
        val search = compose.onNode(hasSetTextAction())
        search.performTextReplacement("Christmas")
        compose.onNodeWithText("Deselect all").performClick()
        compose.onNodeWithText("Christmas Day").assertIsOff()
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithText("Labor Day").assertIsOn()
        compose.onNodeWithContentDescription("Show dates for Christmas Day").performClick()
        val day = compose.onNodeWithText("Dec 25, 2027")
        day.assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Dec 25, 2026").assertIsOff()
        compose.onNodeWithText("1 of 5 dates").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
        compose.onNodeWithText("Choose holidays").performClick()
        compose.onNodeWithText("Select all").performClick()
        compose.onNodeWithText("Christmas Day").assertIsOn()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Add").performClick()
        compose.runOnIdle {
            val selection = saved.single()
            assertEquals(setOf(observed.key), selection.hiddenTitles)
            assertEquals(christmas.dates.filter { it.year != 2027 }.map {
                holidayDateKey(it, christmas.key)
            }.toSet(), selection.hiddenDates)
        }
        compose.onNodeWithText("United States").performClick()
        compose.onNodeWithText("Choose holidays").performClick()
        compose.onNodeWithText("1 of 5 dates").assertIsDisplayed()
        compose.onNodeWithText("Christmas Day").performClick().assertIsOn()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertTrue(saved.single().hiddenDates.isEmpty())
            assertEquals(setOf(observed.key), saved.single().hiddenTitles)
            assertEquals(0, permissions)
        }
    }

    @Test fun deselectOnlyUnofficialThenShowOneAndKeepPublicDates() {
        render()
        compose.onNodeWithText("United States").performClick()
        compose.onNodeWithText("Unofficial").performClick()
        compose.onNodeWithText("Choose holidays").performClick()
        compose.onNodeWithText("All categories").performClick()
        compose.onNodeWithText("Unofficial").performClick()
        compose.onNodeWithText("Deselect all").performClick()
        compose.onNodeWithText("Christmas Eve").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Halloween").assertIsOff()
        compose.onNodeWithText("Valentine's Day").assertIsOff()
        compose.onNodeWithText("Unofficial").performClick()
        compose.onNodeWithText("All categories").performClick()
        compose.onNodeWithText("Christmas Day").assertIsOn()
        compose.onNodeWithText("Labor Day").assertIsOn()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Add").performClick()
        compose.runOnIdle {
            assertEquals(unofficial.drop(1).map { it.key }.toSet(), saved.single().hiddenTitles)
            assertTrue(saved.single().hiddenDates.isEmpty())
        }
    }

    @Test fun bulkSelectionUsesSearchAndCategoryEvenWhenNamesOverlap() {
        render()
        compose.onNodeWithText("United States").performClick()
        compose.onNodeWithText("Government").performClick()
        compose.onNodeWithText("Choose holidays").performClick()
        compose.onNodeWithText("Public · 5 of 5 dates").assertIsOn()
        compose.onNodeWithText("Government · 5 of 5 dates").assertIsOn()
        compose.onNodeWithText("All categories").performClick()
        compose.onNodeWithText("Public").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Christmas")
        compose.onNodeWithText("Deselect all").performClick()
        compose.onNodeWithText("Public").performClick()
        compose.onNodeWithText("All categories").performClick()
        compose.onNodeWithText("Public · 0 of 5 dates").assertIsOff()
        compose.onNodeWithText("Government · 5 of 5 dates").assertIsOn()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Add").performClick()
        compose.runOnIdle {
            assertEquals(setOf(christmas.key, observed.key), saved.single().hiddenTitles)
        }
    }

    @Test fun calendarAndCategoryAlertsSaveTogetherAndRequestPermission() {
        render()
        compose.onNodeWithText("United States").performClick()
        compose.onNodeWithText("Government").performClick()
        compose.onNodeWithText("All holidays").performScrollTo().performClick()
        compose.onNodeWithText("On the day").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Government holidays").performScrollTo().performClick()
        compose.onNodeWithText("1 day").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("1 day before at 9:00 AM").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("On the day at 9:00 AM").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, permissions) }
        compose.onNodeWithText("Add").performClick()
        compose.runOnIdle {
            assertEquals(1, permissions)
            assertEquals(listOf(-540), saved.single().reminders)
            assertEquals(mapOf("government" to listOf(900)), saved.single().categoryReminders)
        }
        compose.onNodeWithText("United States").performClick()
        compose.onNodeWithContentDescription("Remove On the day at 9:00 AM").performScrollTo().performClick()
        compose.onNodeWithText("Government").performScrollTo().performClick()
        compose.onNodeWithText("Government holidays").assertDoesNotExist()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(1, permissions)
            assertTrue(saved.single().reminders.isEmpty())
            assertFalse(saved.single().hasReminders)
        }
    }
}
