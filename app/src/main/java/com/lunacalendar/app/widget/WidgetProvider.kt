package com.lunacalendar.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.lunacalendar.app.LunaApplication

class MonthWidget : CalendarWidgetProvider()
class AgendaWidget : CalendarWidgetProvider()

abstract class CalendarWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        work(context) { update(ids.toSet()) }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        work(context) { update(setOf(id)) }

    override fun onDeleted(context: Context, ids: IntArray) = work(context) { remove(ids) }

    override fun onRestored(context: Context, oldIds: IntArray, newIds: IntArray) {
        // Backups cannot transfer the widget keys. New IDs require fresh configuration.
        (context.applicationContext as LunaApplication).graph.widgets.enqueue { remove(oldIds) }
    }
}

class WidgetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            WIDGET_ACTION -> {
                val command = WidgetCommand.entries.find { it.name == intent.data?.lastPathSegment } ?: return
                val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
                work(context) { command(id, command) }
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_LOCALE_CHANGED ->
                work(context) { update() }
        }
    }
}

private fun BroadcastReceiver.work(context: Context, action: WidgetController.() -> Unit) {
    val result = goAsync()
    (context.applicationContext as LunaApplication).graph.widgets.enqueue {
        try { action() } finally { result?.finish() }
    }
}
