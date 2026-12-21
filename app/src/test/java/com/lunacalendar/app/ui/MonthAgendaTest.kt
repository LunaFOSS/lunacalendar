package com.lunacalendar.app.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.data.CalendarPreferences
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.DeviceCalendar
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
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MonthAgendaTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val selected = LocalDate.of(2026, 12, 15)
    private val preferences = Preferences(firstDay = DayOfWeek.SUNDAY, theme = ThemeMode.CUSTOM, accent = Accent.INDIGO)

    @Test fun monthAgendaFollowsSelectionAndNeverChangesTheGridOrSearchWindow() {
        val date = LocalDate.of(2026, 12, 31)
        fun state(span: MonthAgenda, first: DayOfWeek = DayOfWeek.SUNDAY) =
            CalendarState(date = date, preferences = preferences.copy(monthAgenda = span, firstDay = first))
        val month = state(MonthAgenda.MONTH)
        assertEquals(listOf(date), month.agendaWindow.days().toList())
        val week = state(MonthAgenda.WEEK)
        assertEquals(month.window, week.window)
        assertEquals(date, week.agendaWindow.from)
        assertEquals(LocalDate.of(2027, 1, 3), week.agendaWindow.until)
        assertEquals(LocalDate.of(2027, 1, 4), state(MonthAgenda.WEEK, DayOfWeek.MONDAY).agendaWindow.until)
        val leap = month.copy(date = LocalDate.of(2028, 2, 25))
        assertEquals(5, leap.agendaWindow.days().count())
        val query = week.copy(query = "")
        assertEquals(query.window, query.agendaWindow)
        val normal = week.copy(preferences = week.preferences.copy(view = CalendarView.AGENDA))
        assertEquals(normal.window, normal.agendaWindow)
    }

    @Test fun changeRangeFromTheDateHeaderAndPersistAcrossLaunch() {
        val model = CalendarViewModel(app)
        model.setPreferences(preferences)
        fun entry(offset: Long, title: String, hour: Int, color: Int) = selected.plusDays(offset).let { date ->
            date to listOf(Event(id = offset + 10, calendarId = 1, title = title, start = date.atTime(hour, 0),
                end = date.atTime(hour + 1, 0), color = color))
        }
        val all = mapOf(entry(16, "Family dinner", 18, 0xff55b589.toInt()), entry(-1, "Earlier", 8, -1),
            entry(0, "Lunch", 12, 0xff86a5ff.toInt()), entry(17, "Next month", 16, -1),
            entry(4, "Studio class", 10, 0xffc8875e.toInt()), entry(5, "Brunch", 9, 0xff99bdf2.toInt()))
        compose.setContent {
            val state by model.state.collectAsState()
            LunaTheme(state.preferences) {
                Surface { CalendarScreen(state.copy(date = selected, today = selected, schedule = all), model) }
            }
        }
        fun show(range: MonthAgenda) {
            compose.onNodeWithContentDescription("Month agenda").performClick()
            compose.onNodeWithText(range.label).performClick()
            compose.waitForIdle()
            assertEquals(range, CalendarPreferences(app).load().monthAgenda)
        }
        compose.onNodeWithText("Lunch").assertIsDisplayed()
        compose.onNodeWithText("Studio class").assertDoesNotExist()
        show(MonthAgenda.WEEK)
        compose.onNodeWithText("Dec 15 – Dec 19").assertIsDisplayed()
        compose.onNodeWithText("Studio class").assertIsDisplayed()
        compose.onNodeWithText("Brunch").assertDoesNotExist()
        compose.onNodeWithText("Earlier").assertDoesNotExist()
        show(MonthAgenda.MONTH)
        compose.onNodeWithText("Dec 15 – Dec 31").assertIsDisplayed()
        compose.onNodeWithText("Brunch").assertIsDisplayed()
        compose.onNodeWithText("Next month").assertDoesNotExist()
        compose.onNodeWithText("Family dinner").performScrollTo()
        compose.onNodeWithText("Family dinner").assertIsDisplayed()
        show(MonthAgenda.DAY)
        compose.onNodeWithText("Lunch").assertIsDisplayed()
        compose.onNodeWithText("Family dinner").assertDoesNotExist()
    }

    @Test fun displayControlsPersistAndTheCustomThemeIsIndependentOfSystemMode() {
        val model = CalendarViewModel(app)
        compose.setContent {
            val state by model.state.collectAsState()
            LunaTheme(state.preferences) { Surface { SettingsScreen(state, model, {}, {}, {}) } }
        }
        compose.onNodeWithText("Selected day").performClick()
        compose.onNodeWithText("Rest of month").performClick()
        compose.onNodeWithText("Wrap titles in Full month").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText("Custom").performScrollTo().performClick().assertIsSelected()
        val prefs = CalendarPreferences(app).load()
        assertEquals(MonthAgenda.MONTH, prefs.monthAgenda)
        assertFalse(prefs.wrapMonthTitles)
        assertEquals(CustomTheme(), prefs.customTheme)
        assertEquals(ThemeMode.CUSTOM, prefs.theme)
        for (accent in Accent.entries) {
            val black = lunaColors(app, Preferences(theme = ThemeMode.DARK, accent = accent), true)
            val soft = lunaColors(app, prefs.copy(accent = accent), true)
            assertTrue(soft.surface.luminance() > black.surface.luminance())
            assertEquals(soft.surface, lunaColors(app, prefs.copy(accent = accent), false).surface)
        }
    }

    @Test fun mergeReviewLabelsOtherStoresAndRequiresExplicitConfirmation() {
        val home = DeviceCalendar(1, "Home", true, 0xff468c91.toInt())
        val selected = CalendarSource(2, false)
        var state by mutableStateOf(CalendarState(calendarAccess = true, unlocked = true, vaultExists = true,
            mergeSelection = MergeSelection(selected), calendars = listOf(home,
            home.copy(id = 2, name = "School", imported = true, color = 0xff4967c6.toInt()),
            home.copy(id = 3, name = "Other", writable = false)),
            privateCalendars = listOf(DeviceCalendar(-2, "Family", true, 0xff457354.toInt())),
            encryptedCalendars = listOf(com.lunacalendar.core.vault.VaultCalendar("Work", -1, 2)),
            encryptedCategoryCounts = mapOf(2L to emptyMap())))
        var merged: CalendarMerge? = null
        compose.setContent {
            LunaTheme(Preferences()) { Surface {
                MergeCalendars(state, { state = state.copy(mergeSelection = it) },
                    { MergePreview(44, emptyList()) }, {}, {}) { merged = it }
            } }
        }
        compose.onNodeWithText("Merge").assertIsNotEnabled()
        compose.onNodeWithText("44 events").assertIsDisplayed()
        compose.onNode(hasText("Work") and hasText("Encrypted")).assertIsDisplayed().performClick()
        compose.onNode(hasText("Family") and hasText("Private")).assertIsDisplayed()
        compose.onNodeWithText("Other").assertDoesNotExist()
        compose.onNodeWithText("Merge").performClick()
        compose.onNodeWithText("Luna Calendar encrypts events and attachments", substring = true).assertIsDisplayed()
        compose.onNodeWithText("past access", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertNull(merged)
        compose.onNodeWithText("Home").performClick()
        compose.onNodeWithText("Merge").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertNull(merged)
        compose.onNodeWithText("Remove the empty source calendar").performClick()
        compose.onNodeWithText("Merge").performClick()
        compose.onNodeWithText("Move events").performClick()
        assertEquals(CalendarMerge(selected, CalendarSource(1, false), false, 44), merged)
    }

    @Test fun mergeOutOfVaultWarnsAboutDestinationAndPlaintextSchedule() {
        val from = CalendarSource(7L, true)
        val home = DeviceCalendar(7L, "Home", true, 0xff468c91.toInt())
        val state = CalendarState(calendarAccess = true, unlocked = true, vaultExists = true, calendars = listOf(home),
            encryptedCalendars = listOf(com.lunacalendar.core.vault.VaultCalendar("Home", -1, 7L)),
            encryptedCategoryCounts = mapOf(7L to emptyMap()), mergeSelection = MergeSelection(from))
        val sourceOnly = ExportPlan(options = ExportOptions(system = emptySet(), encryptedCalendars = setOf(7L)))
        val destination = ExportPlan(options = ExportOptions(TransferFile.ICS, setOf(7L), emptySet()))
        var merged: CalendarMerge? = null
        compose.setContent {
            LunaTheme(Preferences()) { Surface {
                MergeCalendars(state, {}, { MergePreview(3, listOf(sourceOnly, destination)) }, {}, {}) { merged = it }
            } }
        }
        compose.onNode(hasText("Home") and hasText("System")).performClick()
        compose.onNodeWithText("Merge").performClick()
        compose.onNodeWithText("lose vault protection", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Home (System) will include these events in plain text.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("will pause.", substring = true).assertIsDisplayed()
        assertNull(merged)
        compose.onNodeWithText("Move events").performClick()
        assertEquals(CalendarMerge(from, CalendarSource(7L, false), true, 3), merged)
    }

    @Test fun encryptedExportNoteFollowsSelectedScope() {
        val model = CalendarViewModel(app)
        var options by mutableStateOf(ExportOptions())
        compose.setContent {
            LunaTheme(Preferences()) { Surface {
                TransferScreen(CalendarState(transfer = Transfer.Export, vaultExists = true, exportOptions = options),
                    model, {}, {})
            } }
        }
        compose.onNodeWithText("wait for you to unlock the vault", substring = true).assertIsDisplayed()
        compose.runOnIdle { options = options.copy(encryptedCalendars = emptySet()) }
        compose.onNodeWithText("wait for you to unlock the vault", substring = true).assertDoesNotExist()
    }
}
