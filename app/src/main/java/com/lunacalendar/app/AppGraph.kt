package com.lunacalendar.app

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.AndroidComposeUiFlags
import androidx.compose.ui.ExperimentalComposeUiApi
import com.lunacalendar.app.data.CalendarAlarmScheduler
import com.lunacalendar.app.data.CalendarPreferences
import com.lunacalendar.app.data.DevicePassword
import com.lunacalendar.app.data.HolidayDatabase
import com.lunacalendar.app.data.ReminderScheduler
import com.lunacalendar.app.storage.AttachmentStore
import com.lunacalendar.app.storage.HolidayDetails
import com.lunacalendar.app.storage.SystemCalendars
import com.lunacalendar.app.storage.PrivateCalendars
import com.lunacalendar.core.vault.EventVault
import com.lunacalendar.app.widget.WidgetController

class LunaApplication : Application() {
    val graph by lazy { AppGraph(this) }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate() {
        super.onCreate()
        // Compose 1.12 can dispatch the old field's hide before the next field starts.
        // Batch both IME commands on the next frame when focus moves between fields.
        AndroidComposeUiFlags.isOutOfFrameSchedulerForTextInputEventsEnabled = false
        if (getSystemService(android.os.UserManager::class.java).isUserUnlocked &&
            getSharedPreferences("widgets", MODE_PRIVATE).all.keys.any { it.startsWith("reveal:") }) {
            graph.widgets.recoverReveals()
        }
    }
}

class AppGraph(context: Context) {
    val settings = CalendarPreferences(context)
    internal val holidays = HolidayDatabase(context.assets)
    internal val holidayDetails by lazy { HolidayDetails(context) }
    internal val password = DevicePassword(context)
    internal val attachments = AttachmentStore(context)
    val system = SystemCalendars(context)
    internal val privateCalendars = PrivateCalendars(context)
    internal val exports by lazy { com.lunacalendar.app.data.ExportScheduler(context, this) }
    internal val widgets by lazy { WidgetController(context, this) }
    private val vaultFile = context.noBackupFilesDir.resolve("calendar.luna")
    val vault = EventVault(vaultFile) { widgets.committed(it) }
    internal fun widgetReader() = EventVault(vaultFile)
    val reminders = ReminderScheduler(context)
    internal val calendarAlarms = CalendarAlarmScheduler(context, this)
}

internal val calendarPermissions = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

internal fun Context.canUseCalendar() = calendarPermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
