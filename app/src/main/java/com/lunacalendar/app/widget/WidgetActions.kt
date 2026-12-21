package com.lunacalendar.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.lunacalendar.app.MainActivity
import com.lunacalendar.core.EventStorage
import java.time.LocalDate

internal const val WIDGET_ACTION = "com.lunacalendar.app.WIDGET"
internal const val WIDGET_TARGET = "com.lunacalendar.app.WIDGET_TARGET"

internal enum class WidgetCommand { PREVIOUS, NEXT, PREVIOUS_PAGE, NEXT_PAGE, TODAY, HIDE, EXPIRE, MIDNIGHT }

// System and Private links carry an ID. Encrypted links carry an opaque token or just a date.
internal enum class WidgetRoute { DATE, SYSTEM, PRIVATE, ENCRYPTED, ADD, UNLOCK }

internal data class WidgetTarget(val widgetId: Int, val route: WidgetRoute, val date: LocalDate, val key: String)

internal fun widgetTarget(intent: Intent): WidgetTarget? {
    if (intent.action != WIDGET_TARGET) return null
    val uri = intent.data ?: return null
    if (uri.scheme != "lunacal" || uri.authority != "widget") return null
    val parts = uri.pathSegments
    if (parts.size !in 3..4) return null
    val id = parts[0].toIntOrNull()?.takeIf { it > 0 } ?: return null
    if (intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id) != id) return null
    val route = WidgetRoute.entries.find { it.name == parts[1] } ?: return null
    val day = parts[2].toLongOrNull()?.takeIf {
        it in LocalDate.of(1900, 1, 1).toEpochDay()..LocalDate.of(2100, 12, 31).toEpochDay()
    }?.let(LocalDate::ofEpochDay) ?: return null
    val key = parts.getOrNull(3).orEmpty()
    if (key.length > 128) return null
    if ((route == WidgetRoute.SYSTEM || route == WidgetRoute.PRIVATE) && (key.toLongOrNull() ?: 0L) <= 0) return null
    return WidgetTarget(id, route, day, key)
}

// Widget state, titles and vault row IDs never enter extras.
internal class WidgetActions(private val context: Context, private val id: Int) {
    private val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    private fun address(name: String) =
        Uri.Builder().scheme("lunacal").authority("widget").appendPath(id.toString()).appendPath(name)
    private fun intent(name: String, type: Class<*>) = Intent(context, type)
        .setData(address(name).build())
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)

    fun command(command: WidgetCommand): PendingIntent {
        val intent = intent(command.name, WidgetReceiver::class.java).setAction(WIDGET_ACTION)
        return PendingIntent.getBroadcast(context, id, intent, flags)
    }
    fun previous() = command(WidgetCommand.PREVIOUS)
    fun next() = command(WidgetCommand.NEXT)
    fun today() = command(WidgetCommand.TODAY)
    fun hide() = command(WidgetCommand.HIDE)
    fun configure(): PendingIntent = PendingIntent.getActivity(context, id,
        intent("configure", WidgetSetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE), flags)
    fun reveal(): PendingIntent = PendingIntent.getActivity(context, id,
        intent("reveal", WidgetRevealActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setAction(WIDGET_ACTION), flags)

    private fun targetIntent() = Intent(context, MainActivity::class.java).setAction(WIDGET_TARGET)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)

    // Android requires one mutable template for a collection. Only the row's URI is filled in.
    fun rowTemplate(): PendingIntent {
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getActivity(context, id, targetIntent(), PendingIntent.FLAG_UPDATE_CURRENT or mutable)
    }

    private fun link(route: WidgetRoute, date: LocalDate, key: String? = null): Uri {
        val path = address(route.name).appendPath(date.toEpochDay().toString())
        if (key != null) path.appendPath(key)
        return path.build()
    }

    private fun link(date: LocalDate, entry: WidgetEntry?): Uri = when (entry?.storage) {
        null -> link(WidgetRoute.DATE, date)
        EventStorage.SYSTEM -> link(WidgetRoute.SYSTEM, date, entry.eventId.toString())
        EventStorage.PRIVATE -> link(WidgetRoute.PRIVATE, date, entry.eventId.toString())
        EventStorage.ENCRYPTED -> link(WidgetRoute.ENCRYPTED, date, entry.token)
    }

    fun row(date: LocalDate, entry: WidgetEntry? = null): Intent = Intent().setData(link(date, entry))
    private fun target(uri: Uri) = PendingIntent.getActivity(context, id, targetIntent().setData(uri), flags)
    fun unlock() = target(link(WidgetRoute.UNLOCK, LocalDate.now()))
    fun add(date: LocalDate) = target(link(WidgetRoute.ADD, date))
    fun open(date: LocalDate) = target(link(WidgetRoute.DATE, date))
    fun encryptedDay(date: LocalDate) = target(link(WidgetRoute.ENCRYPTED, date))
    fun open(entry: WidgetEntry, date: LocalDate) = target(link(date, entry))
}
