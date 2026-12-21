package com.lunacalendar.app.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.CalendarContract
import android.view.View
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.R
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.model.HolidayCalendar
import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.model.MarkerStyle
import com.lunacalendar.app.storage.CalendarFixture
import com.lunacalendar.core.Event
import com.lunacalendar.core.PRIVATE_CALENDAR_ID
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class WidgetSetupActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as LunaApplication
    private val widgets get() = app.graph.widgets
    private val host get() = shadowOf(AppWidgetManager.getInstance(app))
    private val id = 47

    private fun bind(type: Class<*>, widgetId: Int = id) {
        host.addBoundWidget(widgetId, AppWidgetProviderInfo().apply { provider = ComponentName(app, type) })
    }

    private fun configure(widgetId: Int = id) =
        Intent(app, WidgetSetupActivity::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)

    private fun setup() = Robolectric.buildActivity(WidgetSetupActivity::class.java, configure())
        .setup().windowFocusChanged(true)

    private fun awaitText(label: String) = compose.waitUntil(12_000) {
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    private fun result(activity: Activity, expected: Int, widgetId: Int = id) {
        if (!activity.isFinishing) compose.waitUntil(12_000) {
            compose.waitForIdle()
            activity.isFinishing
        }
        val shadow = shadowOf(activity)
        assertEquals(expected, shadow.resultCode)
        assertEquals(widgetId, shadow.resultIntent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
    }

    @Test fun monthSelectionSurvivesRecreationAndSaveReturnsTheBoundId() {
        bind(MonthWidget::class.java)
        val provider = CalendarFixture()
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
        shadowOf(app).grantPermissions(*calendarPermissions)
        try {
            val calendars = app.graph.system
            calendars.ensureCalendar()
            val start = LocalDate.now().atTime(9, 0)
            val school = calendars.importCalendar("School", -1,
                listOf(Event(calendarId = -1, title = "Lecture", start = start, end = start.plusHours(1))))
            setup().use { controller ->
                awaitText("School")
                compose.onNodeWithText("Month widget").assertIsDisplayed()
                compose.onNodeWithContentDescription("Only School").performClick()
                compose.onNodeWithText("Luna Calendar").assertIsOff()
                assertFalse(widgets.configured(id))
                controller.recreate()
                awaitText("School")
                compose.onNodeWithText("School").assertIsOn()
                compose.onNodeWithText("Luna Calendar").assertIsOff()
                compose.onNodeWithText("Save").performClick()
                result(controller.get(), Activity.RESULT_OK)
                assertEquals(WidgetConfig(system = setOf(school)), widgets.config(id))
                assertEquals(View.VISIBLE, host.getViewFor(id).findViewById<View>(R.id.widget_grid).visibility)
            }
        } finally {
            provider.db.close()
        }
    }

    @Test fun holidaysCanBeTheOnlySourceWithoutPermissionOrAVault() {
        shadowOf(app).denyPermissions(*calendarPermissions)
        val prefs = app.graph.settings.load()
        app.graph.settings.save(prefs.copy(holidays = listOf(HolidayCalendar("US", "United States"))))
        bind(AgendaWidget::class.java)
        setup().use { controller ->
            awaitText("United States")
            compose.onNodeWithText("United States").performScrollTo().assertIsOn()
            compose.onNodeWithText("Save").performClick()
            result(controller.get(), Activity.RESULT_OK)
            assertEquals(WidgetConfig(system = emptySet()), widgets.config(id))
            assertFalse(app.graph.vault.exists())
        }
    }

    @Test fun markerChangesSurviveRotationAndOnlySaveToTheSelectedWidget() {
        bind(AgendaWidget::class.java)
        bind(MonthWidget::class.java, id + 1)
        val prefs = app.graph.settings.load()
        val initial = WidgetConfig(system = emptySet(), agendaDays = 7)
        widgets.configure(id, initial, null, widgets.revision)
        widgets.configure(id + 1, WidgetConfig(), null, widgets.revision)
        setup().use { controller ->
            awaitText("Event markers")
            compose.onNodeWithText("Event markers").performClick()
            compose.onNodeWithText("This widget").performClick()
            compose.onNodeWithText("Full icons").performScrollTo().performClick()
            controller.recreate()
            awaitText("This widget")
            compose.onNodeWithText("Full icons").assertIsSelected()
            compose.onNodeWithContentDescription("Back").performClick()
            assertEquals(initial, widgets.config(id))
            compose.onNodeWithText("Save").performClick()
            result(controller.get(), Activity.RESULT_OK)
        }
        val custom = initial.copy(eventMarkers = EventMarkers(MarkerStyle.FULL_ICONS))
        assertEquals(custom, widgets.config(id))
        assertNull(widgets.config(id + 1).eventMarkers)
        assertEquals(prefs, app.graph.settings.load())
        setup().use { controller ->
            awaitText("Event markers")
            compose.onNodeWithText("Event markers").performClick()
            compose.onNodeWithText("Follow app").performClick()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithContentDescription("Back").performClick()
            result(controller.get(), Activity.RESULT_CANCELED)
        }
        assertEquals(custom, widgets.config(id))
    }

    @Test fun privateCalendarDoesNotRequireProviderAccessOrUnlock() {
        bind(AgendaWidget::class.java)
        app.graph.vault.create("test password".toCharArray())
        app.graph.vault.lock()
        setup().use { controller ->
            awaitText("Personal")
            compose.onNodeWithText("Allow calendar access").assertIsDisplayed()
            compose.onNodeWithText("Personal").assertIsOff().performClick()
            compose.onNodeWithText("Save").performClick()
            result(controller.get(), Activity.RESULT_OK)
            assertEquals(setOf(PRIVATE_CALENDAR_ID), widgets.config(id).privateCalendars)
            assertEquals(emptySet<Long>(), widgets.config(id).system)
            assertFalse(widgets.config(id).hasEncryptedData)
            assertFalse(app.graph.vault.isOpen)
        }
    }

    @Test fun cancelLeavesExistingAgendaConfigurationUntouched() {
        bind(AgendaWidget::class.java)
        app.graph.vault.create("test password".toCharArray())
        app.graph.vault.lock()
        val initial = WidgetConfig(system = emptySet())
        widgets.configure(id, initial, null, widgets.revision)
        setup().use { controller ->
            awaitText("Agenda widget")
            compose.onNodeWithText("Titles").performScrollTo().performClick()
            compose.onNodeWithContentDescription("Back").performClick()
            result(controller.get(), Activity.RESULT_CANCELED)
            assertEquals(initial, widgets.config(id))
            assertFalse(app.graph.vault.isOpen)
        }
    }

    @Test fun temporaryRevealRequiresAuthenticationAndNeverUnlocksTheMainSession() {
        bind(AgendaWidget::class.java)
        val password = "widget test password"
        app.graph.vault.create(password.toCharArray())
        app.graph.vault.lock()
        setup().use { controller ->
            awaitText("Agenda widget")
            compose.onNodeWithText("5 min").performScrollTo().performClick()
            compose.onNodeWithText("Save").performClick()
            awaitText("Unlock encrypted events")
            compose.onNode(hasSetTextAction()).performTextInput("wrong password")
            compose.onNodeWithText("Unlock").performClick()
            awaitText("Incorrect password or damaged data")
            assertFalse(widgets.configured(id))
            compose.onNodeWithText("Cancel").performClick()
            awaitText("Agenda widget")
            compose.onNodeWithText("5 min").assertIsSelected()
            compose.onNodeWithText("Save").assertIsEnabled()
            assertFalse(widgets.configured(id))

            compose.onNodeWithText("Save").performClick()
            awaitText("Unlock encrypted events")
            compose.onNode(hasSetTextAction()).performTextInput(password)
            compose.onNodeWithText("Unlock").performClick()
            result(controller.get(), Activity.RESULT_OK)
            assertEquals(WidgetConfig(system = emptySet(), revealMinutes = 5), widgets.config(id))
            assertFalse(app.graph.vault.isOpen)
            val view = host.getViewFor(id)
            assertEquals(View.GONE, view.findViewById<View>(R.id.widget_grid).visibility)
            assertEquals("Reveal encrypted events", view.findViewById<View>(R.id.widget_private).contentDescription)
        }
    }

    @Test fun exportedSetupRejectsUnboundOrForeignIdsAndPrivateCommands() {
        bind(MonthWidget::class.java)
        val foreign = id + 1
        bind(WidgetReceiver::class.java, foreign)
        fun rejected(intent: Intent, expectedId: Int) {
            Robolectric.buildActivity(WidgetSetupActivity::class.java, intent).create().use {
                result(it.get(), Activity.RESULT_CANCELED, expectedId)
                assertFalse(widgets.configured(expectedId))
            }
        }
        rejected(configure().apply { removeExtra(AppWidgetManager.EXTRA_APPWIDGET_ID) }, AppWidgetManager.INVALID_APPWIDGET_ID)
        rejected(configure(501), 501)
        rejected(configure(foreign), foreign)
        rejected(configure().setAction(WIDGET_ACTION), id)
    }
}
