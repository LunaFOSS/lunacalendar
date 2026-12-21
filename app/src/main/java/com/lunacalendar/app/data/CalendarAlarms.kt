package com.lunacalendar.app.data

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import androidx.core.content.edit
import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.canUseCalendar
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.distinctHolidays
import com.lunacalendar.app.model.includes
import com.lunacalendar.app.model.reminderKey
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import com.lunacalendar.core.reminderInstants
import com.lunacalendar.core.occurrences
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.concurrent.thread
import kotlinx.coroutines.*

private const val NOTIFY = "com.lunacalendar.app.CALENDAR_REMINDERS"
private const val CHANGE_JOB = 1

private enum class ReminderSource(val request: Int, val key: String) {
    SYSTEM(0, "scheduledAt"), PRIVATE(1, "privateScheduledAt"), HOLIDAY(2, "holidayScheduledAt")
}

private const val DAY = 86_400_000L
private const val LOOKAHEAD = 2 * DAY

internal data class CalendarAlarms(val due: List<Event>, val next: Long?)

// A fallback offset can belong to a timed or an all-day event. Cover both possible
// start dates across DST without loading an entire year of instances for long leads.
internal fun reminderWindows(
    offsets: Set<Int>, now: Long, zone: ZoneId, triggeredAt: Long?,
): List<DateWindow> {
    val since = triggeredAt?.coerceIn(now - DAY, now) ?: now
    fun date(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    val first = date(since)
    val last = date(now + LOOKAHEAD)
    val windows = mutableListOf<DateWindow>()
    for (offset in offsets.sorted()) {
        // For example, -540 is 09:00 on the day and 900 is 09:00 one day before.
        val days = Math.floorDiv(offset + 1439L, 1440L)
        val start = minOf(first.plusDays(days), date(since + offset * 60_000L))
        val until = maxOf(last.plusDays(days), date(now + LOOKAHEAD + offset * 60_000L)).plusDays(1)
        val previous = windows.lastOrNull()
        if (previous != null && start <= previous.until && until <= previous.from.plusDays(14)) {
            windows[windows.lastIndex] = DateWindow(previous.from, maxOf(previous.until, until))
        } else windows.add(DateWindow(start, until))
    }
    return windows
}

// Holiday alerts can occur up to 365 calendar days before the holiday. Cover the
// same catch-up and lookahead as other reminders, using local dates across DST.
internal fun holidayReminderWindow(now: Long, zone: ZoneId, triggeredAt: Long?): DateWindow {
    fun day(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    val start = day(triggeredAt?.coerceIn(now - DAY, now) ?: now)
    return DateWindow(start, day(now + LOOKAHEAD).plusDays(365 + 1L))
}

// Provider instances already contain expanded recurrences and local wall times.
// Private and holiday events have their own effective reminders.
internal fun planCalendarAlarms(
    events: Iterable<Event>, preferences: Preferences, now: Long, zone: ZoneId, triggeredAt: Long?,
): CalendarAlarms {
    // A multi-day instance may span several windows. Notify once per event.
    val due = mutableMapOf<String, Event>()
    var next = Long.MAX_VALUE
    for (event in events) {
        val holiday = event.holidayKey != null
        val minutes = when {
            holiday -> event.reminders
            event.isPrivate -> {
                if (event.calendarId in preferences.hiddenCalendars) continue
                event.reminders
            }
            else -> preferences.extraReminders[event.reminderKey] ?: continue
        }
        if (event.encrypted || (!holiday && !preferences.includes(event)) || minutes.isEmpty()) continue
        var notify = false
        val sourceZone = if (event.isPrivate && !event.allDay) ZoneId.of(event.zoneId) else zone
        for (time in event.reminderInstants(sourceZone, minutes)) {
            if (time > now) next = minOf(next, time)
            else if (triggeredAt != null && time >= maxOf(triggeredAt, now - DAY)) notify = true
        }
        if (notify) due[if (holiday) event.holidayReminderTag() else event.reminderKey] = event
    }
    return CalendarAlarms(due.values.toList(), next.takeUnless { it == Long.MAX_VALUE })
}

internal class CalendarAlarmScheduler(
    private val context: Context, private val graph: AppGraph, private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val manager = context.getSystemService(AlarmManager::class.java)
    private val jobs = context.getSystemService(JobScheduler::class.java)
    private val clock = context.getSharedPreferences("calendar-alarm", Context.MODE_PRIVATE)

    // A reminder already posted by Luna can still contain an old title or link.
    // Only dismiss our own matching tags. System and Private IDs may overlap.
    @Synchronized
    fun dismissMoved(records: List<Event>) {
        if (records.isEmpty() || records.first().encrypted) return
        val notifications = context.getSystemService(NotificationManager::class.java)
        val tags = records.mapTo(hashSetOf()) { reminderTag(it.id, it.isPrivate) }
        for (active in notifications.activeNotifications) {
            if (active.id == 1 && active.tag in tags) notifications.cancel(active.tag, active.id)
        }
    }

    internal fun watchChanges(rearm: Boolean) {
        if (!rearm && jobs.getPendingJob(CHANGE_JOB) != null) return
        val changes = JobInfo.TriggerContentUri(CalendarContract.CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS)
        jobs.schedule(JobInfo.Builder(CHANGE_JOB, ComponentName(context, CalendarChangeJob::class.java))
            .addTriggerContentUri(changes)
            .setTriggerContentUpdateDelay(2_000)
            .setTriggerContentMaxDelay(10_000)
            .build())
    }

    @Synchronized
    fun refresh(rearm: Boolean = false) {
        val preferences = graph.settings.load()
        // Keep independent wake-ups. A denied or temporarily unavailable provider must
        // never cancel a Private alert or consume its last scheduled time.
        val local = runCatching {
            install(ReminderSource.PRIVATE) { now, since ->
                val zone = ZoneId.systemDefault()
                val masters = graph.privateCalendars.eventsWithReminders().filter {
                    it.calendarId !in preferences.hiddenCalendars && preferences.includes(it)
                }
                if (masters.isEmpty()) return@install null
                val instances = masters.asSequence().flatMap { event ->
                    val source = if (event.allDay) zone else ZoneId.of(event.zoneId)
                    reminderWindows(event.reminders.toSet(), now, source, since).asSequence()
                        .flatMap { event.occurrences(it, source) }
                }
                planCalendarAlarms(instances.asIterable(), preferences, now, zone, since)
            }
        }
        val holidays = runCatching {
            install(ReminderSource.HOLIDAY) { now, since ->
                val zone = ZoneId.systemDefault()
                val yesterday = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusDays(1)
                if (!graph.hasHolidayReminders(preferences, yesterday)) return@install null
                val events = try {
                    graph.holidayEvents(holidayReminderWindow(now, zone, since),
                        remindersOnly = true, preferences = preferences)
                } catch (failure: IOException) {
                    throw IllegalStateException("Holiday data unavailable", failure)
                }
                planCalendarAlarms(distinctHolidays(events), preferences, now, zone, since)
            }
        }
        val access = context.canUseCalendar()
        val ids = if (access) preferences.extraReminders.filterValues { it.isNotEmpty() }.keys
            .mapNotNull { it.substringBefore(':').toLongOrNull() }.toSet() else emptySet()
        install(ReminderSource.SYSTEM) { now, since ->
            if (ids.isEmpty()) null else plan(preferences, ids, now, since)
        }
        if (access && (ids.isNotEmpty() || graph.widgets.installed())) watchChanges(rearm)
        else jobs.cancel(CHANGE_JOB)
        local.getOrThrow()
        holidays.getOrThrow()
    }

    private fun install(source: ReminderSource, compute: (Long, Long?) -> CalendarAlarms?) {
        val key = source.key
        val intent = Intent(context, CalendarAlarmReceiver::class.java).setAction(NOTIFY)
        val now = nowMillis()
        val expected = clock.getLong(key, 0)
        fun token(flags: Int) = PendingIntent.getBroadcast(context, source.request, intent, PendingIntent.FLAG_IMMUTABLE or flags)
        val plan = try {
            compute(now, expected.takeIf { it in 1..now })
        } catch (failure: RuntimeException) {
            val retry = minOf(now + 300_000L, expected.takeIf { it > now } ?: Long.MAX_VALUE)
            manager.set(AlarmManager.RTC, retry, token(PendingIntent.FLAG_UPDATE_CURRENT))
            throw failure
        }
        if (plan == null) {
            if (expected != 0L) clock.edit { remove(key) }
            token(PendingIntent.FLAG_NO_CREATE)?.let { manager.cancel(it); it.cancel() }
            return
        }
        val pending = token(PendingIntent.FLAG_UPDATE_CURRENT)
        val trigger = plan.next?.takeIf { it <= now + LOOKAHEAD }
        if (trigger == null) manager.set(AlarmManager.RTC, now + DAY, pending)
        else manager.scheduleReminder(trigger, pending)
        clock.edit { putLong(key, trigger ?: now + DAY) }
        for (event in plan.due) {
            if (event.holidayKey != null) {
                context.notifyHolidayReminder(event)
                continue
            }
            val zone = if (event.allDay) ZoneOffset.UTC else ZoneId.of(event.zoneId)
            val begin = event.start.atZone(zone).toInstant().toEpochMilli()
            context.notifyReminder(event.title.ifBlank { "Event" }, event.id, begin, source == ReminderSource.PRIVATE)
        }
    }

    private fun plan(preferences: Preferences, ids: Set<Long>, now: Long, triggeredAt: Long?): CalendarAlarms {
        val zone = ZoneId.systemDefault()
        val active = graph.system.calendars().map { it.id }.intersect(ids)
        val offsets = buildSet {
            for ((key, values) in preferences.extraReminders) {
                if (key.substringBefore(':').toLongOrNull() in active) addAll(values)
            }
        }
        val events = reminderWindows(offsets, now, zone, triggeredAt).asSequence().flatMap { window ->
            graph.system.occurrences(window.from, window.until, zone).asSequence().filter { it.calendarId in active }
        }
        return planCalendarAlarms(events.asIterable(), preferences, now, zone, triggeredAt)
    }
}

class CalendarAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            NOTIFY, Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> Unit
            else -> return
        }
        val result = goAsync()
        thread(name = "calendar-reminders") {
            try {
                (context.applicationContext as LunaApplication).graph.calendarAlarms.refresh()
            } catch (_: RuntimeException) {
                // Calendar access and alarm permissions may be revoked while the app is stopped.
            } finally {
                result.finish()
            }
        }
    }
}

// Android's content trigger is one-shot. Re-arm it after each refresh, including changes
// made in other calendar apps when no activity or foreground observer is running.
class CalendarChangeJob : JobService() {
    private var task: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        task = CoroutineScope(Dispatchers.Main).launch {
            val retry = try {
                withContext(Dispatchers.IO) {
                    val graph = (application as LunaApplication).graph
                    try { graph.calendarAlarms.refresh(rearm = true) } finally {
                        if (graph.widgets.installed()) graph.widgets.update()
                    }
                }
                false
            } catch (_: RuntimeException) {
                ensureActive()
                true
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        task?.cancel()
        return false
    }
}
