package com.lunacalendar.app.model

import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.PRIVATE_CALENDAR_ID

data class MergeSelection(val source: CalendarSource? = null, val keepSource: Boolean = false)

internal data class MergeChoice(
    val source: CalendarSource,
    val name: String,
    val color: Int?,
    val removable: Boolean,
    val hasSource: Boolean = true,
    val visible: Boolean = true,
)

internal data class CalendarMerge(
    val from: CalendarSource, val into: CalendarSource, val removeSource: Boolean, val count: Int,
) {
    val changesStorage get() = from.storage != into.storage

    init {
        require(from != into && count > 0)
        require(!removeSource || from.id != 0L && from.id != PRIVATE_CALENDAR_ID)
    }
}

internal fun CalendarState.mergeChoices(): List<MergeChoice> = buildList {
    for (group in listOf(calendars.takeIf { calendarAccess }.orEmpty(), privateCalendars)) {
        for (item in group.filter { it.writable }) {
            add(MergeChoice(CalendarSource(item.id, false), item.name,
                preferences.calendarRules[item.id]?.color ?: item.color, item.imported,
                item.eventCount != 0, item.id !in preferences.hiddenCalendars))
        }
    }
    if (unlocked) {
        add(MergeChoice(CalendarSource(0L, true), "Personal", null, false, 0L in encryptedCategoryCounts))
        for (item in encryptedCalendars) {
            add(MergeChoice(CalendarSource(item.id, true), item.name, item.color, true,
                item.id in encryptedCategoryCounts, item.visible))
        }
    }
}

// Provider alarms are already linked by event ID. Re-key only the app-managed reminders.
internal fun Preferences.afterMerge(merge: CalendarMerge, moved: Set<Long>): Preferences {
    require(!merge.changesStorage)
    if (merge.from.encrypted) return this
    val prefix = "${merge.from.id}:"
    val reminders = extraReminders.toMutableMap()
    for ((key, times) in extraReminders) {
        if (!key.startsWith(prefix)) continue
        val id = key.removePrefix(prefix).toLongOrNull() ?: continue
        if (id in moved) {
            reminders.remove(key)
            reminders["${merge.into.id}:$id"] = times
        }
    }
    val updated = copy(extraReminders = reminders)
    return if (merge.removeSource) updated.withoutCalendar(merge.from.id) else updated
}

internal fun ExportPlan.calendarIds(storage: EventStorage): Set<Long> =
    if (format == TransferFile.SETTINGS) emptySet()
    else when (storage) {
        EventStorage.SYSTEM -> options.system
        EventStorage.PRIVATE -> options.privateCalendars
        EventStorage.ENCRYPTED -> options.encryptedCalendars
    }.orEmpty()

internal fun ExportPlan.afterMerge(merge: CalendarMerge): ExportPlan {
    val src = merge.from
    val ids = calendarIds(src.storage)
    if (!merge.removeSource || src.id !in ids) return this
    // The user did not authorize exporting the whole destination calendar.
    if (merge.into.id !in calendarIds(merge.into.storage)) return copy(enabled = false, issue = "Calendar merged. Review selection.")
    val selected = ids - src.id
    return copy(options = when (src.storage) {
        EventStorage.SYSTEM -> options.copy(system = selected)
        EventStorage.PRIVATE -> options.copy(privateCalendars = selected)
        EventStorage.ENCRYPTED -> options.copy(encryptedCalendars = selected)
    })
}
