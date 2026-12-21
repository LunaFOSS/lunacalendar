package com.lunacalendar.app.ui

import android.net.Uri
import android.provider.DocumentsContract
import com.lunacalendar.app.data.ExportIssue
import com.lunacalendar.app.data.ExportScheduler
import com.lunacalendar.app.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal data class ScheduleScreenState(
    val plans: List<ExportPlan> = emptyList(),
    val draft: ExportPlan? = null,
    val running: Set<String> = emptySet(),
    val busy: Boolean = false,
)

// Only IDs, folder and timing survive a trip through the document picker. Password fields
// live in the editor composition and the picker cannot commit a schedule by itself.
internal class ExportScheduleUi(
    private val scheduler: ExportScheduler,
    private val state: StateFlow<CalendarState>,
    private val scope: CoroutineScope,
    private val unlock: () -> Unit,
    private val message: (String) -> Unit,
) {
    private val mutable = MutableStateFlow<ScheduleScreenState?>(null)
    val screen = mutable.asStateFlow()
    private var observing: Job? = null
    private var pending: (() -> Unit)? = null
    private var picking: String? = null
    val visible get() = mutable.value != null

    fun open(options: ExportOptions? = null) {
        if (visible || state.value.calendarBusy || state.value.working) return
        mutable.value = ScheduleScreenState(draft = options?.let { ExportPlan(options = it) })
        observing = scope.launch {
            scheduler.status.collect { status ->
                mutable.update { it?.copy(plans = status.plans, running = status.running) }
            }
        }
        perform { scheduler.load() }
    }

    fun close() {
        val current = mutable.value ?: return
        if (current.busy) return
        cancelPending()
        picking = null
        if (current.draft == null) {
            observing?.cancel()
            mutable.value = null
        } else mutable.value = current.copy(draft = null)
    }

    fun newPlan() {
        val options = state.value.defaultExportOptions()
        mutable.update { it?.copy(draft = ExportPlan(options = options)) }
    }

    fun change(plan: ExportPlan) {
        val page = mutable.value ?: return
        if (!page.busy && page.draft?.id == plan.id) mutable.value = page.copy(draft = plan)
    }

    fun beginFolder(): Boolean {
        val page = mutable.value ?: return false
        if (page.busy || picking != null) return false
        picking = page.draft?.id ?: return false
        return true
    }

    fun folder(uri: Uri?) {
        val id = picking ?: return
        picking = null
        val draft = mutable.value?.draft ?: return
        if (uri == null || draft.id != id) return
        if (uri.scheme != "content" || !DocumentsContract.isTreeUri(uri)) {
            message("Choose a folder")
            return
        }
        change(draft.copy(folder = uri.toString()))
    }

    fun cancelPending() { pending = null }

    fun unlocked() {
        val resume = pending
        pending = null
        resume?.invoke()
    }

    private fun authorized(plan: ExportPlan, action: () -> Unit) {
        if (!plan.needsVault || state.value.unlocked) action()
        else if (state.value.vaultExists) {
            pending = action
            unlock()
        }
    }

    fun edit(plan: ExportPlan) = authorized(plan) { mutable.update { it?.copy(draft = plan) } }
    fun delete(plan: ExportPlan) = perform { scheduler.delete(plan.id) }

    fun enabled(plan: ExportPlan, value: Boolean) {
        val action = { perform { scheduler.enabled(plan.id, value) } }
        if (value) authorized(plan, action) else action()
    }

    fun runNow(plan: ExportPlan) = authorized(plan) {
        perform { message(scheduler.runNow(plan.id, plan) ?: "Export saved") }
    }

    fun save(password: CharArray?, confirmPlain: Boolean) {
        val page = mutable.value
        val draft = page?.draft
        if (draft == null || page.busy) {
            password?.fill('\u0000')
            return
        }
        perform {
            try {
                val current = state.value
                if (draft.needsVault && !current.unlocked) throw ExportIssue("Unlock encrypted events")
                // Freeze the calendars shown at consent time. New calendars must be added explicitly.
                val options = draft.options
                val system = current.exportSystemIds
                val encrypted = current.exportEncryptedIds
                val privateIds = current.exportPrivateIds
                val selected = if (draft.format == TransferFile.SETTINGS)
                    ExportOptions(TransferFile.SETTINGS, emptySet(), emptySet(), false)
                else options.copy(system = options.system ?: system, encryptedCalendars = options.encryptedCalendars ?: encrypted,
                    privateCalendars = options.privateCalendars ?: privateIds)
                if (draft.format != TransferFile.SETTINGS && (
                    !selected.hasSources ||
                    selected.includesSystem && (!current.calendarAccess || system.isEmpty() || !system.containsAll(selected.system.orEmpty())) ||
                    !privateIds.containsAll(selected.privateCalendars.orEmpty()) ||
                    !current.holidayCountries.containsAll(selected.holidayCountries) ||
                    !encrypted.containsAll(selected.encryptedCalendars.orEmpty())
                )) throw ExportIssue("Check selected calendars")
                scheduler.save(draft.copy(options = selected), password, confirmPlain)
                mutable.update { it?.copy(draft = null) }
                message("Schedule saved")
            } finally { password?.fill('\u0000') }
        }
    }

    private fun perform(action: suspend () -> Unit) {
        val page = mutable.value ?: return
        if (page.busy) return
        mutable.value = page.copy(busy = true)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                action()
            } catch (failure: Exception) {
                ensureActive()
                message((failure as? ExportIssue)?.reason ?: "Could not update export schedule")
            } finally {
                mutable.update { it?.copy(busy = false) }
            }
        }
    }
}
