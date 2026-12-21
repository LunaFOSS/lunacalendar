package com.lunacalendar.app.model

import com.lunacalendar.core.*
import com.lunacalendar.core.vault.VaultCalendar

data class CalendarRule(
    val color: Int? = null,
    val timedReminders: List<Int> = emptyList(),
    val allDayReminders: List<Int> = emptyList(),
    val hiddenCategories: Set<String> = emptySet(),
) {
    fun remindersFor(allDay: Boolean) = if (allDay) allDayReminders else timedReminders

    fun withReminders(allDay: Boolean, times: List<Int>) =
        if (allDay) copy(allDayReminders = times) else copy(timedReminders = times)
}

data class CalendarImportOptions(
    val name: String, val rule: CalendarRule = CalendarRule(), val storage: EventStorage = EventStorage.SYSTEM,
    val excludedEvents: Set<Int> = emptySet(),
    val approvedPartials: Set<Int> = emptySet(),
) {
    // Permission requests and the write must use the same selection, including approved partials.
    internal fun selectedEvents(calendar: ImportedCalendar): Sequence<Event> =
        calendar.choices(approvedPartials).asSequence()
            .filter { (index, event) -> index !in excludedEvents && event.inCategories(rule.hiddenCategories) }
            .map { it.value }
}

fun VaultCalendar.asRule() = CalendarRule(color, timedReminders, allDayReminders, hiddenCategories)

// Defaults are copied into a draft. A saved event owns its list, including an empty list.
fun Event.forCalendar(id: Long, rules: Map<Long, CalendarRule>): Event =
    copy(calendarId = id, importId = null, reminders = rules[id]?.remindersFor(allDay).orEmpty())
