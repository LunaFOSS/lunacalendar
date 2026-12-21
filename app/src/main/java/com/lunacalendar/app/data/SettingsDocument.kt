package com.lunacalendar.app.data

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.model.Accent
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.CalendarView
import com.lunacalendar.app.model.CustomTheme
import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.model.MarkerStyle
import com.lunacalendar.app.model.HolidayCalendar
import com.lunacalendar.app.model.MAX_HOLIDAY_CALENDARS
import com.lunacalendar.app.model.holidayCategoryLabel
import com.lunacalendar.app.model.holidayDateKey
import com.lunacalendar.app.model.holidayReminderIssue
import com.lunacalendar.app.model.validHolidayKey
import com.lunacalendar.app.model.MonthAgenda
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.ThemeMode
import com.lunacalendar.app.model.SettingRow
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.MAX_REMINDERS
import com.lunacalendar.core.PRIVATE_CALENDAR_ID
import java.io.InputStream
import java.io.OutputStream
import java.io.StringWriter
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val FORMAT = "LunaCalendar-settings"
private const val VERSION = 3
private const val MAX_BYTES = 1024 * 1024
private const val MAX_CATEGORIES = 10_000

internal fun AppGraph.settingsCalendars(systemAccess: Boolean): List<DeviceCalendar> =
    (if (systemAccess) system.calendars() else emptyList()) + privateCalendars.calendars()

// IDs are device-local. Match a unique name only within the same storage type.
private data class CalendarKey(val name: String, val storage: EventStorage) {
    val section get() = if (storage == EventStorage.PRIVATE) "Private calendars" else "System calendars"
}

private fun DeviceCalendar.key() = CalendarKey(name, if (isPrivate) EventStorage.PRIVATE else EventStorage.SYSTEM)

private fun List<DeviceCalendar>.uniqueNames(): Map<CalendarKey, Long> =
    filter { !it.isAccount && (it.id > 0 || it.id <= PRIVATE_CALENDAR_ID) && it.name.isNotBlank() }
        .groupBy { it.key() }
        .filterValues { it.size == 1 }.mapValues { it.value.single().id }

private class Field<T>(
    val id: String, val section: String, val title: String,
    val get: (Preferences) -> T, val put: Preferences.(T) -> Preferences,
    val read: JsonReader.() -> T,
    val write: JsonWriter.(T) -> Unit,
    val describe: ((T) -> String)? = null,
    val warning: (T, T) -> String? = { _, _ -> null },
) {
    fun encode(json: JsonWriter, prefs: Preferences) { json.name(id).write(get(prefs)) }
    fun decode(json: JsonReader, prefs: Preferences): Preferences = prefs.put(json.read())
    fun copy(from: Preferences, to: Preferences): Preferences = to.put(get(from))
    fun row(value: Preferences, before: Preferences?): SettingRow {
        val old = before?.let(get)
        val next = get(value)
        val changed = before != null && old != next
        fun label(item: T) = describe?.invoke(item) ?: summary(item)
        val detail = if (changed && old != null) "${label(old)} → ${label(next)}" else label(next)
        val notice = if (changed && old != null) warning(old, next) else null
        return SettingRow(id, section, title, detail, changed, notice)
    }

    private fun summary(value: Any?): String = when (value) {
        is Boolean -> if (value) "On" else "Off"
        is Int -> "$value%"
        is CalendarView -> value.label
        is MonthAgenda -> value.label
        is EventMarkers -> if (!value.hasOverrides) value.defaultStyle.label else buildList {
            add("Default · ${value.defaultStyle.label}")
            value.privateStyle?.let { add("Private · ${it.label}") }
            value.encryptedStyle?.let { add("Encrypted · ${it.label}") }
            value.holidayStyle?.let { add("Holiday · ${it.label}") }
        }.joinToString(", ")
        is CustomTheme -> listOf(value.background, value.cards, value.accent, value.text).joinToString(" · ") {
            it?.let { argb -> "#%06X".format(argb and 0xffffff) } ?: "Auto"
        }
        is Enum<*> -> value.name.lowercase().replaceFirstChar { it.uppercase() }
        else -> value.toString()
    }
}

private val portableFields = listOf(
    Field("view", "Display", "View", Preferences::view, { copy(view = it) },
        { CalendarView.valueOf(string()) }, { value(it.name) }),
    Field("monthAgenda", "Display", "Month agenda", Preferences::monthAgenda, { copy(monthAgenda = it) },
        { MonthAgenda.valueOf(string()) }, { value(it.name) }),
    Field("wrapMonthTitles", "Display", "Wrap titles in Full month", Preferences::wrapMonthTitles,
        { copy(wrapMonthTitles = it) }, { nextBoolean() }, { value(it) }),
    Field("eventMarkers", "Display", "Event markers", Preferences::eventMarkers, { copy(eventMarkers = it) },
        { eventMarkers() }, {
            beginObject()
            name("default").value(it.defaultStyle.name)
            it.privateStyle?.let { style -> name("private").value(style.name) }
            it.encryptedStyle?.let { style -> name("encrypted").value(style.name) }
            it.holidayStyle?.let { style -> name("holiday").value(style.name) }
            endObject()
        }),
    Field("firstDay", "Display", "Week starts on", Preferences::firstDay, { copy(firstDay = it) },
        { DayOfWeek.valueOf(string()) }, { value(it.name) }),
    Field("weekNumbers", "Display", "Week numbers", Preferences::weekNumbers, { copy(weekNumbers = it) },
        { nextBoolean() }, { value(it) }),
    Field("showAccountCalendars", "Calendars", "Show account calendars", Preferences::showAccountCalendars,
        { copy(showAccountCalendars = it) }, { nextBoolean() }, { value(it) }),
    Field("holidays", "Calendars", "Holidays", Preferences::holidays, { copy(holidays = it) },
        { holidays() }, { holidays(it) }, describe = ::holidaySummary,
        warning = { old, _ -> if (old.isNotEmpty()) "Replaces holiday calendars" else null }),
    Field("theme", "Appearance", "Theme", Preferences::theme, { copy(theme = it) },
        { ThemeMode.valueOf(string()) }, { value(it.name) }),
    Field("accent", "Appearance", "Accent", Preferences::accent, { copy(accent = it) },
        { Accent.valueOf(string()) }, { value(it.name) }),
    Field("customTheme", "Appearance", "Custom colors", Preferences::customTheme, { copy(customTheme = it) },
        { customTheme() }, {
            beginObject()
            name("background").value(it.background)
            name("cards").value(it.cards)
            name("accent").value(it.accent)
            name("text").value(it.text)
            endObject()
        }),
    Field("interfaceSize", "Appearance", "Interface size", Preferences::interfaceSize, { copy(interfaceSize = it) },
        { number().also { require(it in 80..140) } }, { value(it.toLong()) }),
    Field("blockScreenshots", "App settings", "Block screenshots", Preferences::blockScreenshots,
        { copy(blockScreenshots = it) }, { nextBoolean() }, { value(it) },
        warning = { _, next -> if (!next) "Allows screenshots" else null }),
).associateBy { it.id }

private fun holidaySummary(calendars: List<HolidayCalendar>): String {
    if (calendars.isEmpty()) return "No calendars"
    return calendars.joinToString("\n", limit = 3, truncated = "…") { calendar ->
        val categories = calendar.categories.sorted().joinToString(limit = 4, transform = ::holidayCategoryLabel)
        val color = "#%06X".format(calendar.color and 0xffffff)
        buildList {
            add(calendar.name)
            add(categories)
            add(color)
            if (!calendar.visible) add("Hidden")
            if (calendar.hiddenTitles.isNotEmpty()) add(calendar.hiddenTitles.sorted().joinToString(
                prefix = "Hidden holidays · ", limit = 2) { it.substringAfter('|').take(80) })
            if (calendar.hiddenDates.isNotEmpty()) add(calendar.hiddenDates.sorted().joinToString(
                prefix = "Hidden dates · ", limit = 2) { "${it.substringBefore('|')} ${it.substringAfter('|').substringAfter('|')}".take(90) })
            if (calendar.reminders.isNotEmpty()) add("All · " + calendar.reminders.allDaySummary(limit = 2))
            for ((type, times) in calendar.categoryReminders.toSortedMap()) {
                if (times.isNotEmpty()) add("${holidayCategoryLabel(type)} · " + times.allDaySummary(limit = 2))
            }
        }.joinToString(" · ")
    }
}

private fun List<Int>.allDaySummary(limit: Int = -1): String {
    val format = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    return joinToString(limit = limit) {
        val day = when (val days = -Math.floorDiv(-it, 1440)) {
            0 -> "On the day"
            1 -> "1 day before"
            else -> "$days days before"
        }
        val time = LocalTime.ofSecondOfDay(Math.floorMod(-it, 1440) * 60L)
        "$day at ${time.format(format)}"
    }
}

private fun CalendarRule.summary(visible: Boolean): String = buildList {
    add(if (visible) "Visible" else "Hidden")
    color?.let { add("#%06X".format(it and 0xffffff)) }
    if (timedReminders.isNotEmpty()) add(timedReminders.joinToString(prefix = "Timed · ") {
        if (it == 0) "At start" else "$it min before"
    })
    if (allDayReminders.isNotEmpty()) add("All-day · " + allDayReminders.allDaySummary())
    if (hiddenCategories.isNotEmpty()) {
        add(hiddenCategories.sorted().joinToString(limit = 5, prefix = "Hidden categories · ") {
            it.ifEmpty { "Uncategorized" }.take(80)
        })
    }
}.joinToString(" · ")

private fun CalendarKey.row(id: Long, prefs: Preferences, before: Preferences? = null): SettingRow {
    val rule = prefs.calendarRules[id] ?: CalendarRule()
    val visible = id !in prefs.hiddenCalendars
    val old = before?.calendarRules?.get(id) ?: CalendarRule()
    val wasVisible = before == null || id !in before.hiddenCalendars
    val changed = before != null && (rule != old || visible != wasVisible)
    val detail = if (changed) "${old.summary(wasVisible)} → ${rule.summary(visible)}" else rule.summary(visible)
    val warning = when {
        changed && wasVisible && !visible -> "Hides this calendar"
        changed && rule.hiddenCategories != old.hiddenCategories -> "Replaces category visibility"
        else -> null
    }
    return SettingRow("calendar:$id", section, name, detail, changed, warning)
}

internal fun exportRows(prefs: Preferences, calendars: List<DeviceCalendar>): List<SettingRow> = buildList {
    addAll(portableFields.values.map { it.row(prefs, null) })
    val ids = calendars.uniqueNames()
    for ((key, id) in ids) add(key.row(id, prefs))
    for (item in calendars.distinctBy { it.key() }) {
        val key = item.key()
        if (key !in ids) add(SettingRow("skip:${item.id}", key.section, key.name,
            "", warning = "No unique calendar name", available = false))
    }
}

fun writeSettings(output: OutputStream, prefs: Preferences, calendars: List<DeviceCalendar>, selected: Set<String>? = null) {
    val text = StringWriter()
    JsonWriter(text).use { json ->
        json.beginObject()
        json.name("format").value(FORMAT)
        json.name("version").value(VERSION.toLong())
        val fields = portableFields.values.filter { selected == null || it.id in selected }
        val ids = calendars.uniqueNames().filterValues { selected == null || "calendar:$it" in selected }
        require(fields.isNotEmpty() || ids.isNotEmpty())
        require(selected == null || selected.size == fields.size + ids.size)
        for (field in fields) field.encode(json, prefs)
        json.name("calendars").beginArray()
        for ((key, id) in ids) {
            require(key.name.validLabel())
            val rule = prefs.calendarRules[id] ?: CalendarRule()
            rule.validate()
            json.beginObject()
            json.name("name").value(key.name)
            json.name("storage").value(key.storage.name)
            json.name("visible").value(id !in prefs.hiddenCalendars)
            json.name("color").value(rule.color)
            json.name("timedReminders").beginArray()
            rule.timedReminders.forEach { json.value(it.toLong()) }
            json.endArray()
            json.name("allDayReminders").beginArray()
            rule.allDayReminders.forEach { json.value(it.toLong()) }
            json.endArray()
            json.name("hiddenCategories").beginArray()
            rule.hiddenCategories.sorted().forEach { json.value(it) }
            json.endArray()
            json.endObject()
            require(text.buffer.length <= MAX_BYTES)
        }
        json.endArray()
        json.endObject()
    }
    val bytes = text.toString().encodeToByteArray(throwOnInvalidSequence = true)
    require(bytes.size <= MAX_BYTES)
    output.write(bytes)
}

internal fun checkSelectedCalendars(rows: List<SettingRow>, selected: Set<String>, calendars: List<DeviceCalendar>) {
    val ids = calendars.uniqueNames()
    for (row in rows) {
        if (row.id !in selected || !row.id.startsWith("calendar:")) continue
        val id = row.id.removePrefix("calendar:").toLong()
        val storage = if (id > 0) EventStorage.SYSTEM else EventStorage.PRIVATE
        check(ids[CalendarKey(row.title, storage)] == id)
    }
}

internal class ReviewedSettings(
    val rows: List<SettingRow>, private val target: Preferences,
) {
    fun apply(current: Preferences, selected: Set<String>): Preferences {
        var result = current
        val hidden = current.hiddenCalendars.toMutableSet()
        val rules = current.calendarRules.toMutableMap()
        for (row in rows) {
            if (!row.available || row.id !in selected) continue
            val field = portableFields[row.id]
            if (field != null) {
                result = field.copy(target, result)
            } else {
                val id = row.id.removePrefix("calendar:").toLong()
                if (id in target.hiddenCalendars) hidden.add(id) else hidden.remove(id)
                val rule = target.calendarRules[id]
                if (rule == null) rules.remove(id) else rules[id] = rule
            }
        }
        return result.copy(hiddenCalendars = hidden, calendarRules = rules)
    }
}

internal fun reviewSettings(input: InputStream, current: Preferences, calendars: List<DeviceCalendar>): ReviewedSettings {
    val bytes = ByteArray(MAX_BYTES + 1)
    var size = 0
    while (size <= MAX_BYTES) {
        val count = input.read(bytes, size, bytes.size - size)
        if (count < 0) break
        require(count > 0)
        size += count
    }
    require(size <= MAX_BYTES)
    val text = bytes.decodeToString(endIndex = size, throwOnInvalidSequence = true)
    val ids = calendars.uniqueNames()
    val rules = current.calendarRules.toMutableMap()
    val hidden = current.hiddenCalendars.toMutableSet()
    var prefs = current
    val seen = mutableSetOf<String>()
    val matches = mutableMapOf<CalendarKey, Long?>()
    JsonReader(text.reader()).use { json ->
        json.fields(documentFields, setOf("format", "version", "calendars")) { key ->
            seen.add(key)
            when (key) {
                "format" -> require(json.string() == FORMAT)
                "version" -> require(json.number() == VERSION) { "Unsupported settings version" }
                "calendars" -> {
                    json.beginArray()
                    while (json.hasNext()) {
                        val (name, visible, rule) = json.calendar()
                        require(name !in matches)
                        matches[name] = ids[name]
                        val id = ids[name] ?: continue
                        if (visible) hidden.remove(id) else hidden.add(id)
                        if (rule == CalendarRule()) rules.remove(id) else rules[id] = rule
                    }
                    json.endArray()
                }
                else -> prefs = portableFields.getValue(key).decode(json, prefs)
            }
        }
        require(json.peek() == JsonToken.END_DOCUMENT)
    }
    val target = prefs.copy(calendarRules = rules, hiddenCalendars = hidden)
    val rows = buildList {
        for (field in portableFields.values) if (field.id in seen) add(field.row(target, current))
        for ((key, id) in matches) {
            if (id != null) add(key.row(id, target, current))
            else add(SettingRow("skip:${this.size}", key.section, key.name,
                "", warning = "No unique match on this device", available = false))
        }
    }
    require(rows.isNotEmpty())
    return ReviewedSettings(rows, target)
}

private val documentFields = portableFields.keys + setOf("format", "version", "calendars")
private val calendarFields = setOf("name", "storage", "visible", "color", "timedReminders", "allDayReminders", "hiddenCategories")

private fun JsonReader.fields(expected: Set<String>, required: Set<String> = expected, read: (String) -> Unit) {
    val remaining = expected.toMutableSet()
    beginObject()
    while (hasNext()) {
        val key = nextName()
        require(remaining.remove(key))
        read(key)
    }
    endObject()
    require(remaining.none { it in required })
}

private fun JsonReader.string(): String {
    require(peek() == JsonToken.STRING)
    val value = nextString()
    // A Unicode escape can still introduce a lone surrogate into a valid UTF-8 document.
    value.encodeToByteArray(throwOnInvalidSequence = true)
    return value
}

private fun JsonReader.number(): Int {
    require(peek() == JsonToken.NUMBER)
    return nextString().toInt()
}

private fun JsonReader.eventMarkers(): EventMarkers {
    var markers = EventMarkers()
    fields(setOf("default", "private", "encrypted", "holiday"), setOf("default")) { key ->
        val style = MarkerStyle.valueOf(string())
        markers = when (key) {
            "default" -> markers.copy(defaultStyle = style)
            "private" -> markers.copy(privateStyle = style)
            "encrypted" -> markers.copy(encryptedStyle = style)
            else -> markers.copy(holidayStyle = style)
        }
    }
    return markers
}

private fun JsonReader.customTheme(): CustomTheme {
    var theme = CustomTheme()
    fun optionalColor(): Int? {
        if (peek() != JsonToken.NULL) return number()
        nextNull()
        return null
    }
    fields(setOf("background", "cards", "accent", "text")) { key ->
        theme = when (key) {
            "background" -> theme.copy(background = number())
            "cards" -> theme.copy(cards = optionalColor())
            "accent" -> theme.copy(accent = optionalColor())
            else -> theme.copy(text = optionalColor())
        }
    }
    return theme
}

// Both storage paths carry selections and notification defaults. Personal details
// and reminder overrides for a particular occurrence stay out of settings.
internal fun readHolidaySettings(text: String): List<HolidayCalendar> = JsonReader(text.reader()).use { json ->
    json.holidays().also { require(json.peek() == JsonToken.END_DOCUMENT) }
}

internal fun writeHolidaySettings(calendars: List<HolidayCalendar>): String {
    val result = StringWriter()
    JsonWriter(result).use { it.holidays(calendars) }
    return result.toString()
}

private const val MAX_HOLIDAY_CATEGORIES = 64
private val holidayCategory = Regex("[a-z]+(?:_[a-z]+)*")
private val requiredHolidayFields = setOf("key", "name", "categories", "color", "visible")
private val holidayFields = requiredHolidayFields + setOf("hiddenTitles", "hiddenDates", "reminders", "categoryReminders")

private fun String.validHolidayText() = isNotBlank() && length <= 256 && none {
    it.isISOControl() || it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069'
}

private fun List<HolidayCalendar>.validateHolidays() {
    require(size <= MAX_HOLIDAY_CALENDARS && map { it.key }.distinct().size == size)
    for (calendar in this) {
        require(validHolidayKey(calendar.key) && calendar.color ushr 24 == 255 && calendar.name.validHolidayText())
        require(calendar.categories.size in 1..MAX_HOLIDAY_CATEGORIES)
        require(calendar.categoryReminders.size <= MAX_HOLIDAY_CATEGORIES)
        require((calendar.categories + calendar.categoryReminders.keys).all { it.length <= 64 && holidayCategory.matches(it) })
        require(calendar.hiddenTitles.size <= MAX_CATEGORIES && calendar.hiddenTitles.all { it.validHolidayText() })
        require(calendar.hiddenDates.size <= MAX_CATEGORIES)
        for (key in calendar.hiddenDates) {
            require(key.getOrNull(10) == '|')
            val day = LocalDate.parse(key.take(10))
            val title = key.drop(11)
            require(day.year in 1900..2100 && title.validHolidayText() && key == holidayDateKey(day, title))
        }
        require(holidayReminderIssue(calendar.reminders, calendar.categoryReminders, calendar.categories) == null)
    }
}

private fun JsonWriter.holidayReminders(times: List<Int>) {
    beginArray()
    times.forEach { value(it.toLong()) }
    endArray()
}

private fun JsonWriter.holidays(calendars: List<HolidayCalendar>) {
    calendars.validateHolidays()
    beginArray()
    for (calendar in calendars) {
        beginObject()
        name("key").value(calendar.key)
        name("name").value(calendar.name)
        name("color").value(calendar.color)
        name("visible").value(calendar.visible)
        name("categories").beginArray()
        calendar.categories.sorted().forEach { value(it) }
        endArray()
        if (calendar.hiddenTitles.isNotEmpty()) {
            name("hiddenTitles").beginArray()
            calendar.hiddenTitles.sorted().forEach { value(it) }
            endArray()
        }
        if (calendar.hiddenDates.isNotEmpty()) {
            name("hiddenDates").beginArray()
            calendar.hiddenDates.sorted().forEach { value(it) }
            endArray()
        }
        if (calendar.reminders.isNotEmpty()) name("reminders").holidayReminders(calendar.reminders)
        if (calendar.categoryReminders.isNotEmpty()) {
            name("categoryReminders").beginObject()
            for ((category, times) in calendar.categoryReminders.toSortedMap()) name(category).holidayReminders(times)
            endObject()
        }
        endObject()
    }
    endArray()
}

private fun JsonReader.holidayStrings(limit: Int): Set<String> = buildSet {
    beginArray()
    while (hasNext()) require(size < limit && add(string()))
    endArray()
}

private fun JsonReader.holidays(): List<HolidayCalendar> = buildList {
    beginArray()
    while (hasNext()) {
        require(size < MAX_HOLIDAY_CALENDARS)
        var key = ""
        var label = ""
        var color = 0
        var visible = true
        var categories = emptySet<String>()
        var titles = emptySet<String>()
        var dates = emptySet<String>()
        var times = emptyList<Int>()
        val types = mutableMapOf<String, List<Int>>()
        fields(holidayFields, requiredHolidayFields) { field ->
            when (field) {
                "key" -> key = string()
                "name" -> label = string()
                "color" -> color = number()
                "visible" -> visible = nextBoolean()
                "categories" -> categories = holidayStrings(MAX_HOLIDAY_CATEGORIES)
                "hiddenTitles" -> titles = holidayStrings(MAX_CATEGORIES)
                "hiddenDates" -> dates = holidayStrings(MAX_CATEGORIES)
                "reminders" -> times = reminders()
                "categoryReminders" -> {
                    beginObject()
                    while (hasNext()) {
                        val category = nextName()
                        require(types.size < MAX_HOLIDAY_CATEGORIES && category !in types)
                        types[category] = reminders()
                    }
                    endObject()
                }
            }
        }
        add(HolidayCalendar(key, label, categories, color, visible, titles, dates, times, types))
    }
    endArray()
}.also { it.validateHolidays() }

private fun JsonReader.reminders(): List<Int> = buildList {
    beginArray()
    while (hasNext()) {
        require(size < MAX_REMINDERS)
        add(number())
    }
    endArray()
}

private data class CalendarSettings(val key: CalendarKey, val visible: Boolean, val rule: CalendarRule)

private fun JsonReader.calendar(): CalendarSettings {
    var name = ""
    var storage = EventStorage.SYSTEM
    var visible = true
    var color: Int? = null
    var timed = emptyList<Int>()
    var allDay = emptyList<Int>()
    val categories = mutableSetOf<String>()
    fields(calendarFields) { key ->
        when (key) {
            "name" -> name = string()
            "storage" -> storage = EventStorage.valueOf(string())
            "visible" -> visible = nextBoolean()
            "color" -> if (peek() == JsonToken.NULL) nextNull() else color = number()
            "timedReminders" -> timed = reminders()
            "allDayReminders" -> allDay = reminders()
            "hiddenCategories" -> {
                beginArray()
                while (hasNext()) require(categories.size < MAX_CATEGORIES && categories.add(string()))
                endArray()
            }
        }
    }
    require(name.validLabel() && storage != EventStorage.ENCRYPTED)
    val rule = CalendarRule(color, timed, allDay, categories)
    rule.validate()
    return CalendarSettings(CalendarKey(name, storage), visible, rule)
}

private fun String.validLabel() = length <= 65_536 && isNotBlank() && '\u0000' !in this

private fun CalendarRule.validate() {
    color?.let { require(it ushr 24 == 255) }
    require(hiddenCategories.size <= MAX_CATEGORIES && hiddenCategories.all { it.isEmpty() || it.validLabel() })
    fun checkTimes(times: List<Int>, minimum: Int) {
        require(times.size <= MAX_REMINDERS && times.all { it >= minimum } && times.distinct().size == times.size)
    }
    checkTimes(timedReminders, 0)
    checkTimes(allDayReminders, -1439)
}
