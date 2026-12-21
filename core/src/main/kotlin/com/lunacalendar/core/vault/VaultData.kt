package com.lunacalendar.core.vault

import com.lunacalendar.core.Event
import com.lunacalendar.core.MAX_REMINDERS
import com.lunacalendar.core.inCategories
import com.lunacalendar.core.validCategoryLabels
import java.util.Collections
import kotlinx.serialization.Serializable

@Serializable
data class VaultCalendar(
    val name: String,
    val color: Int,
    val id: Long = 0L,
    val timedReminders: List<Int> = emptyList(),
    val allDayReminders: List<Int> = emptyList(),
    val hiddenCategories: Set<String> = emptySet(),
    val visible: Boolean = true,
)

@Serializable
internal data class VaultData(
    val nextId: Long = 1,
    val events: List<Event> = emptyList(),
    val nextCalendarId: Long = 1,
    val calendars: List<VaultCalendar> = emptyList(),
) {
    // Check the complete graph before publishing decrypted data.
    fun snapshot(): VaultData {
        require(nextId > 0 && nextCalendarId > 0)
        val calendarIds = HashSet<Long>()
        val sources = calendars.map {
            require(it.id in 1 until nextCalendarId && calendarIds.add(it.id))
            it.snapshot()
        }
        val eventIds = HashSet<Long>()
        val entries = events.map {
            require(it.id in 1 until nextId && eventIds.add(it.id))
            require(it.importId == null || it.importId in calendarIds)
            it.snapshot()
        }
        return copy(events = Collections.unmodifiableList(entries), calendars = Collections.unmodifiableList(sources))
    }

    fun checkCalendar(event: Event) {
        require(event.importId == null || calendars.any { it.id == event.importId })
    }

    fun checkDraft(initial: Event, draft: Event) {
        checkCalendar(initial)
        checkCalendar(draft)
        if (initial.id != 0L) require(initial.importId == draft.importId)
    }

    fun visibleEvents(resolveColors: Boolean): List<Event> {
        if (calendars.isEmpty()) return events
        val sources = calendars.associateBy { it.id }
        return events.mapNotNull { event ->
            val id = event.importId ?: return@mapNotNull event
            val source = sources.getValue(id)
            if (!source.visible || !event.inCategories(source.hiddenCategories)) return@mapNotNull null
            if (resolveColors && event.color == null) event.copy(color = source.color) else event
        }
    }

    // A new calendar owns unassigned drafts. For an existing destination the
    // drafts identify one calendar, including null for Personal.
    fun appendEvents(calendar: VaultCalendar?, drafts: List<Event>): VaultData {
        require(drafts.isNotEmpty())
        val existingId = drafts.first().importId
        checkCalendar(drafts.first())
        val created = calendar?.let {
            require(it.id == 0L && existingId == null && drafts.size <= 5_000)
            it.copy(id = nextCalendarId).snapshot()
        }
        var next = nextId
        val entries = events.toMutableList()
        for (draft in drafts) {
            require(draft.encrypted && draft.id == 0L && draft.importId == existingId)
            entries.add(draft.copy(id = next, importId = created?.id ?: existingId).snapshot())
            next = Math.incrementExact(next)
        }
        val appended = copy(nextId = next, events = Collections.unmodifiableList(entries))
        return if (created == null) appended else appended.copy(nextCalendarId = Math.incrementExact(created.id),
            calendars = Collections.unmodifiableList(calendars + created))
    }

    fun undoConvertedEvents(expected: List<Event>): VaultData {
        require(expected.isNotEmpty() && expected.all { it.importId == expected.first().importId })
        val byId = expected.associateBy(Event::id)
        require(byId.size == expected.size)
        val kept = events.filterNot { row ->
            val original = byId[row.id] ?: return@filterNot false
            check(original == row)
            true
        }
        check(kept.size == events.size - expected.size)
        return copy(events = Collections.unmodifiableList(kept))
    }

    fun updateCalendar(calendar: VaultCalendar): VaultData {
        val index = calendars.indexOfFirst { it.id == calendar.id }
        require(index >= 0)
        val sources = calendars.toMutableList()
        sources[index] = calendar.snapshot()
        return copy(calendars = Collections.unmodifiableList(sources))
    }

    // Include hidden events, untagged entries and one row per repeating series.
    fun categorySnapshot(id: Long?): Map<Long, List<String>> {
        require(id == null || calendars.any { it.id == id })
        return buildMap {
            for (event in events) if (event.importId == id) put(event.id, event.categories)
        }
    }

    fun editCategories(
        id: Long?, expected: Map<Long, List<String>>, changes: Map<Long, List<String>>, hiddenCategories: Set<String>,
    ): VaultData {
        val current = categorySnapshot(id)
        require(current == expected && changes.isNotEmpty() && current.keys.containsAll(changes.keys))
        val hidden = hiddenCategories.toSet()
        require(id != null || hidden.isEmpty())
        require(hidden.size <= 10_000 && hidden.all { it.trim() == it && '\u0000' !in it })
        val edited = events.map { event ->
            if (event.importId != id) return@map event
            val labels = changes[event.id]?.toList() ?: return@map event
            require(labels.validCategoryLabels())
            event.copy(categories = Collections.unmodifiableList(labels))
        }
        val result = copy(events = Collections.unmodifiableList(edited))
        if (id == null) return result
        val calendar = calendars.single { it.id == id }
        return result.updateCalendar(calendar.copy(hiddenCategories = hidden))
    }

    // Null is the built-in Personal collection. Move the original records, never copies
    // of expanded occurrences or of visible events with an inherited color applied.
    fun mergeCalendars(from: Long?, into: Long?, removeSource: Boolean, expected: Int): VaultData {
        require(from != into && expected > 0)
        require(from != null || !removeSource)
        require(from == null || calendars.any { it.id == from })
        require(into == null || calendars.any { it.id == into })
        require(events.count { it.importId == from } == expected)
        val moved = events.map { if (it.importId == from) it.copy(importId = into) else it }
        val sources = if (removeSource) calendars.filterNot { it.id == from } else calendars
        return copy(events = Collections.unmodifiableList(moved), calendars = Collections.unmodifiableList(sources))
    }

    fun removeCalendar(id: Long): VaultData {
        val remaining = calendars.filterNot { it.id == id }
        require(remaining.size < calendars.size)
        return copy(calendars = Collections.unmodifiableList(remaining),
            events = Collections.unmodifiableList(events.filterNot { it.importId == id }))
    }
}

private fun List<Int>.reminderSnapshot(allDay: Boolean): List<Int> {
    val copy = toList()
    val minimum = if (allDay) -1439 else 0
    require(copy.size <= MAX_REMINDERS && copy.all { it >= minimum } && copy.distinct().size == copy.size)
    return Collections.unmodifiableList(copy)
}

private fun VaultCalendar.snapshot(): VaultCalendar {
    require(name.isNotBlank() && id > 0L)
    return copy(timedReminders = timedReminders.reminderSnapshot(false),
        allDayReminders = allDayReminders.reminderSnapshot(true),
        hiddenCategories = Collections.unmodifiableSet(hiddenCategories.toSet()))
}

internal fun Event.snapshot(): Event {
    require(encrypted)
    return copy(reminders = reminders.reminderSnapshot(allDay),
        excludedDates = Collections.unmodifiableList(excludedDates.toList()),
        attachments = Collections.unmodifiableList(attachments.toList()),
        categories = Collections.unmodifiableList(categories.toList()))
}
