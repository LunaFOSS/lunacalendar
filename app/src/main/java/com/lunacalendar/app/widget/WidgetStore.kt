package com.lunacalendar.app.widget

import android.content.Context
import androidx.core.content.edit
import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.model.MarkerStyle
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal val WidgetConfig.hasEncryptedData get() = encryptedCalendars?.isEmpty() != true &&
    (privacy != WidgetPrivacy.HIDDEN || revealMinutes > 0)

internal fun WidgetConfig.normalized(): WidgetConfig {
    val minutes = if (privacy == WidgetPrivacy.FULL) 0 else revealMinutes.takeIf { it in setOf(1, 5, 15) } ?: 0
    return copy(revealMinutes = minutes, agendaDays = agendaDays.coerceIn(1, AGENDA_MONTH),
        encryptedCalendars = if (privacy == WidgetPrivacy.HIDDEN && minutes == 0) null else encryptedCalendars)
}

// Publication depends on a successful disk commit. The KTX helper discards its return value.
@android.annotation.SuppressLint("UseKtx")
internal class WidgetStore(context: Context, private val cache: WidgetCache) {
    private val store = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)
    fun ids() = store.all.keys.mapNotNull { it.removePrefix("widget:").toIntOrNull() }.toSet()
    // A process can be killed while its launcher view is still visible. Store only the
    // affected widget IDs, never the temporary projection or the user's credentials.
    fun published() = store.all.keys.filter { it.startsWith("reveal:") }
        .mapNotNull { it.substringAfter(':').toIntOrNull() }.toSet()

    fun publish(id: Int) {
        check(store.edit().putBoolean("reveal:$id", true).commit())
    }

    fun redacted(id: Int) {
        if (store.contains("reveal:$id")) store.edit { remove("reveal:$id") }
    }

    fun configured(id: Int) = store.contains("widget:$id")
    fun date(id: Int, today: LocalDate): LocalDate = store.getString("date:$id", null)?.let(LocalDate::parse) ?: today
    fun move(id: Int, date: LocalDate?) = store.edit {
        putString("date:$id", date?.toString())
        remove("page:$id")
    }

    fun page(id: Int, date: LocalDate) =
        if (store.getLong("pageDate:$id", Long.MIN_VALUE) == date.toEpochDay()) store.getInt("page:$id", 0) else 0

    fun page(id: Int, date: LocalDate, number: Int) = store.edit {
        putLong("pageDate:$id", date.toEpochDay())
        putInt("page:$id", number.coerceAtLeast(0))
    }

    fun config(id: Int): WidgetConfig {
        val data = store.getString("widget:$id", null)?.let(::JSONObject) ?: return WidgetConfig()
        val selected = if (data.has("selection")) cache.openSelection(id, data.getString("selection")) else null
        return data.calendars().copy(encryptedCalendars = selected,
            privacy = WidgetPrivacy.valueOf(data.getString("privacy")), revealMinutes = data.getInt("minutes")).normalized()
    }

    private fun JSONObject.markers(): EventMarkers? {
        fun style(key: String): MarkerStyle? {
            val name = opt(key) as? String ?: return null
            return MarkerStyle.entries.firstOrNull { it.name == name }
        }
        return EventMarkers(defaultStyle = style("default") ?: return null, privateStyle = style("private"),
            encryptedStyle = style("encrypted"), holidayStyle = style("holiday"))
    }

    // A missing selection grants no access to Private or account calendars.
    private fun JSONObject.calendars(): WidgetConfig {
        fun ids(key: String) = optJSONArray(key)?.let { array -> List(array.length(), array::getLong).toSet() }
        val holidays = optJSONArray("holidays")?.let { array -> List(array.length(), array::getString).toSet() }
        return WidgetConfig(system = ids("system"), accountCalendars = ids("accounts").orEmpty(), holidayCalendars = holidays,
            eventMarkers = optJSONObject("eventMarkers")?.markers(),
            agendaDays = optInt("agendaDays", DEFAULT_AGENDA_DAYS), wrapTitles = optBoolean("wrapTitles"),
            privateCalendars = if (optBoolean("allPrivate")) null else ids("private").orEmpty())
    }

    fun put(id: Int, config: WidgetConfig) {
        val value = JSONObject().put("privacy", config.privacy.name).put("minutes", config.revealMinutes)
        value.put("agendaDays", config.agendaDays).put("wrapTitles", config.wrapTitles)
        config.eventMarkers?.let { markers ->
            value.put("eventMarkers", JSONObject().put("default", markers.defaultStyle.name)
                .put("private", markers.privateStyle?.name).put("encrypted", markers.encryptedStyle?.name)
                .put("holiday", markers.holidayStyle?.name))
        }
        config.system?.let { value.put("system", JSONArray(it)) }
        config.holidayCalendars?.let { value.put("holidays", JSONArray(it)) }
        if (config.accountCalendars.isNotEmpty()) value.put("accounts", JSONArray(config.accountCalendars))
        if (config.privateCalendars == null) value.put("allPrivate", true)
        else value.put("private", JSONArray(config.privateCalendars))
        config.encryptedCalendars?.let { value.put("selection", cache.sealSelection(id, it)) }
        check(store.edit().putString("widget:$id", value.toString()).remove("page:$id").commit())
    }

    fun remove(id: Int) = store.edit(commit = true) {
        remove("widget:$id")
        remove("date:$id")
        remove("page:$id")
        remove("pageDate:$id")
        remove("reveal:$id")
    }

    fun forgetEncrypted() {
        for (id in ids()) {
            val plain = runCatching { JSONObject(store.getString("widget:$id", null)!!).calendars() }
            put(id, plain.getOrElse { WidgetConfig(system = emptySet()) })
        }
    }
}
