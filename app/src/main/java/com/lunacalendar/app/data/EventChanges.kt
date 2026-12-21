package com.lunacalendar.app.data

import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.model.Editor
import com.lunacalendar.app.model.reminderKey
import com.lunacalendar.app.storage.AttachmentStore
import com.lunacalendar.app.storage.needsLocalReminders
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event
import com.lunacalendar.core.SeriesScope
import com.lunacalendar.core.changeSeries
import com.lunacalendar.core.vault.EventVault

internal data class EventChanges(
    val retainedFiles: Set<Attachment>,
    val localReminders: Map<String, List<Int>>,
    val scheduled: Boolean,
)

// Each event owns its files. Splitting a series must let either side remove its copy safely.
internal fun AttachmentStore.duplicate(file: Attachment): Attachment {
    val bytes = read(file)
    return try {
        store(file.name, file.type, bytes.inputStream())
    } finally {
        bytes.fill(0)
    }
}

internal fun AppGraph.writeChanges(
    editor: Editor, event: Event, delete: Boolean, scope: SeriesScope, wasLocal: Boolean, providerLimit: Int,
    store: EventVault, active: () -> Boolean,
): EventChanges {
    val original = editor.series ?: editor.original.takeIf { it.id != 0L }
    val update = event.takeUnless { delete }
    val changes = editor.series?.changeSeries(editor.original.firstDay, update, scope) ?: listOfNotNull(update)
    val copies = mutableListOf<Attachment>()
    val ids = mutableSetOf<String>()
    var committed = false
    try {
        val records = changes.map { entry ->
            if (entry.attachments.isEmpty()) entry else entry.copy(attachments = entry.attachments.map {
                if (ids.add(it.id)) it else attachments.duplicate(it).also(copies::add)
            })
        }
        val files = records.flatMap { it.attachments }.toSet()
        if (event.encrypted) {
            val scheduled = reminders.replace { limit ->
                check(active())
                if (editor.series != null) store.replaceSeriesAndPlanReminders(editor.series, records, limit)
                else store.commitAndPlanReminders(event, delete, limit)
            }
            committed = true
            return EventChanges(files, emptyMap(), scheduled)
        }
        if (event.isPrivate) {
            when {
                editor.series != null -> privateCalendars.replaceSeries(editor.series, records)
                delete -> privateCalendars.delete(event.id, original)
                else -> privateCalendars.save(records.single(), original)
            }
            committed = true
            return EventChanges(files, emptyMap(), true)
        }
        // Each list has one scheduler. Compare against the provider's actual reminder rows.
        val before = if (wasLocal) original?.copy(reminders = emptyList()) else original
        val rows = records.map { if (it.needsLocalReminders(providerLimit)) it.copy(reminders = emptyList()) else it }
        val saved = when {
            editor.series != null -> system.replaceSeries(checkNotNull(before), rows)
            delete -> { system.delete(event.id, before); emptyList() }
            else -> listOf(system.save(rows.single(), before))
        }
        committed = true
        val local = buildMap {
            for ((index, entry) in records.withIndex()) {
                if (entry.needsLocalReminders(providerLimit)) put(saved[index].reminderKey, entry.reminders)
            }
        }
        return EventChanges(files, local, true)
    } finally {
        if (!committed) copies.forEach(attachments::remove)
    }
}
