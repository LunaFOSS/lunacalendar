package com.lunacalendar.app.model

import com.lunacalendar.core.Event
import com.lunacalendar.core.MAX_REMINDERS
import java.time.LocalDate
import java.util.Locale

const val HOLIDAY_FIRST_YEAR = 2020
const val HOLIDAY_LAST_YEAR = 2040
const val MAX_HOLIDAY_CALENDARS = 100
const val DEFAULT_HOLIDAY_COLOR = 0xff09816f.toInt()

private val regionKey = Regex("[A-Z]{2}(-[A-Z0-9_]{1,32})?")
internal fun validHolidayKey(key: String) = regionKey.matches(key)

internal fun holidayCountryName(code: String): String = if (code == "XK") "Kosovo" else
    Locale.Builder().setRegion(code).build().getDisplayCountry(Locale.ENGLISH).ifBlank { code }

data class HolidayCalendar(
    val key: String,
    val name: String,
    val categories: Set<String> = setOf("public"),
    val color: Int = DEFAULT_HOLIDAY_COLOR,
    val visible: Boolean = true,
    val hiddenTitles: Set<String> = emptySet(),
    val hiddenDates: Set<String> = emptySet(),
    val reminders: List<Int> = emptyList(),
    val categoryReminders: Map<String, List<Int>> = emptyMap(),
) {
    val hasReminders: Boolean get() = reminders.isNotEmpty() ||
        categories.any { !categoryReminders[it].isNullOrEmpty() }

    fun remindersFor(tags: List<String>): List<Int> =
        (reminders + tags.flatMap { categoryReminders[it].orEmpty() }).distinct().sorted()
}

internal data class HolidayChoiceDates(val title: String, val dates: List<LocalDate>, val category: String? = null) {
    val key: String = if (category == null) title else holidayTitleKey(category, title)
}

internal fun holidayTitleKey(category: String, title: String) = "$category|$title"
internal fun holidayDateKey(day: LocalDate, title: String) = "$day|$title"

internal fun holidayReminderIssue(all: List<Int>, types: Map<String, List<Int>>, categories: Set<String>): String? {
    for (offsets in types.values + listOf(all)) {
        if (offsets.any { it !in -1439..525600 }) return "Choose a time up to 365 days before the holiday."
        if (offsets.distinct().size != offsets.size) return "Duplicate notification"
        if (offsets.size > MAX_REMINDERS) return "Notification limit reached"
    }
    val combined = all + categories.flatMap { types[it].orEmpty() }
    return if (combined.distinct().size > MAX_REMINDERS) "Choose up to $MAX_REMINDERS different notification times." else null
}

// The same holiday in a national and a regional calendar shares one set of
// personal details. Different countries, titles and dates remain independent.
internal data class HolidayId(val country: String, val day: LocalDate, val title: String)
internal val Event.holidayId get() = HolidayId(checkNotNull(holidayKey).substringBefore('-'), firstDay, title)

internal data class HolidayRegion(
    val key: String,
    val countryName: String,
    val subdivisionName: String?,
    val categories: Set<String>,
    val coverage: Map<String, IntRange> = emptyMap(),
) {
    val countryCode = key.substringBefore('-')
    val name = if (subdivisionName == null) countryName else "$countryName · $subdivisionName"
}

internal fun holidayCategoryLabel(value: String): String = when (value) {
    "optional_women" -> "Optional for women"
    else -> value.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
}

// Apply after filtering so a shared holiday keeps the color of a visible region.
// Never collapse user events or holidays from different countries.
internal fun distinctHolidays(events: List<Event>): List<Event> {
    if (events.size < 2 || events.none { it.holidayKey != null }) return events
    val seen = hashSetOf<HolidayId>()
    return events.filter { it.holidayKey == null || seen.add(it.holidayId) }
}
