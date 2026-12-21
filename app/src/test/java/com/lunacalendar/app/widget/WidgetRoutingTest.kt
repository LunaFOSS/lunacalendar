package com.lunacalendar.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.model.Prompt
import com.lunacalendar.app.ui.CalendarViewModel
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.PRIVATE_CALENDAR_ID
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class WidgetRoutingTest {
    private val app: LunaApplication get() = RuntimeEnvironment.getApplication() as LunaApplication
    private val day = LocalDate.of(2027, 8, 5)
    private val actions = WidgetActions(app, 77)

    @Test fun routesAreUniqueAndPrivateContentDoesNotEnterLauncherIntents() {
        val private = WidgetEntry(day.atTime(10, 0), day.atTime(11, 0), false, "Secret", "Private clinic",
            token = "opaque")
        val tap = actions.open(private, day)
        val intent = shadowOf(tap).savedIntent
        assertEquals(WidgetTarget(77, WidgetRoute.ENCRYPTED, day, "opaque"), widgetTarget(intent))
        assertEquals(setOf(AppWidgetManager.EXTRA_APPWIDGET_ID), intent.extras?.keySet())
        assertFalse(intent.toUri(0).contains("Secret"))
        assertFalse(intent.toUri(0).contains("clinic"))
        val system = actions.open(private.copy(storage = EventStorage.SYSTEM, eventId = 31, token = null), day)
        val local = actions.open(private.copy(storage = EventStorage.PRIVATE, eventId = 31, token = null), day)
        assertEquals(WidgetTarget(77, WidgetRoute.SYSTEM, day, "31"), widgetTarget(shadowOf(system).savedIntent))
        assertEquals(WidgetTarget(77, WidgetRoute.PRIVATE, day, "31"), widgetTarget(shadowOf(local).savedIntent))
        assertNotEquals(system, local)
        assertFalse(shadowOf(local).savedIntent.toUri(0).contains("Secret"))
        assertNotEquals(actions.previous(), actions.next())
        assertNotEquals(actions.reveal(), actions.configure())
        assertNotEquals(actions.open(day), actions.open(day.plusDays(1)))
        assertNotEquals(actions.add(day), WidgetActions(app, 2).add(day))
        assertNotEquals(actions.open(day), actions.encryptedDay(day))
        for (bad in listOf("bad", "0/ADD/0", "1/DATE/9999999", "1/SYSTEM/0/0", "1/PRIVATE/0/-1", "1/PRIVATE/0",
            "1/PRIVATE/0/unknown", "1/ENCRYPTED/1/" + "x".repeat(300))) {
            assertNull(widgetTarget(Intent(WIDGET_TARGET, Uri.parse("lunacal://widget/$bad"))))
        }
    }

    @Test fun collectionClicksUseTheSameLinksAndDoNotIncludeEventDetails() {
        val secret = WidgetEntry(day.atTime(10, 0), day.atTime(11, 0), false, "Secret", "Clinic", token = "opaque")
        val template = actions.rowTemplate()
        val items = listOf(secret, secret.copy(storage = EventStorage.SYSTEM, eventId = 31, token = null),
            secret.copy(storage = EventStorage.PRIVATE, eventId = 32, token = null))
        for (item in items) {
            val row = actions.row(day, item)
            assertFalse(row.toUri(0).contains(secret.title))
            assertFalse(row.toUri(0).contains(secret.location))
            template.send(app, 0, row)
            assertEquals(widgetTarget(shadowOf(actions.open(item, day)).savedIntent), widgetTarget(shadowOf(app).nextStartedActivity))
        }
        template.send(app, 0, actions.row(day))
        assertEquals(WidgetTarget(77, WidgetRoute.DATE, day, ""), widgetTarget(shadowOf(app).nextStartedActivity))
        template.send(app, 0, WidgetActions(app, 78).row(day))
        assertNull(widgetTarget(shadowOf(app).nextStartedActivity))
    }

    @Test fun privateEventOpensWithoutCalendarPermissionOrVaultUnlock() {
        val widgets = app.graph.widgets
        shadowOf(AppWidgetManager.getInstance(app)).addBoundWidget(77, AppWidgetProviderInfo().apply {
            provider = ComponentName(app, AgendaWidget::class.java)
        })
        val item = app.graph.privateCalendars.save(Event(calendarId = PRIVATE_CALENDAR_ID, title = "Appointment",
            start = day.atTime(12, 0), end = day.atTime(13, 0)))
        widgets.configure(77, WidgetConfig(system = emptySet(), privateCalendars = setOf(item.calendarId)), null, widgets.revision)
        val store = ViewModelStore()
        val model = CalendarViewModel(app)
        store.put("widget", model)
        try {
            model.resume()
            model.openWidget(WidgetTarget(77, WidgetRoute.PRIVATE, day, item.id.toString()))
            val main = shadowOf(Looper.getMainLooper())
            for (i in 0..300) {
                main.idleFor(20, TimeUnit.MILLISECONDS)
                if (model.state.value.editor != null) break
                Thread.sleep(5)
            }
            assertEquals(item, model.state.value.editor?.draft)
            assertNull(model.state.value.prompt)
            assertFalse(model.state.value.calendarAccess)
            assertFalse(app.graph.vault.isOpen)
        } finally {
            store.clear()
            widgets.remove(intArrayOf(77))
        }
    }

    @Test fun encryptedDateUnlockIsCancellableAndIndependentOfOrdinaryActions() {
        val widgets = app.graph.widgets
        val manager = AppWidgetManager.getInstance(app)
        shadowOf(manager).addBoundWidget(77, AppWidgetProviderInfo().apply {
            provider = ComponentName(app, MonthWidget::class.java)
        })
        app.graph.vault.create("test phrase".toCharArray())
        app.graph.vault.lock()
        widgets.configure(77, WidgetConfig(system = emptySet(), revealMinutes = 1), emptyList(), widgets.revision)
        val store = ViewModelStore()
        val model = CalendarViewModel(app)
        store.put("widget", model)
        try {
            model.resume()
            fun route(token: android.app.PendingIntent) = model.openWidget(checkNotNull(widgetTarget(shadowOf(token).savedIntent)))
            route(actions.encryptedDay(day))
            assertEquals(Prompt.UNLOCK, model.state.value.prompt)
            model.prompt(null)
            route(actions.add(day))
            assertEquals(day, model.state.value.editor?.draft?.firstDay)
            assertFalse(app.graph.vault.isOpen)
            model.closeEditor()
            route(actions.encryptedDay(day))
            model.authenticate("test phrase".toCharArray())
            val main = shadowOf(Looper.getMainLooper())
            for (i in 0..1500) {
                main.idleFor(20, TimeUnit.MILLISECONDS)
                if (model.state.value.unlocked) break
                Thread.sleep(5)
            }
            assertTrue(model.state.value.unlocked)
            assertEquals(day, model.state.value.date)
            assertNull(model.state.value.editor)
            model.lock()
            widgets.remove(intArrayOf(77))
            route(actions.encryptedDay(day))
            assertNull(model.state.value.prompt)
        } finally {
            store.clear()
            app.graph.vault.destroy()
        }
    }
}
