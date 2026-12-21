package com.lunacalendar.app.widget

import android.app.AlarmManager
import android.app.KeyguardManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.pm.ProviderInfo
import android.provider.CalendarContract
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.descendants
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.R
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.model.HolidayCalendar
import com.lunacalendar.app.storage.CalendarFixture
import com.lunacalendar.core.Event
import com.lunacalendar.core.PRIVATE_CALENDAR_ID
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class WidgetControllerTest {
    private val app: LunaApplication get() = RuntimeEnvironment.getApplication() as LunaApplication
    private val manager get() = AppWidgetManager.getInstance(app)
    private val folder get() = app.noBackupFilesDir.resolve("test-widgets")
    private val keys = SoftwareKeys()
    private var clockOffset = 0L
    private fun newCache() = WidgetCache(folder, keys, { SystemClock.elapsedRealtime() + clockOffset })
    private val cache by lazy { newCache() }
    private val widgets by lazy { WidgetController(app, app.graph, cache) }
    private val today = LocalDate.now()
    private lateinit var event: Event
    private val agenda = 17
    private val month = 24
    private val hidden = WidgetConfig(system = emptySet())
    private val busy = hidden.copy(privacy = WidgetPrivacy.BUSY, encryptedCalendars = setOf(0L), revealMinutes = 1)

    @Before fun setUp() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(false)
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(true)
        // Keep the app's automatic write observer out of these controller-level tests.
        val reader = app.graph.widgetReader()
        reader.create("test password".toCharArray())
        event = reader.save(Event(title = "Private appointment", location = "Private clinic",
            start = today.atTime(9, 0), end = today.atTime(10, 0)))
        reader.lock()
        for ((id, providerClass) in listOf(agenda to AgendaWidget::class.java, month to MonthWidget::class.java)) {
            shadowOf(manager).addBoundWidget(id, AppWidgetProviderInfo().apply {
                provider = ComponentName(app, providerClass)
            })
            manager.updateAppWidgetOptions(id, Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 360)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 460)
            })
        }
    }

    @After fun tearDown() {
        widgets.remove(intArrayOf(agenda, month))
        app.graph.vault.destroy()
    }

    private fun configure(id: Int, config: WidgetConfig) =
        widgets.configure(id, config, if (config.hasEncryptedData) listOf(event) else null, widgets.revision)

    private fun reveal(id: Int) = widgets.reveal(id, widgets.config(id), listOf(event), widgets.revision) { true }

    // Read what the launcher actually received, including hidden TextViews and accessibility text.
    private fun rendered(id: Int): String {
        val root = shadowOf(manager).getViewFor(id) as ViewGroup
        return (sequenceOf(root) + root.descendants).joinToString("\n") {
            listOfNotNull(it.contentDescription, (it as? TextView)?.text).joinToString(" ")
        }
    }

    private fun assertRedacted(id: Int) {
        val view = rendered(id)
        assertFalse(view, event.title in view)
        assertFalse(view, event.location in view)
    }

    private fun assertRevealed(id: Int) {
        val view = rendered(id)
        assertTrue(view, event.title in view && event.location in view)
        assertTrue(view, "Hide encrypted details" in view)
    }

    private fun awaitWorker(controller: WidgetController = widgets) {
        val done = CountDownLatch(1)
        controller.enqueue { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    @Test fun privateEventsAreOptInReadLiveAndSurviveVaultDeletion() {
        val calendar = app.graph.privateCalendars
        val local = calendar.save(Event(calendarId = PRIVATE_CALENDAR_ID, title = "Class", location = "Room 4",
            start = today.atTime(11, 0), end = today.atTime(12, 0)))
        configure(agenda, hidden)
        assertFalse(local.title in rendered(agenda))
        val selected = hidden.copy(privateCalendars = setOf(local.calendarId))
        configure(agenda, selected)
        assertEquals(selected, widgets.config(agenda))
        assertTrue(local.title in rendered(agenda))
        assertTrue(local.location in rendered(agenda))
        assertFalse("Unlock" in rendered(agenda))
        assertFalse(folder.exists())
        assertFalse(app.graph.vault.isOpen)
        val host = shadowOf(manager).getViewFor(agenda)
        assertTrue(host.findViewById<ViewGroup>(R.id.widget_entry).performClick())
        val target = widgetTarget(shadowOf(app).nextStartedActivity)
        assertEquals(WidgetTarget(agenda, WidgetRoute.PRIVATE, today, local.id.toString()), target)
        calendar.save(local.copy(title = "Workshop"))
        widgets.update()
        assertTrue("Workshop" in rendered(agenda))
        assertFalse(local.title in rendered(agenda))
        configure(month, busy.copy(privateCalendars = null))
        assertTrue("Workshop" in rendered(month))
        assertTrue("Encrypted event" in rendered(month))
        val grid = shadowOf(manager).getViewFor(month).findViewById<ViewGroup>(R.id.widget_grid)
        val mixedDay = grid.descendants.single { it.id == R.id.widget_day && it.contentDescription.contains("Today") }
        assertTrue(mixedDay.performClick())
        assertEquals(WidgetRoute.DATE, widgetTarget(shadowOf(app).nextStartedActivity)?.route)
        app.graph.vault.destroy()
        widgets.forgetEncrypted()
        awaitWorker()
        assertEquals(selected, widgets.config(agenda))
        assertEquals(hidden.copy(privateCalendars = null), widgets.config(month))
        for (id in listOf(agenda, month)) {
            assertTrue("Workshop" in rendered(id))
            assertFalse("Encrypted event" in rendered(id))
        }
    }

    @Test fun holidayRowsOpenTheDateAndRespectCalendarAndWidgetSelectionsWithoutPermissions() {
        shadowOf(app).denyPermissions(*calendarPermissions)
        val day = LocalDate.of(2027, 12, 25)
        val store = WidgetStore(app, cache)
        store.move(agenda, day)
        store.move(month, day)
        val country = HolidayCalendar("US", "United States")
        val state = HolidayCalendar("US-NY", "New York")
        val prefs = app.graph.settings.load().copy(holidays = listOf(country, state))
        app.graph.settings.save(prefs)
        val all = hidden.copy(agendaDays = 1)
        configure(agenda, all)
        configure(month, hidden.copy(holidayCalendars = emptySet()))
        assertEquals(emptySet<String>(), widgets.config(month).holidayCalendars)
        assertFalse("Christmas Day" in rendered(month))
        // The two regions share this day. A duplicate row would force the scrollable list.
        val host = shadowOf(manager).getViewFor(agenda)
        assertEquals("Holiday", host.findViewById<TextView>(R.id.widget_start).text.toString())
        assertEquals("Christmas Day", host.findViewById<TextView>(R.id.widget_event_title).text.toString())
        assertFalse("Allow calendar access" in rendered(agenda))
        assertTrue(host.findViewById<ViewGroup>(R.id.widget_entry).performClick())
        assertEquals(WidgetTarget(agenda, WidgetRoute.DATE, day, ""), widgetTarget(shadowOf(app).nextStartedActivity))
        configure(month, hidden.copy(holidayCalendars = setOf(country.key)))
        assertEquals(setOf(country.key), widgets.config(month).holidayCalendars)
        assertTrue("Christmas Day" in rendered(month))
        app.graph.settings.save(prefs.copy(holidays = listOf(country.copy(visible = false), state)))
        widgets.update()
        assertFalse("Christmas Day" in rendered(month))
        assertTrue("Christmas Day" in rendered(agenda))
        assertFalse(app.graph.vault.isOpen)
    }

    @Test fun accountEventsRequireWidgetSelectionAndFollowTheAppSwitchOnRefresh() {
        val provider = CalendarFixture()
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
        shadowOf(app).grantPermissions(*calendarPermissions)
        try {
            val id = provider.accountCalendar("Office agenda")
            val item = Event(title = "Account meeting", start = today.atTime(9, 0), end = today.atTime(10, 0))
            val eventId = provider.accountEvent(id, item)
            configure(agenda, WidgetConfig())
            assertFalse(item.title in rendered(agenda))
            val accountOnly = hidden.copy(accountCalendars = setOf(id))
            configure(agenda, accountOnly)
            assertTrue(item.title in rendered(agenda))
            assertEquals(accountOnly, widgets.config(agenda))
            val stored = app.getSharedPreferences("widgets", android.content.Context.MODE_PRIVATE)
                .getString("widget:$agenda", "").orEmpty()
            assertFalse("Office agenda" in stored || item.title in stored)
            val host = shadowOf(manager).getViewFor(agenda)
            assertTrue(host.findViewById<ViewGroup>(R.id.widget_entry).performClick())
            assertEquals(WidgetTarget(agenda, WidgetRoute.SYSTEM, today, eventId.toString()),
                widgetTarget(shadowOf(app).nextStartedActivity))
            val prefs = app.graph.settings.load()
            app.graph.settings.save(prefs.copy(showAccountCalendars = false))
            widgets.update()
            assertFalse(item.title in rendered(agenda))
            app.graph.settings.save(prefs)
            widgets.update()
            assertTrue(item.title in rendered(agenda))
            app.graph.settings.save(prefs.copy(hiddenCalendars = setOf(id)))
            widgets.update()
            assertFalse(item.title in rendered(agenda))
        } finally {
            provider.db.close()
        }
    }

    @Test fun unreadablePrivacySettingsClearPublishedDetailsWithoutBlockingOtherWidgets() {
        configure(agenda, hidden.copy(privacy = WidgetPrivacy.FULL))
        configure(month, busy)
        assertTrue(event.title in rendered(agenda))
        app.getSharedPreferences("widgets", android.content.Context.MODE_PRIVATE).edit()
            .putString("widget:$agenda", """{"privacy":"INVALID","minutes":0}""").apply()
        widgets.update()
        assertRedacted(agenda)
        assertRedacted(month)
        assertTrue("Encrypted event" in rendered(month))
    }

    @Test fun perWidgetDisplaySettingsSurviveRefreshAndVaultDeletion() {
        val calendar = app.graph.privateCalendars
        val later = calendar.save(Event(calendarId = PRIVATE_CALENDAR_ID, title = "Later",
            start = today.plusDays(15).atTime(11, 0), end = today.plusDays(15).atTime(12, 0)))
        val selected = hidden.copy(privateCalendars = setOf(later.calendarId))
        configure(agenda, selected)
        assertFalse(later.title in rendered(agenda))
        val longer = selected.copy(agendaDays = AGENDA_MONTH, wrapTitles = true)
        configure(agenda, longer)
        assertTrue(later.title in rendered(agenda))
        configure(month, hidden)
        assertEquals(hidden, widgets.config(month))
        widgets.forgetEncrypted()
        awaitWorker()
        assertEquals(longer, widgets.config(agenda))
        assertTrue(later.title in rendered(agenda))
        configure(agenda, selected)
        widgets.command(agenda, WidgetCommand.NEXT)
        widgets.command(agenda, WidgetCommand.NEXT)
        assertTrue(later.title in rendered(agenda))
        widgets.command(agenda, WidgetCommand.TODAY)
        assertFalse(later.title in rendered(agenda))
    }

    @Test fun independentSetupAndDowngradeReplaceHostRowsAndRemoveCachedDetails() {
        configure(agenda, busy)
        configure(month, hidden.copy(privacy = WidgetPrivacy.FULL))
        assertEquals(WidgetKind.AGENDA, widgets.kind(agenda))
        assertEquals(WidgetKind.MONTH, widgets.kind(month))
        assertEquals(busy, widgets.config(agenda))
        assertRedacted(agenda)
        assertTrue("Encrypted event" in rendered(agenda))
        assertTrue(event.title in rendered(month))
        configure(month, hidden)
        assertRedacted(month)
        assertNull(cache.read(month, hidden.copy(privacy = WidgetPrivacy.FULL), projectionWindow(today)))
        assertEquals(busy, widgets.config(agenda))
        assertFalse(app.graph.vault.isOpen)
    }

    @Test fun updatingADifferentWidgetAlsoRedactsExpiredViewsWithoutEndingALongerReveal() {
        configure(agenda, busy)
        configure(month, hidden.copy(revealMinutes = 5))
        reveal(agenda)
        reveal(month)
        assertRevealed(agenda)
        assertRevealed(month)
        // Advance the monotonic cache clock before Android delivers the pending alarm.
        clockOffset = 61_000
        widgets.update(setOf(month))
        assertRedacted(agenda)
        assertTrue("Encrypted event" in rendered(agenda))
        assertRevealed(month)
        clockOffset = 301_000
        widgets.command(0, WidgetCommand.EXPIRE)
        assertRedacted(month)
        assertNull(cache.expiry(month))
    }

    @Test fun processRestartRedactsOldHostViewsEvenDuringAnUnrelatedRefresh() {
        configure(agenda, busy)
        configure(month, hidden)
        reveal(agenda)
        assertRevealed(agenda)
        val restored = WidgetController(app, app.graph, newCache())
        restored.update(setOf(month))
        assertRedacted(agenda)
        assertTrue("Encrypted event" in rendered(agenda))
    }

    @Test fun startupRecoveryClearsPublishedDetailsAndRestoresTheRedactedSchedule() {
        configure(agenda, busy)
        reveal(agenda)
        assertRevealed(agenda)
        val restored = WidgetController(app, app.graph, newCache())
        restored.recoverReveals()
        awaitWorker(restored)
        assertRedacted(agenda)
        restored.update()
        assertTrue("Encrypted event" in rendered(agenda))
    }

    @Test fun explicitHideRevokesViewsAndCancelsTheExpiryAlarm() {
        val scheduler = shadowOf(app.getSystemService(AlarmManager::class.java))
        fun expiries() = scheduler.scheduledAlarms.filter { it.getType() == AlarmManager.ELAPSED_REALTIME_WAKEUP }
        configure(agenda, busy)
        reveal(agenda)
        assertRevealed(agenda)
        assertEquals(cache.expiry(agenda), expiries().single().triggerAtMs)
        widgets.command(agenda, WidgetCommand.HIDE)
        assertNull(cache.expiry(agenda))
        assertRedacted(agenda)
        assertTrue("Encrypted event" in rendered(agenda))
        assertTrue(expiries().isEmpty())
    }

    @Test fun keyguardHostIsRedactedAndCannotRevealEncryptedEntries() {
        configure(agenda, busy)
        manager.updateAppWidgetOptions(agenda, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD)
        })
        widgets.update()
        assertRedacted(agenda)
        assertFalse("Encrypted event" in rendered(agenda))
        assertThrows(IllegalStateException::class.java) { reveal(agenda) }
        configure(agenda, hidden.copy(privacy = WidgetPrivacy.FULL))
        assertRedacted(agenda)
    }

    @Test fun screenOffRevokesAllRevealsAndPreventsLockedDeviceReveal() {
        for (id in listOf(agenda, month)) {
            configure(id, busy)
            reveal(id)
            assertRevealed(id)
        }
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(true)
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        shadowOf(Looper.getMainLooper()).idle()
        awaitWorker()
        for (id in listOf(agenda, month)) {
            assertNull(cache.expiry(id))
            assertRedacted(id)
            assertThrows(IllegalStateException::class.java) { reveal(id) }
        }
    }

    @Test fun rowTapResolvesOnlyAfterAuthenticationAndOnlyForTheOriginalSelection() {
        configure(agenda, busy)
        val host = shadowOf(manager).getViewFor(agenda)
        assertTrue(host.findViewById<ViewGroup>(R.id.widget_entry).performClick())
        val target = checkNotNull(widgetTarget(shadowOf(app).nextStartedActivity))
        assertEquals(WidgetRoute.ENCRYPTED, target.route)
        assertEquals(agenda, target.widgetId)
        assertNotEquals(event.id.toString(), target.key)
        assertNull(widgets.resolve(target))
        app.graph.vault.unlock("test password".toCharArray())
        assertEquals(event, widgets.resolve(target))
        configure(month, busy)
        assertNull(widgets.resolve(target.copy(widgetId = month)))
        configure(agenda, busy.copy(encryptedCalendars = setOf(22L)))
        assertNull(widgets.resolve(target))
        widgets.remove(intArrayOf(agenda))
        assertFalse(widgets.configured(agenda))
        assertTrue(widgets.configured(month))
        assertNull(widgets.resolve(target))
        widgets.remove(intArrayOf(month))
        assertFalse(widgets.installed())
        assertFalse(folder.exists())
        assertNull(keys.aes)
        assertNull(keys.mac)
    }

    @Test fun deletingVaultClearsAllPublishedDataAndRejectsStaleAuthenticatedResults() {
        configure(agenda, busy)
        configure(month, hidden.copy(privacy = WidgetPrivacy.FULL))
        reveal(agenda)
        val revision = widgets.revision
        app.graph.vault.destroy()
        widgets.forgetEncrypted()
        awaitWorker()
        for (id in listOf(agenda, month)) {
            assertRedacted(id)
            assertEquals(hidden, widgets.config(id))
            assertNull(cache.expiry(id))
        }
        assertFalse(folder.exists())
        assertNull(keys.aes)
        assertNull(keys.mac)
        assertThrows(IllegalStateException::class.java) { widgets.configure(agenda, busy, listOf(event), revision) }
    }

    private class SoftwareKeys : WidgetKeys {
        var aes: SecretKey? = null
        var mac: SecretKey? = null
        override fun encryption(create: Boolean): SecretKey? {
            if (aes == null && create) aes = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            return aes
        }
        override fun handles(create: Boolean): SecretKey? {
            if (mac == null && create) mac = KeyGenerator.getInstance("HmacSHA256").generateKey()
            return mac
        }
        override fun destroy() {
            aes = null
            mac = null
        }
    }
}
