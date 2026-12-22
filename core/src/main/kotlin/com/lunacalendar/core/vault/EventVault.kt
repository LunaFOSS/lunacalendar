package com.lunacalendar.core.vault

import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.validRepeat
import com.lunacalendar.core.nextReminders
import java.io.File
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.Collections

class VaultAuthenticationException : GeneralSecurityException()

data class VaultRestoreGroup(
    val calendar: VaultCalendar?,
    val events: List<Event>,
    // Only a snapshot from the unlocked destination vault may select an existing calendar.
    val existing: VaultCalendar? = null,
)

class EventVault(
    file: File,
    private val onCommit: ((List<Event>) -> Unit)? = null,
) {
    private val storage = VaultFile(file)
    private val operations = Any()
    private val state = Any()
    @Volatile private var generation = 0L
    private var session: Session? = null

    private class Session(val key: VaultKey, val data: VaultData, val revision: ByteArray)

    val isOpen: Boolean get() = synchronized(state) { session != null }

    fun exists(): Boolean = storage.exists()

    fun lock() = synchronized(state) {
        generation++
        session?.key?.close()
        session = null
    }

    /** Invalidate worker tickets before waiting for an in-progress vault operation. */
    fun destroy() {
        lock()
        synchronized(operations) {
            lock()
            storage.delete()
        }
    }

    fun create(password: CharArray, active: () -> Boolean = { true }) = operation(password) { ticket ->
        check(active() && !isOpen && !exists())
        VaultKey.derive(password).use { key ->
            write(ticket, key, VaultData(), null, active)
        }
    }

    fun unlock(password: CharArray, active: () -> Boolean = { true }) = operation(password) { ticket ->
        check(active() && !isOpen)
        storage.read(password) { key, data, revision ->
            check(active())
            synchronized(state) {
                check(ticket == generation)
                session = Session(key.copy(), data, revision)
            }
        }
    }

    fun changePassword(current: CharArray, replacement: CharArray) = operation(current, replacement) { ticket ->
        val previous = opened()
        VaultKey.derive(current, previous.key.salt).use { candidate ->
            synchronized(state) {
                check(ticket == generation)
                if (!MessageDigest.isEqual(previous.key.bytes, candidate.bytes)) throw VaultAuthenticationException()
            }
        }
        VaultKey.derive(replacement).use { key ->
            write(ticket, key, previous.data, previous.revision)
        }
    }

    fun events(): List<Event> = opened().data.events

    fun calendars(): List<VaultCalendar> = opened().data.calendars

    fun visibleEvents(): List<Event> = opened().data.visibleEvents(resolveColors = true)

    fun categorySnapshot(id: Long?): Map<Long, List<String>> {
        val ticket = generation
        return opened().data.categorySnapshot(id).also { check(ticket == generation) }
    }

    fun sealDraft(initial: Event, draft: Event): ByteArray {
        val ticket = generation
        opened().data.checkDraft(initial, draft)
        return currentKey(ticket).use { it.sealDraft(initial, draft) }
    }

    fun openDraft(bytes: ByteArray): Pair<Event, Event> {
        val ticket = generation
        return currentKey(ticket).use { it.openDraft(bytes) }.also { (initial, draft) ->
            opened().data.checkDraft(initial, draft)
            check(ticket == generation)
        }
    }

    fun save(event: Event): Event {
        val saved = insertOrUpdate(event).events
        return if (event.id == 0L) saved.last() else saved.first { it.id == event.id }
    }

    fun delete(id: Long) { remove(id) }

    fun reminderTimes(limit: Int): List<Long> = opened().data.plan(limit)

    fun commitAndPlanReminders(event: Event, delete: Boolean, limit: Int): List<Long>? {
        require(event.encrypted)
        val committed = if (delete) remove(event.id, event) else insertOrUpdate(event)
        return committed.planAfterCommit(limit)
    }

    // A split must become visible in one vault revision and produce one alarm plan.
    fun replaceSeriesAndPlanReminders(original: Event, replacements: List<Event>, limit: Int): List<Long>? =
        update { data ->
            require(original.repeat != Repeat.NONE && original.editable && replacements.size <= 2)
            val events = data.events.toMutableList()
            val index = events.indexOf(original)
            require(index >= 0)
            var next = data.nextId
            if (replacements.isEmpty()) events.removeAt(index)
            for ((position, event) in replacements.withIndex()) {
                require(event.importId == original.importId && event.editable && event.validRepeat() && event.end > event.start)
                val saved = event.snapshot()
                if (position == 0) {
                    require(saved.id == original.id)
                    events[index] = saved
                } else {
                    require(saved.id == 0L)
                    events.add(saved.copy(id = next))
                    next = Math.incrementExact(next)
                }
            }
            data.copy(nextId = next, events = Collections.unmodifiableList(events))
        }.planAfterCommit(limit)

    fun importCalendarAndPlanReminders(calendar: VaultCalendar, events: List<Event>, limit: Int): List<Long>? =
        update { it.appendEvents(calendar, events) }.planAfterCommit(limit)

    fun updateCalendarAndPlanReminders(calendar: VaultCalendar, limit: Int): List<Long>? =
        update { it.updateCalendar(calendar) }.planAfterCommit(limit)

    fun editCategoriesAndPlanReminders(
        id: Long?, expected: Map<Long, List<String>>, changes: Map<Long, List<String>>,
        hiddenCategories: Set<String>, limit: Int,
    ): List<Long>? = update { it.editCategories(id, expected, changes, hiddenCategories) }.planAfterCommit(limit)

    fun mergeCalendarsAndPlanReminders(
        from: Long?, into: Long?, removeSource: Boolean, expected: Int, limit: Int,
    ): List<Long>? = update { it.mergeCalendars(from, into, removeSource, expected) }.planAfterCommit(limit)

    fun removeCalendarAndPlanReminders(id: Long, limit: Int): List<Long>? =
        update { it.removeCalendar(id) }.planAfterCommit(limit)

    // Report the allocated records from the committed snapshot. Reading the live
    // session after a successful write can fail if the user just locked it.
    fun receiveConversion(
        calendar: VaultCalendar?, events: List<Event>, limit: Int, stored: (List<Event>) -> Unit,
    ): List<Long>? {
        val drafts = events.toList()
        val committed = update { it.appendEvents(calendar, drafts) }
        stored(committed.events.takeLast(drafts.size))
        return committed.planAfterCommit(limit)
    }

    fun undoConvertedEvents(expected: List<Event>, limit: Int): List<Long>? =
        update { it.undoConvertedEvents(expected) }.planAfterCommit(limit)

    // Verify all reviewed records, including hidden entries. A single occurrence
    // can leave a changed series behind. A whole calendar can be removed or emptied.
    fun removeConverted(
        calendarId: Long?, expected: List<Event>, wholeCalendar: Boolean, remaining: Event?, limit: Int,
        removeSource: Boolean = calendarId != null && wholeCalendar,
    ): List<Long>? = update { data ->
        require(!removeSource || (wholeCalendar && calendarId != null))
        require(expected.isNotEmpty() && expected.all { it.encrypted && it.importId == calendarId })
        if (wholeCalendar) {
            require(remaining == null)
            check(data.events.filter { it.importId == calendarId } == expected)
            if (removeSource) data.removeCalendar(checkNotNull(calendarId))
            else data.copy(events = Collections.unmodifiableList(data.events.filter { it.importId != calendarId }))
        } else {
            val original = expected.single()
            val rows = data.events.toMutableList()
            val index = rows.indexOf(original)
            check(index >= 0)
            if (remaining == null) rows.removeAt(index)
            else {
                require(original.repeat != Repeat.NONE && remaining.id == original.id &&
                    remaining.importId == calendarId && remaining.editable && remaining.validRepeat())
                rows[index] = remaining.snapshot()
            }
            data.copy(events = Collections.unmodifiableList(rows))
        }
    }.planAfterCommit(limit)

    // Restore every encrypted group in one write. IDs from the source file are never reused.
    fun restoreAndPlanReminders(groups: List<VaultRestoreGroup>, limit: Int): List<Long>? =
        update { data ->
            var next = data.nextId
            var nextCalendar = data.nextCalendarId
            val calendars = data.calendars.toMutableList()
            val events = data.events.toMutableList()
            for ((source, entries, existing) in groups) {
                val id = when {
                    existing != null -> {
                        require(source?.name == existing.name)
                        check(existing in data.calendars)
                        existing.id
                    }
                    source == null -> null
                    else -> {
                        calendars.add(source.copy(id = nextCalendar))
                        nextCalendar.also { nextCalendar = Math.incrementExact(it) }
                    }
                }
                for (event in entries) {
                    require(event.encrypted && event.importId == null && event.id == 0L)
                    events.add(event.copy(id = next, importId = id))
                    next = Math.incrementExact(next)
                }
            }
            VaultData(next, events, nextCalendar, calendars).snapshot()
        }.planAfterCommit(limit)

    private fun VaultData.plan(limit: Int) =
        nextReminders(visibleEvents(resolveColors = false), Instant.now(), ZoneId.systemDefault(), limit)

    // A rename can finish after lock. Plan from that committed snapshot without reopening
    // the session or turning an alarm failure into a retryable write.
    private fun VaultData.planAfterCommit(limit: Int): List<Long>? = try {
        plan(limit)
    } catch (_: RuntimeException) {
        null
    }

    private fun insertOrUpdate(event: Event): VaultData = update { data ->
        data.checkCalendar(event)
        val events = data.events.toMutableList()
        val saved = event.snapshot()
        val inserted = saved.id == 0L
        val result = if (inserted) saved.copy(id = data.nextId) else saved
        if (inserted) {
            events.add(result)
        } else {
            val index = events.indexOfFirst { it.id == saved.id }
            require(index >= 0 && events[index].importId == result.importId)
            events[index] = result
        }
        val nextId = if (inserted) Math.incrementExact(data.nextId) else data.nextId
        data.copy(nextId = nextId, events = Collections.unmodifiableList(events))
    }

    private fun remove(id: Long, event: Event? = null): VaultData = update { data ->
        val events = data.events.toMutableList()
        val index = events.indexOfFirst { it.id == id }
        require(index >= 0 && (event == null || events[index].importId == event.importId))
        events.removeAt(index)
        data.copy(events = Collections.unmodifiableList(events))
    }

    private fun opened(): Session = synchronized(state) { checkNotNull(session) }

    private fun currentKey(ticket: Long) = synchronized(state) {
        check(ticket == generation)
        checkNotNull(session).key.copy()
    }

    private inline fun update(change: (VaultData) -> VaultData): VaultData = operation { ticket ->
        val previous = opened()
        val data = change(previous.data)
        currentKey(ticket).use { write(ticket, it, data, previous.revision) }
        data
    }

    private fun write(
        ticket: Long,
        key: VaultKey,
        data: VaultData,
        previous: ByteArray?,
        active: () -> Boolean = { true },
    ) {
        val revision = storage.write(key, data, previous) { check(active() && ticket == generation) }
        synchronized(state) {
            // A rename in progress may finish after lock. It must never reopen the vault.
            if (ticket == generation) {
                session?.key?.close()
                session = Session(key.copy(), data, revision)
            }
        }
        // Publish from the committed data, even if locking raced the rename. A failed
        // secondary index must never turn a successful save into a retryable mutation.
        if (onCommit != null) try {
            onCommit(data.visibleEvents(resolveColors = true))
        } catch (_: Exception) {
            // Consumers rebuild from the next authenticated snapshot.
        }
    }

    // Only workers queue here. Lock never waits for disk access or key derivation.
    private inline fun <T> operation(vararg passwords: CharArray, action: (Long) -> T): T {
        val ticket = generation
        try {
            return synchronized(operations) {
                check(ticket == generation)
                action(ticket)
            }
        } finally {
            passwords.forEach { it.fill('\u0000') }
        }
    }
}
