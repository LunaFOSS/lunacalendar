package com.lunacalendar.app.data

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.os.Looper
import android.provider.CalendarContract
import androidx.lifecycle.ViewModelStore
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.MainActivity
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.reminderKey
import com.lunacalendar.app.model.withRule
import com.lunacalendar.app.storage.CalendarFixture
import com.lunacalendar.app.ui.CalendarViewModel
import com.lunacalendar.core.Event
import com.lunacalendar.core.PRIVATE_CALENDAR_ID
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.atSeriesDate
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.TimeZone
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
@Config(sdk = [35], application = LunaApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PrivateReminderTest {
    private val app get() = RuntimeEnvironment.getApplication() as LunaApplication
    private val graph get() = app.graph
    private val store get() = graph.privateCalendars
    private val manager get() = app.getSystemService(AlarmManager::class.java)
    private val scheduled get() = shadowOf(manager).scheduledAlarms.map { it.triggerAtMs }.sorted()
    private val notifications get() = app.getSystemService(NotificationManager::class.java)
    private val alerts get() = shadowOf(notifications).allNotifications
    private val clock get() = app.getSharedPreferences("calendar-alarm", Context.MODE_PRIVATE)
    private val begin = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.MINUTES)
    private val start = LocalDateTime.ofInstant(begin, ZoneOffset.UTC)
    private val event = Event(calendarId = PRIVATE_CALENDAR_ID, title = "Lab", zoneId = "UTC",
        start = start, end = start.plusHours(1), reminders = listOf(65, 0))
    private fun before(minutes: Long) = begin.minusSeconds(minutes * 60).toEpochMilli()

    @Before fun permissions() {
        shadowOf(app).denyPermissions(*calendarPermissions)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun close() = store.close()

    @Test fun matchingIdsUseSeparateAlarmsAndLaunchTheCorrectPrivateOccurrenceWithoutCalendarPermission() {
        val provider = CalendarFixture()
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
        val models = ViewModelStore()
        val previous = TimeZone.getDefault()
        try {
            // Keep the provider's local wall time unambiguous on the day clocks turn back.
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            shadowOf(app).grantPermissions(*calendarPermissions)
            val system = graph.system.save(event.copy(calendarId = graph.system.ensureCalendar(),
                title = "Class", reminders = emptyList()))
            provider.instance(system.id, before(0), before(-60))
            val series = store.save(event.copy(start = start.minusDays(2), end = start.minusDays(2).plusHours(1),
                repeat = Repeat.DAILY))
            assertEquals(system.id, series.id)
            graph.settings.save(Preferences(extraReminders = mapOf(system.reminderKey to listOf(65, 10))))
            clock.edit().putLong("privateScheduledAt", before(65)).putLong("scheduledAt", before(65)).apply()
            graph.calendarAlarms.refresh()
            assertEquals(listOf(before(10), before(0)), scheduled)
            val byTitle = alerts.associateBy { it.extras.getString(Notification.EXTRA_TITLE) }
            assertEquals(setOf("Class", "Lab"), byTitle.keys)
            val shared = shadowOf(byTitle.getValue("Class").contentIntent).savedIntent
            val local = shadowOf(byTitle.getValue("Lab").contentIntent).savedIntent
            assertEquals(Intent.ACTION_VIEW, shared.action)
            assertEquals(CalendarRequest.Open(system.id, before(0)), parseCalendarRequest(shared))
            assertEquals(MainActivity::class.java.name, local.component?.className)
            assertEquals(OPEN_PRIVATE, local.action)
            assertEquals("lunacalendar://private-event/${series.id}", local.dataString)
            val request = checkNotNull(parseCalendarRequest(local))
            assertEquals(CalendarRequest.Open(series.id, before(0), isPrivate = true), request)

            shadowOf(app).denyPermissions(*calendarPermissions)
            graph.calendarAlarms.refresh()
            assertEquals(listOf(before(0)), scheduled)
            val model = CalendarViewModel(app)
            models.put("calendar", model)
            model.handle(request)
            val main = shadowOf(Looper.getMainLooper())
            for (attempt in 1..1000) {
                main.idle()
                if (model.state.value.editor != null) break
                Thread.sleep(5)
            }
            val state = model.state.value
            assertNull(state.prompt)
            assertFalse(state.calendarAccess || state.unlocked)
            assertEquals(series, state.editor?.series)
            assertEquals(series.atSeriesDate(start.toLocalDate()), state.editor?.original)
        } finally {
            TimeZone.setDefault(previous)
            models.clear()
            provider.db.close()
        }
    }

    @Test fun refreshAfterRestartCoalescesMissedAlertsOnceDropsOldOnesAndCancelsAfterDeletion() {
        val saved = store.save(event.copy(reminders = listOf(70, 65, 0)))
        val old = store.save(event.copy(title = "Old", start = start.minusDays(2), reminders = listOf(0)))
        clock.edit().putLong("privateScheduledAt", before(3 * 1440)).apply()
        CalendarAlarmScheduler(app, graph).refresh()
        val alert = alerts.single()
        assertEquals(saved.title, alert.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(Notification.VISIBILITY_PRIVATE, alert.visibility)
        assertEquals(listOf(before(0)), scheduled)
        manager.cancelAll()
        notifications.cancelAll()
        CalendarAlarmScheduler(app, graph).refresh()
        assertTrue(alerts.isEmpty())
        assertEquals(listOf(before(0)), scheduled)
        store.delete(old.id, old)
        store.delete(saved.id, saved)
        graph.calendarAlarms.refresh()
        assertTrue(scheduled.isEmpty())
        assertFalse(clock.contains("privateScheduledAt"))
    }

    @Test fun notificationDenialSuppressesTitlesAndKeepsTheNextAlarm() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        store.save(event)
        clock.edit().putLong("privateScheduledAt", before(65)).apply()
        graph.calendarAlarms.refresh()
        assertTrue(alerts.isEmpty())
        assertEquals(listOf(before(0)), scheduled)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        graph.calendarAlarms.refresh()
        assertTrue(alerts.isEmpty())
    }

    @Test fun hiddenCalendarsAndCategoriesCancelAlarmsWhileAnotherVisibleCategoryKeepsThem() {
        val saved = store.save(event.copy(categories = listOf("School"), reminders = listOf(5)))
        val preferences = Preferences().withRule(saved.calendarId,
            CalendarRule(timedReminders = listOf(30), hiddenCategories = setOf("School")))
        graph.settings.save(preferences)
        graph.calendarAlarms.refresh()
        assertTrue(scheduled.isEmpty())
        val shown = store.save(saved.copy(categories = listOf("School", "Study")), saved)
        graph.calendarAlarms.refresh()
        assertEquals(listOf(before(5)), scheduled)
        graph.settings.save(preferences.copy(hiddenCalendars = setOf(saved.calendarId)))
        graph.calendarAlarms.refresh()
        assertTrue(scheduled.isEmpty())
        graph.settings.save(preferences)
        graph.calendarAlarms.refresh()
        assertEquals(listOf(before(5)), scheduled)
        store.save(shown.copy(reminders = emptyList()), shown)
        graph.calendarAlarms.refresh()
        assertTrue(scheduled.isEmpty())
    }

    @Test fun timedRemindersUseTheSeriesZoneDuringFallBackAndAllDayRemindersUseDeviceWallTime() {
        val zone = ZoneId.of("America/New_York")
        val repeatedHour = LocalDateTime.of(2026, 11, 1, 6, 30)
        val timed = event.copy(id = 1, start = repeatedHour, end = repeatedHour.plusHours(1), reminders = listOf(15))
        val midnight = repeatedHour.toLocalDate().atStartOfDay()
        val day = event.copy(id = 2, start = midnight, end = midnight.plusDays(1), allDay = true, reminders = listOf(-540))
        val first = Instant.parse("2026-11-01T06:15:00Z").toEpochMilli()
        val next = Instant.parse("2026-11-01T14:00:00Z").toEpochMilli()
        val plan = planCalendarAlarms(listOf(timed, day), Preferences(), first, zone, first)
        assertEquals(CalendarAlarms(listOf(timed), next), plan)
    }
}
