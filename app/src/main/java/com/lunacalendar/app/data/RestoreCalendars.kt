package com.lunacalendar.app.data

import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.RestoreOptions
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.BackupCalendar
import com.lunacalendar.core.CalendarBackup
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.vault.VaultCalendar

internal class AmbiguousRestoreException : Exception()

internal data class RestorePlan(val calendars: List<PlannedCalendar>, val skippedEvents: Int)

internal data class PlannedCalendar(
    val group: BackupCalendar, val destination: EventStorage, val events: List<Event>,
    val device: DeviceCalendar? = null, val vault: VaultCalendar? = null,
)

// Resolve all matches before writing. IDs in a portable backup belong to another installation
// and a calendar created during this import cannot be another group's target.
internal fun AppGraph.planRestore(
    backup: CalendarBackup, options: RestoreOptions, prefs: Preferences, active: () -> Boolean,
): RestorePlan {
    require(options.calendars.isNotEmpty() && options.calendars.all { it in backup.calendars.indices })
    val systemByName by lazy {
        system.calendarsWithDefault().filter { it.managed && it.writable && !it.isAccount }.groupBy { it.name }
    }
    val privateByName by lazy { privateCalendars.calendars().groupBy { it.name } }
    val vaultByName by lazy { vault.calendars().groupBy { it.name } }
    val vaultEvents by lazy { vault.events().groupBy { it.importId } }
    val used = mutableSetOf<Pair<EventStorage, Long?>>()
    val plan = mutableListOf<PlannedCalendar>()
    var skipped = 0
    for ((index, group) in backup.calendars.withIndex()) {
        if (index !in options.calendars) continue
        val destination = options.target.destination(group.storage)
        check(active() && (destination != EventStorage.ENCRYPTED || vault.isOpen))
        val excluded = options.excludedEvents[index].orEmpty()
        val selected = group.events.filterIndexed { position, _ -> position !in excluded }
        require(selected.isNotEmpty() || group.events.isEmpty())
        val item = PlannedCalendar(group, destination, selected)
        val match = if (!options.mergeMatchingCalendars || group.holidayCountry != null || destination != group.storage) {
            null
        } else when (destination) {
            EventStorage.SYSTEM -> systemByName[group.name].unique()?.let { item.copy(device = it) }
            EventStorage.PRIVATE -> privateByName[group.name].unique()?.let { item.copy(device = it) }
            // Ungrouped Personal is independent of any named calendar called Personal.
            EventStorage.ENCRYPTED -> if (group.vaultCalendar == null) item
                else vaultByName[group.name].unique()?.let { item.copy(vault = it) }
        }
        if (match == null) {
            plan.add(item)
            continue
        }
        val device = match.device
        if (!used.add(destination to (device?.id ?: match.vault?.id))) throw AmbiguousRestoreException()
        if (selected.isEmpty()) continue
        val existing = when {
            device == null -> vaultEvents[match.vault?.id].orEmpty()
            device.isPrivate -> privateCalendars.exportEvents(device.id)
            else -> systemEvents(device.id, prefs)
        }
        val pending = eventsToRestore(selected, existing, backup.files, options.attachments && backup.files.isNotEmpty(),
            active, attachments::read)
        skipped += selected.size - pending.size
        if (pending.isNotEmpty()) plan.add(match.copy(events = pending))
    }
    return RestorePlan(plan, skipped)
}

private fun <T> List<T>?.unique(): T? {
    if (this != null && size > 1) throw AmbiguousRestoreException()
    return this?.singleOrNull()
}
