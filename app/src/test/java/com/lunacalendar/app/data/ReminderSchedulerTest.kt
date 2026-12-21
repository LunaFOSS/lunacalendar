package com.lunacalendar.app.data

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.os.UserManager
import android.provider.CalendarContract
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.reminderKey
import com.lunacalendar.app.model.withRule
import com.lunacalendar.app.storage.CalendarFixture
import com.lunacalendar.core.Event
import com.lunacalendar.core.vault.EventVault
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReminderSchedulerTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val queue get() = app.createDeviceProtectedStorageContext().noBackupFilesDir.resolve("reminders")

    @Test fun updatesReplaceQueueAndDeletionRemovesAlarmsEvenAfterRestart() {
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        val scheduler = ReminderScheduler(app)
        val vault = EventVault(app.noBackupFilesDir.resolve("reminders.luna"))
        vault.create("test password".toCharArray())
        val start = LocalDateTime.now().plusDays(1)
        val event = Event(title = "Private", start = start, end = start.plusHours(1),
            location = "Private place", reminders = listOf(15, 30))
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertTrue(scheduler.replace { vault.commitAndPlanReminders(event, false, it) })
        val first = start.atZone(ZoneId.systemDefault()).minusMinutes(30).toInstant().toEpochMilli()
        assertEquals(first, alarms.scheduledAlarms.single().triggerAtMs)
        val bytes = ByteBuffer.allocate(16).putLong(first).putLong(first + 15 * 60_000L).array()
        assertArrayEquals(bytes, queue.readBytes())
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(queue.toPath())))
        val saved = vault.events().single()
        assertThrows(IllegalArgumentException::class.java) {
            scheduler.replace { vault.commitAndPlanReminders(saved.copy(id = 99), true, it) }
        }
        assertEquals(first, alarms.scheduledAlarms.single().triggerAtMs)
        assertArrayEquals(bytes, queue.readBytes())
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val edited = saved.copy(reminders = listOf(5))
        assertTrue(scheduler.replace { limit ->
            vault.commitAndPlanReminders(edited, false, limit).also { vault.lock() }
        })
        assertFalse(vault.isOpen)
        val alarm = alarms.scheduledAlarms.single()
        assertEquals(start.atZone(ZoneId.systemDefault()).minusMinutes(5).toInstant().toEpochMilli(), alarm.triggerAtMs)
        @Suppress("DEPRECATION")
        val intent = shadowOf(alarm.operation).savedIntent
        assertNull(intent.data)
        assertTrue(intent.extras?.isEmpty != false)
        vault.unlock("test password".toCharArray())
        assertTrue(scheduler.replace { limit ->
            vault.commitAndPlanReminders(edited, true, limit).also { vault.lock() }
        })
        assertFalse(vault.isOpen)
        assertEquals(0L, queue.length())
        ReminderScheduler(app).restore()
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test fun directBootRearmsAndAdvancesAll25OpaqueTimesWithoutUnlockOrDuplicateAlerts() {
        val intent = Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED).setPackage(app.packageName)
        val flags = PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DIRECT_BOOT_AWARE.toLong())
        val receivers = app.packageManager.queryBroadcastReceivers(intent, flags)
        val receiver = receivers.single { it.activityInfo.name == EncryptedReminderReceiver::class.java.name }
        assertTrue(receiver.activityInfo.directBootAware)
        assertFalse(receiver.activityInfo.exported)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notifications = app.getSystemService(NotificationManager::class.java)
        val manager = app.getSystemService(AlarmManager::class.java)
        val alarms = shadowOf(manager)
        val vault = EventVault(app.noBackupFilesDir.resolve("reboot.luna"))
        vault.create("password".toCharArray())
        val start = LocalDateTime.now().plusDays(2)
        val event = Event(title = "Secret", start = start, end = start.plusHours(1),
            reminders = (0..24).toList(), notes = "Hidden")
        assertTrue(ReminderScheduler(app).replace { vault.commitAndPlanReminders(event, false, it) })
        vault.lock()
        val last = start.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val times = (24 downTo 0).map { last - it * 60_000L }
        val bytes = ByteBuffer.allocate(25 * Long.SIZE_BYTES)
        times.forEach { bytes.putLong(it) }
        assertArrayEquals(bytes.array(), queue.readBytes())
        manager.cancelAll()
        assertTrue(alarms.scheduledAlarms.isEmpty())

        val user = shadowOf(app.getSystemService(UserManager::class.java))
        user.setUserUnlocked(false)
        try {
            ReminderScheduler(app).restore()
            for (time in times) {
                assertEquals(time, alarms.scheduledAlarms.single().triggerAtMs)
                ReminderScheduler(app).restore(time)
                val note = shadowOf(notifications).allNotifications.single()
                assertEquals("Encrypted event", note.extras.getString(Notification.EXTRA_TITLE))
                assertNull(note.extras.getString(Notification.EXTRA_TEXT))
                notifications.cancelAll()
                ReminderScheduler(app).restore(time)
                assertTrue(shadowOf(notifications).allNotifications.isEmpty())
            }
            assertTrue(alarms.scheduledAlarms.isEmpty())
            assertEquals(0L, queue.length())
            assertFalse(vault.isOpen)
        } finally {
            user.setUserUnlocked(true)
        }
    }

    @Test fun aDelayedBootCoalescesRecentTimesAndDropsStaleOnes() {
        val now = System.currentTimeMillis()
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val scheduler = ReminderScheduler(app)
        assertTrue(scheduler.replace { listOf(now, now + 120_000_000L, now + 120_060_000L, now + 180_000_000L) })
        scheduler.restore(now + 100_000_000L)
        assertTrue(notifications.allNotifications.isEmpty())
        scheduler.restore(now + 123_000_000L)
        assertEquals(1, notifications.allNotifications.size)
        assertEquals(now + 180_000_000L, alarms.scheduledAlarms.single().triggerAtMs)
        assertArrayEquals(ByteBuffer.allocate(8).putLong(now + 180_000_000L).array(), queue.readBytes())
    }

    @Test fun fallbackAlarmsSurviveRestartWithoutProviderAlarmRowsOrCalendarRules() {
        val graph = (app as LunaApplication).graph
        val fixture = CalendarFixture()
        fixture.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, fixture)
        shadowOf(app).grantPermissions(*calendarPermissions)
        val manager = app.getSystemService(AlarmManager::class.java)
        val alarms = shadowOf(manager)
        val jobs = app.getSystemService(JobScheduler::class.java)
        try {
            val id = graph.system.ensureCalendar()
            val start = Instant.now().plusSeconds(365 * 86_400L + 7200L).atZone(ZoneId.systemDefault())
                .withSecond(0).withNano(0)
            val event = graph.system.save(Event(calendarId = id, title = "Deadline",
                start = start.toLocalDateTime(), end = start.plusHours(1).toLocalDateTime()))
            fixture.instance(event.id, start.toInstant().toEpochMilli(), start.plusHours(1).toInstant().toEpochMilli())
            val reminders = (0..23).toList() + 365 * 1440
            graph.settings.save(Preferences(extraReminders = mapOf(event.reminderKey to reminders)))
            graph.calendarAlarms.refresh()
            val first = start.toInstant().minusSeconds(365 * 86_400L).toEpochMilli()
            assertEquals(first, alarms.scheduledAlarms.single().triggerAtMs)
            assertEquals(CalendarContract.CONTENT_URI, jobs.allPendingJobs.single().triggerContentUris!!.single().uri)
            manager.cancelAll()
            CalendarAlarmScheduler(app, graph).refresh()
            assertEquals(first, alarms.scheduledAlarms.single().triggerAtMs)
            assertTrue(checkNotNull(graph.system.event(event.id)).reminders.isEmpty())
            graph.settings.save(Preferences().withRule(id, CalendarRule(timedReminders = listOf(10))))
            graph.calendarAlarms.refresh()
            assertTrue(alarms.scheduledAlarms.isEmpty())
            assertTrue(jobs.allPendingJobs.isEmpty())
        } finally {
            fixture.db.close()
        }
    }

    @Test fun changingCalendarDefaultsLeavesSavedProviderAndLocalRemindersUnchanged() {
        val graph = (app as LunaApplication).graph
        val fixture = CalendarFixture()
        fixture.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, fixture)
        shadowOf(app).grantPermissions(*calendarPermissions)
        try {
            val id = graph.system.ensureCalendar()
            val zone = ZoneId.systemDefault()
            val start = java.time.ZonedDateTime.now(zone).plusHours(3).withSecond(0).withNano(0)
            val draft = Event(calendarId = id, title = "Practice",
                start = start.toLocalDateTime(), end = start.plusHours(1).toLocalDateTime())
            val native = graph.system.save(draft.copy(reminders = listOf(15)))
            val local = graph.system.save(draft)
            for (event in listOf(native, local)) {
                fixture.instance(event.id, start.toInstant().toEpochMilli(), start.plusHours(1).toInstant().toEpochMilli())
            }
            val preferences = Preferences(extraReminders = mapOf(local.reminderKey to listOf(45, 60)))
                .withRule(id, CalendarRule(timedReminders = listOf(10)))
            val request = CalendarState(calendarAccess = true, date = start.toLocalDate(), preferences = preferences)
            val listing = runBlocking { graph.readSchedule(request) }
            assertNull(listing.failure)
            val reminders = listing.days.getValue(request.date).associate { it.id to it.reminders }
            assertEquals(mapOf(native.id to listOf(15), local.id to listOf(45, 60)), reminders)
        } finally {
            fixture.db.close()
        }
    }

    @Test fun sharedReminderOpensTheCurrentInstanceEvenWhenThePendingIntentIsReused() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        for (begin in listOf(123_000L, 456_000L, null)) {
            app.notifyReminder("Class", 42L, begin)
            val launch = shadowOf(notifications.allNotifications.single().contentIntent).savedIntent
            assertEquals(CalendarRequest.Open(42L, begin), parseCalendarRequest(launch))
        }
    }

    @Test fun lockedReminderRequiresPermissionAndContainsNoEventData() {
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        val scheduler = ReminderScheduler(app)
        val first = System.currentTimeMillis() + 60_000
        val second = first + 60_000
        assertTrue(scheduler.replace { listOf(first, second) })
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        scheduler.restore(first)
        assertTrue(notifications.allNotifications.isEmpty())
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        scheduler.restore(second)
        val note = notifications.allNotifications.single()
        assertEquals("Encrypted event", note.extras.getString(Notification.EXTRA_TITLE))
        assertNull(note.extras.getString(Notification.EXTRA_TEXT))
        val launch = shadowOf(note.contentIntent).savedIntent
        assertEquals(CalendarRequest.Unlock, parseCalendarRequest(launch))
        assertFalse(launch.hasExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME))
    }
}
