package com.lunacalendar.app.widget

import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.core.net.toUri
import com.lunacalendar.app.LunaApplication
import java.util.UUID

// Android 8–11 fetch collection rows from a service. Give each update a fresh adapter
// so an old host cannot reuse a cached row after a reveal or a change in selection.
internal class LegacyAgenda(val expiry: Long?) {
    val token: String = UUID.randomUUID().toString()
    var rows: List<RemoteViews> = emptyList()

    fun available(token: String, liveExpiry: Long?, screenAvailable: () -> Boolean): List<RemoteViews> {
        if (token != this.token || expiry != null && (liveExpiry != expiry || !screenAvailable())) return emptyList()
        return rows
    }

    fun intent(context: Context, id: Int): Intent = Intent(context, AgendaRowsService::class.java)
        .setData("lunacal://agenda/$id/$token".toUri())
}

@Suppress("DEPRECATION")
class AgendaRowsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val widgets = (application as LunaApplication).graph.widgets
        val path = intent.data?.pathSegments.orEmpty()
        val id = path.firstOrNull()?.toIntOrNull() ?: 0
        val token = path.getOrNull(1).orEmpty()
        return object : RemoteViewsFactory {
            // A launcher may reconnect after process death. Republish from current settings
            // in that case. Never retain the rows in the factory past a downgrade or expiry.
            override fun onCreate() = widgets.restoreLegacyAgenda(id)
            override fun onDataSetChanged() = Unit
            override fun onDestroy() = Unit
            override fun getCount() = widgets.legacyRows(id, token).size
            override fun getViewAt(position: Int) = widgets.legacyRows(id, token).getOrNull(position)
            override fun getLoadingView(): RemoteViews? = null
            override fun getViewTypeCount() = 2
            override fun getItemId(position: Int) = position.toLong()
            override fun hasStableIds() = false
        }
    }
}
