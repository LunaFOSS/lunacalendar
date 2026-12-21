package com.lunacalendar.app.data

import android.content.Context
import androidx.core.content.edit
import com.lunacalendar.app.model.*
import java.time.DayOfWeek
import org.json.JSONArray
import org.json.JSONObject

class CalendarPreferences(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private inline fun <reified T : Enum<T>> readOptional(name: String): T? =
        store.getString(name, null)?.let { stored -> enumValues<T>().firstOrNull { it.name == stored } }

    private inline fun <reified T : Enum<T>> read(name: String, fallback: T) = readOptional<T>(name) ?: fallback

    private fun color(key: String) = store.getInt(key, 0).takeIf { it ushr 24 == 255 }

    private fun loadRules(): Map<Long, CalendarRule> {
        val rules = JSONObject(store.getString("calendarRules", "{}")!!)
        return rules.keys().asSequence().associate { key ->
            val rule = rules.getJSONObject(key)
            val color = if (rule.has("color")) rule.getInt("color") else null
            fun times(field: String) = rule.optJSONArray(field)?.let { List(it.length(), it::getInt) }.orEmpty()
            val hidden = rule.optJSONArray("hidden")?.let { names -> List(names.length(), names::getString) }
            key.toLong() to CalendarRule(color, times("timed"), times("allDay"), hidden.orEmpty().toSet())
        }
    }

    fun load() = Preferences(
        theme = read("theme", ThemeMode.SYSTEM),
        accent = read("accent", Accent.SYSTEM),
        interfaceSize = store.getInt("interfaceSize", 100).coerceIn(80, 140),
        weekNumbers = store.getBoolean("weekNumbers", false),
        monthAgenda = read("monthAgenda", MonthAgenda.DAY),
        wrapMonthTitles = store.getBoolean("wrapMonthTitles", true),
        eventMarkers = EventMarkers(
            defaultStyle = read("markerDefault", MarkerStyle.COMPACT),
            privateStyle = readOptional<MarkerStyle>("markerPrivate"),
            encryptedStyle = readOptional<MarkerStyle>("markerEncrypted"),
            holidayStyle = readOptional<MarkerStyle>("markerHoliday"),
        ),
        showAccountCalendars = store.getBoolean("showAccountCalendars", true),
        holidays = store.getString("holidays", null)?.let { runCatching { readHolidaySettings(it) }.getOrNull() }.orEmpty(),
        customTheme = CustomTheme(
            background = color("customBackground") ?: CustomTheme().background,
            cards = color("customCards"), accent = color("customAccent"), text = color("customText"),
        ),
        blockScreenshots = store.getBoolean("blockScreenshots", false),
        extraReminders = JSONObject(store.getString("extraReminders", "{}")!!).let { obj ->
            obj.keys().asSequence().associateWith { key ->
                val times = obj.getJSONArray(key)
                List(times.length(), times::getInt)
            }
        },
        firstDay = read<DayOfWeek>("week", Preferences().firstDay),
        view = read("view", CalendarView.MONTH),
        calendarRules = loadRules(),
        hiddenCalendars = store.getStringSet("hidden", null).orEmpty().mapNotNull { it.toLongOrNull() }.toSet(),
    )

    fun save(value: Preferences) {
        val rules = JSONObject()
        value.calendarRules.forEach { (id, rule) ->
            val obj = JSONObject()
            rule.color?.let { obj.put("color", it) }
            if (rule.timedReminders.isNotEmpty()) obj.put("timed", JSONArray(rule.timedReminders))
            if (rule.allDayReminders.isNotEmpty()) obj.put("allDay", JSONArray(rule.allDayReminders))
            if (rule.hiddenCategories.isNotEmpty()) obj.put("hidden", JSONArray(rule.hiddenCategories))
            rules.put(id.toString(), obj)
        }
        store.edit {
            putInt("interfaceSize", value.interfaceSize)
            putBoolean("weekNumbers", value.weekNumbers)
            putString("monthAgenda", value.monthAgenda.name)
            putBoolean("wrapMonthTitles", value.wrapMonthTitles)
            putString("markerDefault", value.eventMarkers.defaultStyle.name)
            putString("markerPrivate", value.eventMarkers.privateStyle?.name)
            putString("markerEncrypted", value.eventMarkers.encryptedStyle?.name)
            putString("markerHoliday", value.eventMarkers.holidayStyle?.name)
            putBoolean("showAccountCalendars", value.showAccountCalendars)
            if (value.holidays.isEmpty()) remove("holidays") else putString("holidays", writeHolidaySettings(value.holidays))
            putInt("customBackground", value.customTheme.background)
            putInt("customCards", value.customTheme.cards ?: 0)
            putInt("customAccent", value.customTheme.accent ?: 0)
            putInt("customText", value.customTheme.text ?: 0)
            putBoolean("blockScreenshots", value.blockScreenshots)
            putString("extraReminders", JSONObject(value.extraReminders).toString())
            putString("calendarRules", rules.toString())
            putString("theme", value.theme.name).putString("accent", value.accent.name)
                .putString("week", value.firstDay.name).putString("view", value.view.name)
                .putStringSet("hidden", value.hiddenCalendars.map { it.toString() }.toSet())
        }
    }

    var requestedNotifications: Boolean
        get() = store.getBoolean("requestedNotifications", false)
        set(value) { store.edit { putBoolean("requestedNotifications", value) } }

    var requestedAccess: Boolean
        get() = store.getBoolean("requestedAccess", false)
        set(value) { store.edit { putBoolean("requestedAccess", value) } }
}
