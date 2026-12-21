package com.lunacalendar.app.data

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.MainActivity
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.model.HolidayCalendar
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.holidayDateKey
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import com.lunacalendar.core.PRIVATE_CALENDAR_ID
import java.time.LocalDate
import java.time.ZoneId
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LunaApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
class HolidayReminderTest {
    private val app get() = RuntimeEnvironment.getApplication() as LunaApplication
    private val graph get() = app.graph
    private val alarms get() = app.getSystemService(AlarmManager::class.java)
    private val pending get() = shadowOf(alarms).scheduledAlarms.map { it.triggerAtMs }.sorted()
    private val notifications get() = app.getSystemService(NotificationManager::class.java)
    private val alerts get() = shadowOf(notifications).allNotifications
    private val clock get() = app.getSharedPreferences("calendar-alarm", Context.MODE_PRIVATE)
    private val previous = TimeZone.getDefault()
    private val zone = ZoneId.of("America/New_York")
    private val eve = LocalDate.of(2027, 12, 24)
    private val us = HolidayCalendar("US", "United States", reminders = listOf(-540))
    private val observed = "Christmas Day (observed)"

    private fun at(hour: Int, day: LocalDate = eve) = day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun refresh(now: Long) = CalendarAlarmScheduler(app, graph) { now }.refresh()

    @Before fun setup() {
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        shadowOf(app).denyPermissions(*calendarPermissions)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun restore() { TimeZone.setDefault(previous) }

    @Test fun calendarAndTypeRemindersSurviveRestartAndOpenTheDateWithoutProviderAccess() {
        val country = us.copy(categories = setOf("public", "unofficial"))
        val region = us.copy(key = "US-NY", name = "New York", reminders = emptyList(),
            categoryReminders = mapOf("public" to listOf(-540, -600)))
        graph.settings.save(Preferences(holidays = listOf(country, region)))
        refresh(at(8))
        assertEquals(listOf(at(9)), pending)
        // Simulate a restart after the first trigger. Overlapping regions and duplicate
        // offsets should not duplicate a holiday or suppress a different one on the day.
        alarms.cancelAll()
        refresh(at(9) + 60_000)
        assertEquals(listOf(at(10)), pending)
        assertEquals(2, alerts.size)
        assertEquals(setOf("Christmas Eve", observed), alerts.map { it.extras.getString(Notification.EXTRA_TITLE) }.toSet())
        for (alert in alerts) {
            assertEquals(Notification.VISIBILITY_PRIVATE, alert.visibility)
            val launch = shadowOf(alert.contentIntent).savedIntent
            assertEquals(OPEN_HOLIDAY, launch.action)
            assertEquals(MainActivity::class.java.name, launch.component?.className)
            assertEquals(CalendarRequest.Date(eve), parseCalendarRequest(launch, ZoneId.of("Pacific/Kiritimati")))
        }
        notifications.cancelAll()
        refresh(at(9) + 120_000)
        assertTrue(alerts.isEmpty())
        refresh(at(10))
        assertEquals(observed, alerts.single().extras.getString(Notification.EXTRA_TITLE))
        assertFalse(graph.vault.isOpen)
    }

    @Test fun calendarAndDateVisibilityRescheduleOnlyHolidayAlarms() {
        val privateStart = eve.atTime(11, 0)
        graph.privateCalendars.save(Event(calendarId = PRIVATE_CALENDAR_ID, title = "Private appointment",
            start = privateStart, end = privateStart.plusHours(1), zoneId = zone.id, reminders = listOf(0)))
        fun apply(calendar: HolidayCalendar) {
            graph.settings.save(Preferences(holidays = listOf(calendar)))
            refresh(at(8))
        }
        apply(us)
        assertEquals(listOf(at(9), at(11)), pending)
        apply(us.copy(hiddenDates = setOf(holidayDateKey(eve, observed))))
        assertEquals(listOf(at(11), at(9, eve.plusDays(1))), pending)
        apply(us.copy(hiddenTitles = setOf(observed)))
        assertEquals(listOf(at(11), at(9, eve.plusDays(1))), pending)
        apply(us.copy(visible = false))
        assertEquals(listOf(at(11)), pending)
        assertFalse(clock.contains("holidayScheduledAt"))
        apply(us.copy(reminders = emptyList()))
        assertEquals(listOf(at(11)), pending)
    }

    @Test fun individualReminderWorksWithoutGroupRulesAndUsesTheLocalClockOnDaylightSavingDates() {
        val christmas = eve.plusDays(1)
        val spring = LocalDate.of(2027, 3, 14)
        val days = (christmas.toEpochDay() - spring.toEpochDay()).toInt()
        val window = DateWindow(christmas, christmas.plusDays(1))
        graph.settings.save(Preferences(holidays = listOf(us.copy(reminders = emptyList()))))
        val original = graph.holidayEvents(window).single()
        graph.holidayDetails.save(original, original.copy(location = "Home", notes = "Surprise party",
            reminders = listOf(days * 1440 - 540), holidayDefaults = original.reminders))
        refresh(at(8, spring))
        assertEquals(listOf(at(9, spring)), pending)
        refresh(at(9, spring))
        val notice = alerts.single()
        assertEquals("Christmas Day", notice.extras.getString(Notification.EXTRA_TITLE))
        assertNull(notice.extras.getString(Notification.EXTRA_TEXT))
        val launch = shadowOf(notice.contentIntent).savedIntent
        assertEquals(CalendarRequest.Date(christmas), parseCalendarRequest(launch))
        assertNull(launch.extras)
        // A deliberate empty override mutes even newly enabled group defaults.
        val custom = graph.holidayEvents(window).single()
        graph.holidayDetails.save(custom, custom.copy(reminders = emptyList()))
        graph.settings.save(Preferences(holidays = listOf(us)))
        refresh(at(8, christmas))
        assertFalse(at(9, christmas) in pending)
        val muted = graph.holidayEvents(window).single()
        graph.holidayDetails.save(muted, muted.copy(reminders = muted.holidayDefaults.orEmpty(), holidayDefaults = null))
        refresh(at(8, christmas))
        assertEquals(listOf(at(9, christmas)), pending)
    }

    @Test fun yearLongLeadSurvivesDeniedNotificationPermission() {
        val christmas = eve.plusDays(1)
        val prior = christmas.minusDays(365)
        val options = us.copy(reminders = listOf(365 * 1440 - 540, 365 * 1440 - 600))
        graph.settings.save(Preferences(holidays = listOf(options)))
        refresh(at(8, prior))
        assertEquals(listOf(at(9, prior)), pending)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        refresh(at(9, prior))
        assertTrue(alerts.isEmpty())
        assertEquals(listOf(at(10, prior)), pending)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        refresh(at(10, prior))
        val launch = shadowOf(alerts.single().contentIntent).savedIntent
        assertEquals(CalendarRequest.Date(christmas), parseCalendarRequest(launch))
        for (uri in listOf("lunacalendar://private-event/1", "lunacalendar://holiday/1",
            "lunacalendar://holiday/2050-02-30", "content://holiday/2027-12-25")) {
            assertNull(parseCalendarRequest(Intent(OPEN_HOLIDAY, Uri.parse(uri))))
        }
    }
}
