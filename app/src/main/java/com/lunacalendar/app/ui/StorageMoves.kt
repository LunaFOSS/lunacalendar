package com.lunacalendar.app.ui

import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.data.*
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.UnsupportedCalendarExportException
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.SeriesScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal class StorageMoves(
    private val graph: AppGraph, private val state: MutableStateFlow<CalendarState>,
    private val scope: CoroutineScope, private val refresh: () -> Unit,
) {
    private var current: CalendarState
        get() = state.value
        set(value) { state.value = value }
    @Volatile private var generation = 0L
    private var preview: ConversionPreview? = null

    fun clear() {
        generation++
        preview = null
        current = current.copy(storageChange = null)
    }

    fun cancel() {
        if (!current.calendarBusy) clear()
    }

    fun open(source: CalendarSource? = null) {
        val before = current
        if (before.storageChange != null || before.prompt != null || before.working || before.calendarBusy) return
        val editor = before.editor
        if (source == null) {
            if (editor == null || editor.busy || !editor.original.editable || editor.original.id == 0L) return
            if (editor.draft != editor.original) {
                current = before.copy(message = "Save edits before changing storage.")
                return
            }
        } else if (editor != null) return
        val from = before.storageCalendar(source ?: checkNotNull(editor).original.source) ?: return
        val ticket = ++generation
        current = before.copy(storageChange = StorageChange(from.key, source != null,
            if (editor?.series == null) SeriesScope.ALL else SeriesScope.THIS))
        scope.launch {
            try {
                val input = withContext(Dispatchers.IO) { graph.reviewConversion(from, editor, before.preferences) }
                if (generation != ticket) return@launch
                val plans = graph.exports.load().filter { it.enabled }
                if (generation != ticket) return@launch
                fun Collection<ExportPlan>.sources() = buildSet {
                    for (plan in this@sources) for (type in EventStorage.entries) {
                        for (id in plan.calendarIds(type)) add(CalendarSource(id, type == EventStorage.ENCRYPTED))
                    }
                }
                val scheduled = plans.sources()
                preview = input
                current = current.copy(storageChange = current.storageChange?.copy(
                    count = input.records.size, scheduledDestinations = scheduled,
                    plaintextDestinations = plans.filter { it.format == TransferFile.ICS || it.format == TransferFile.PLAIN }.sources(),
                    pausesExports = input.wholeCalendar && from.removable && from.key in scheduled,
                    error = if (input.records.isEmpty()) "This calendar is empty." else null))
            } catch (failure: Exception) {
                ensureActive()
                if (generation != ticket) return@launch
                val message = if (failure is UnsupportedCalendarExportException) failure.message else null
                current = current.copy(storageChange = current.storageChange?.copy(
                    error = message ?: "Could not read all event details. Reopen and try again."))
            }
        }
    }

    private fun update(transform: (StorageChange) -> StorageChange) {
        val change = current.storageChange ?: return
        if (!current.calendarBusy && !current.working && current.prompt == null && change.error == null)
            current = current.copy(storageChange = transform(change))
    }

    fun select(target: EventStorage) = update {
        if (target != it.source.storage && target != it.target) it.copy(target = target, destination = null) else it
    }

    fun destination(id: Long) = update { it.copy(destination = id) }

    fun scope(value: SeriesScope) = update { if (current.editor?.series != null) it.copy(scope = value) else it }

    fun confirm() {
        val before = current
        val change = before.storageChange ?: return
        val target = change.target ?: return
        val input = preview ?: return
        if (before.prompt != null || before.working || before.loading || before.calendarBusy || change.error != null ||
            (change.count ?: 0) < 1 ||
            target == change.source.storage || (target == EventStorage.SYSTEM && !before.calendarAccess) ||
            (target == EventStorage.ENCRYPTED && !before.unlocked)) return
        if (input.from != before.storageCalendar(change.source)) {
            current = before.copy(storageChange = change.copy(error = "Calendar changed. Reopen and try again."))
            return
        }
        val editor = before.editor
        if (!change.wholeCalendar && (editor == null || editor.draft != editor.original ||
            editor.original.source != change.source || editor.original.firstDay != input.selected ||
            editor.original.id != input.records.single().id)) return
        val calendar = before.moveDestination(change)
        if (!change.wholeCalendar && calendar == null) return
        val name = calendar?.name ?: before.destinationName(change, input.from.name)
        val ticket = generation
        current = before.copy(calendarBusy = true)
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO + NonCancellable) {
                    graph.convertStorage(input, change.scope, target, calendar, name) { ticket == generation }
                }
                val filters = current.filters
                val ids = filters.calendars
                val selected = if (ids != null && change.wholeCalendar && change.source in ids &&
                    (current.unlocked || !result.destination.encrypted)) {
                    filters.copy(calendars = ids - change.source + result.destination)
                } else filters
                clear()
                current = current.copy(editor = null, preferences = result.preferences, schedule = emptyMap(),
                    filters = selected, message = result.warning ?: "Moved to ${target.label}",
                    requestImportNotifications = result.hasReminders)
            } catch (failure: Exception) {
                ensureActive()
                val issue = when (failure) {
                    is CheckBothCalendars -> "Move interrupted. Check both calendars before retrying."
                    is UnsupportedCalendarExportException -> failure.message
                    else -> null
                } ?: "Could not move events. Reopen and try again."
                if (generation == ticket) current = current.copy(storageChange = change.copy(error = issue))
                else current = current.copy(message = issue)
            } finally {
                current = current.copy(calendarBusy = false)
                refresh()
            }
        }
    }
}
