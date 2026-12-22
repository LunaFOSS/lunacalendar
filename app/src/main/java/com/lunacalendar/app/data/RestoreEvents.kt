package com.lunacalendar.app.data

import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event
import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException

private fun Event.restoreKey(includeAttachments: Boolean) = copy(
    id = 0, calendarId = 0, importId = null, reminders = reminders.sorted(),
    attachments = if (includeAttachments) attachments.map { it.copy(id = "", key = "") } else emptyList(),
)

internal fun eventsToRestore(
    selected: List<Event>, existing: List<Event>, files: Map<String, ByteArray>, includeAttachments: Boolean,
    active: () -> Boolean, readAttachment: (Attachment) -> ByteArray,
): List<Event> {
    check(active())
    if (selected.isEmpty() || existing.isEmpty()) return selected

    // Only backup buffers are retained. Equal bytes share an index even across different file IDs.
    val contents = sortedMapOf<ByteBuffer, Int>()
    val pending = mutableMapOf<Event, MutableMap<List<Int>, ArrayDeque<Int>>>()
    selected.forEachIndexed { position, event ->
        check(active())
        val variants = pending.getOrPut(event.restoreKey(includeAttachments)) { mutableMapOf() }
        val ids = if (includeAttachments) event.attachments.map { file ->
            check(active())
            contents.getOrPut(ByteBuffer.wrap(files.getValue(file.id))) { contents.size }
        } else emptyList()
        variants.getOrPut(ids) { ArrayDeque() }.addLast(position)
    }

    fun localContents(event: Event): List<Int>? {
        if (!includeAttachments) return emptyList()
        return event.attachments.map { file ->
            check(active())
            val bytes = readForComparison(file, readAttachment) ?: return null
            try {
                check(active())
                contents[ByteBuffer.wrap(bytes)] ?: return null
            } finally {
                bytes.fill(0)
            }
        }
    }

    // Each local copy accounts for just one selection, including identical events in the same backup.
    val matched = BooleanArray(selected.size)
    for (event in existing) {
        check(active())
        val key = event.restoreKey(includeAttachments)
        val variants = pending[key] ?: continue
        val ids = localContents(event) ?: continue
        val positions = variants[ids] ?: continue
        matched[positions.removeFirst()] = true
        if (positions.isEmpty()) variants.remove(ids)
        if (variants.isEmpty()) pending.remove(key)
        if (pending.isEmpty()) break
    }
    check(active())
    return selected.filterIndexed { index, _ -> !matched[index] }
}

// A missing or damaged local file cannot stand in for a recoverable copy in the backup.
private fun readForComparison(file: Attachment, read: (Attachment) -> ByteArray): ByteArray? = try {
    read(file)
} catch (_: IOException) {
    null
} catch (_: GeneralSecurityException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
