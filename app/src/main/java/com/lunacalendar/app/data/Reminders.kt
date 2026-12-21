package com.lunacalendar.app.data

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.provider.CalendarContract
import android.provider.CalendarContract.CalendarAlerts
import androidx.core.net.toUri
import com.lunacalendar.app.*
import com.lunacalendar.app.model.holidayId
import com.lunacalendar.app.model.includes
import com.lunacalendar.app.model.reminderKey
import com.lunacalendar.core.Event
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.PosixFilePermissions
import kotlin.concurrent.thread

private const val ALARM_LIMIT = 16_384 // At most 128 KiB of anonymous trigger times.
private const val FIRE = "com.lunacalendar.app.ENCRYPTED_REMINDER"
private const val CHANNEL = "reminders"

internal fun AlarmManager.scheduleReminder(time: Long, token: PendingIntent) {
    if (Build.VERSION.SDK_INT < 31 || canScheduleExactAlarms()) {
        try {
            setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, token)
            return
        } catch (_: SecurityException) {
            // Exact alarm permission may change between the check and the binder call.
        }
    }
    setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, token)
}

class ReminderScheduler(private val context: Context) {
    private val manager = context.getSystemService(AlarmManager::class.java)
    private val file by lazy {
        context.createDeviceProtectedStorageContext().noBackupFilesDir.resolve("reminders")
    }

    // Direct boot and the vault use separate scheduler instances in the same process.
    // Serialize snapshot acquisition with installation so an older refresh cannot undo an edit.
    fun replace(plan: (limit: Int) -> List<Long>?): Boolean = synchronized(lock) {
        val times = plan(ALARM_LIMIT) ?: return false
        try {
            val bytes = ByteBuffer.allocate(times.size * Long.SIZE_BYTES)
            for (time in times) bytes.putLong(time)
            write(bytes.array(), 0)
            schedule(times.firstOrNull())
            true
        } catch (_: Exception) {
            // A failed installation must not turn a committed vault edit into a retryable write.
            false
        }
    }

    // Only a sorted sequence of UTC milliseconds is available before device unlock.
    // Consume overdue alarms together, including when both boot broadcasts arrive.
    internal fun restore(now: Long = System.currentTimeMillis()): Unit = synchronized(lock) {
        if (!file.exists()) return
        val size = file.length()
        if (size > ALARM_LIMIT * Long.SIZE_BYTES || size % Long.SIZE_BYTES != 0L) return
        val times = ByteBuffer.wrap(file.readBytes())
        var previous = 0L
        var next: Long? = null
        var consumed = 0
        while (times.hasRemaining()) {
            val time = times.long
            if (time <= previous) return
            if (time <= now) consumed = times.position()
            else if (next == null) next = time
            previous = time
        }
        if (consumed != 0) write(times.array(), consumed)
        schedule(next)
        if (consumed != 0 && times.getLong(consumed - Long.SIZE_BYTES) >= now - 86_400_000L) {
            context.notifyReminder("Encrypted event", null)
        }
    }

    internal fun clear() = synchronized(lock) {
        try {
            Files.deleteIfExists(file.toPath())
            Files.deleteIfExists(file.toPath().resolveSibling("reminders.new"))
        } finally {
            schedule(null)
            context.getSystemService(NotificationManager::class.java).cancel("encrypted", 1)
        }
    }

    private fun write(bytes: ByteArray, offset: Int) {
        val staging = file.toPath().resolveSibling("reminders.new")
        Files.deleteIfExists(staging)
        val permissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        Files.createFile(staging, permissions)
        try {
            staging.toFile().outputStream().use {
                it.write(bytes, offset, bytes.size - offset)
                it.fd.sync()
            }
            Files.move(staging, file.toPath(), ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(staging)
        }
    }

    private fun schedule(time: Long?) {
        val intent = Intent(context, EncryptedReminderReceiver::class.java).setAction(FIRE)
        val flags = if (time == null) PendingIntent.FLAG_NO_CREATE else PendingIntent.FLAG_UPDATE_CURRENT
        val token = PendingIntent.getBroadcast(context, 0, intent, flags or PendingIntent.FLAG_IMMUTABLE) ?: return
        if (time != null) manager.scheduleReminder(time, token)
        else {
            manager.cancel(token)
            token.cancel()
        }
    }

    private companion object {
        val lock = Any()
    }
}

class EncryptedReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            FIRE, Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> Unit
            else -> return
        }
        val result = goAsync()
        thread(name = "encrypted-reminders") {
            try {
                // Do not initialize the app graph or touch credential-protected files at direct boot.
                ReminderScheduler(context.applicationContext).restore()
            } catch (_: Exception) {
                // The next boot or vault refresh can rebuild an unavailable alarm.
            } finally {
                result.finish()
            }
        }
    }
}

class SharedReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != CalendarContract.ACTION_EVENT_REMINDER || !context.canUseCalendar()) return
        val time = intent.getLongExtra(CalendarAlerts.ALARM_TIME, -1L)
        if (time !in (System.currentTimeMillis() - 86400000)..System.currentTimeMillis()) return
        val result = goAsync()
        thread(name = "shared-reminder") {
            try {
                val graph = (context.applicationContext as LunaApplication).graph
                val alerts = context.contentResolver.query(
                    CalendarAlerts.CONTENT_URI, arrayOf(CalendarAlerts.EVENT_ID, CalendarAlerts.BEGIN),
                    "${CalendarAlerts.ALARM_TIME} = ? AND ${CalendarAlerts.STATE} != ?",
                    arrayOf(time.toString(), CalendarAlerts.STATE_DISMISSED.toString()), null
                )?.use { cursor ->
                    buildMap {
                        while (cursor.moveToNext()) {
                            put(cursor.getLong(0), if (cursor.isNull(1)) null else cursor.getLong(1))
                        }
                    }
                }.orEmpty()
                val preferences = graph.settings.load()
                for ((id, begin) in alerts) {
                    val event = graph.system.event(id) ?: continue
                    if (!preferences.includes(event) || event.reminderKey in preferences.extraReminders) continue
                    context.notifyReminder(event.title.ifBlank { "Event" }, id, begin)
                }
            } catch (_: Exception) {
                // Permission or provider access can disappear after broadcast delivery.
            } finally {
                result.finish()
            }
        }
    }
}

internal fun reminderTag(id: Long?, isPrivate: Boolean) =
    if (isPrivate) "private:$id" else id?.toString() ?: "encrypted"

// Holiday occurrences share the same placeholder event ID. Use their actual identity for
// alert replacement, including days with several differently named celebrations.
internal fun Event.holidayReminderTag() = with(holidayId) { "holiday:$country:$day:$title" }

internal fun Context.notifyHolidayReminder(event: Event) {
    val launch = Intent(this, MainActivity::class.java).apply {
        action = OPEN_HOLIDAY
        data = "lunacalendar://holiday/${event.firstDay}".toUri()
    }
    postReminder(event.title, event.holidayReminderTag(), launch)
}

internal fun Context.notifyReminder(title: String, eventId: Long?, begin: Long? = null, isPrivate: Boolean = false) {
    val launch = Intent(this, MainActivity::class.java).apply {
        if (eventId != null) {
            action = if (isPrivate) OPEN_PRIVATE else Intent.ACTION_VIEW
            data = if (isPrivate) "lunacalendar://private-event/$eventId".toUri()
                else ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            // Always replace a prior occurrence on the same notification, even
            // when an alert has no start time and the editor should use its default.
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin ?: Long.MIN_VALUE)
        } else action = OPEN_ENCRYPTED
    }
    postReminder(title, reminderTag(eventId, isPrivate), launch)
}

private fun Context.postReminder(title: String, tag: String, launch: Intent) {
    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED) return
    val notifications = getSystemService(NotificationManager::class.java)
    notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH))
    val notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_reminder).setContentTitle(title)
        .setCategory(Notification.CATEGORY_REMINDER).setVisibility(Notification.VISIBILITY_PRIVATE)
        .setAutoCancel(true).setContentIntent(PendingIntent.getActivity(this, 0, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        .build()
    notifications.notify(tag, 1, notification)
}
