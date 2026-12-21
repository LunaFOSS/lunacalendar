package com.lunacalendar.app.ui

import android.app.Application
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.canUseCalendar
import com.lunacalendar.app.data.CalendarDocument
import com.lunacalendar.app.data.CalendarRequest
import com.lunacalendar.app.data.CheckBothCalendars
import com.lunacalendar.app.data.PasswordStore
import com.lunacalendar.app.data.accountEditor
import com.lunacalendar.app.data.clearFiles
import com.lunacalendar.app.data.isCalendarType
import com.lunacalendar.app.data.mergeIntoCalendar
import com.lunacalendar.app.data.readCalendarDocument
import com.lunacalendar.app.data.readSchedule
import com.lunacalendar.app.data.writeChanges
import com.lunacalendar.app.data.writeDocument
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.AttachmentStore
import com.lunacalendar.app.storage.UnsupportedCalendarExportException
import com.lunacalendar.app.storage.UnsupportedCalendarMergeException
import com.lunacalendar.app.widget.*
import com.lunacalendar.core.*
import com.lunacalendar.core.vault.VaultAuthenticationException
import com.lunacalendar.core.vault.VaultCalendar
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class CalendarViewModel(
    application: Application, private val passwords: PasswordStore, private val widgetOnly: Boolean = false,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, (application as LunaApplication).graph.password)

    private val app = application as LunaApplication
    private val graph = app.graph
    // A configuration activity can coexist with the calendar in split screen. Its
    // authentication must not unlock, replace or close the main activity's session.
    private val vault = if (widgetOnly) graph.widgetReader() else graph.vault
    private var widgetRevision = 0L
    private var pendingWidget: WidgetTarget? = null
    private val mutable = MutableStateFlow(CalendarState(
        preferences = graph.settings.load(),
        calendarAccess = app.canUseCalendar(),
        deviceSecure = passwords.available(),
        passwordSaved = passwords.exists(),
        vaultExists = vault.exists(),
    ))
    val state = mutable.asStateFlow()
    private var current: CalendarState
        get() = mutable.value
        set(value) { mutable.value = value }

    val moves = StorageMoves(graph, mutable, viewModelScope) { refresh() }
    val schedules = ExportScheduleUi(graph.exports, state, viewModelScope, ::unlock, ::message)
    val transfers = CalendarTransfers(app, mutable, viewModelScope, ::unlock, ::setPreferences)

    private var listing: Job? = null
    private var opening: Job? = null
    private var calendarAlarms: Job? = null
    private var vaultWrite: Job? = null
    private var foreground = false
    private var watching = false
    private var pendingOpen: CalendarRequest.Open? = null
    private var pendingImport: CalendarImportOptions? = null
    private val sealedDrafts = ArrayDeque<ByteArray>()
    private var nextCredential = 0L
    private var enrollment: CharArray? = null
    private var credentialTimeout: Job? = null
    @Volatile private var session = 0L
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            graph.system.invalidateCategoryCounts()
            if (watching && !current.calendarBusy) {
                refresh(150)
                if (hasCalendarAlarms()) refreshCalendarAlarms(300)
            }
        }
    }

    fun resume() {
        foreground = true
        graph.system.invalidateCategoryCounts()
        val granted = app.canUseCalendar()
        val today = LocalDate.now()
        current = current.copy(
            today = today, date = if (current.date == current.today && current.editor == null) today else current.date,
            monthSelection = if (current.monthSelection == current.today && current.editor == null) today else current.monthSelection,
            vaultExists = vault.exists(), calendarAccess = granted,
            deviceSecure = passwords.available(), passwordSaved = passwords.exists(),
            calendars = if (granted) current.calendars else emptyList(),
            prompt = current.prompt.takeUnless { granted && it == Prompt.PERMISSION },
        )
        if (!granted) hideAccountEvents()
        watchCalendar(granted)
        refresh()
        if (!widgetOnly) {
            refreshCalendarAlarms()
            graph.widgets.refreshSoon()
            graph.exports.refreshSoon()
        }
        if (granted) pendingOpen?.let { pendingOpen = null; openUnencrypted(it.id, begin = it.begin) }
    }

    fun firstNotificationRequest(): Boolean {
        if (graph.settings.requestedNotifications) return false
        graph.settings.requestedNotifications = true
        return true
    }

    fun requestOnStart(): Boolean {
        if (current.calendarAccess || graph.settings.requestedAccess || current.prompt != null) return false
        graph.settings.requestedAccess = true
        return true
    }

    fun accessResult(explicit: Boolean) {
        if (app.canUseCalendar()) resume()
        else if (explicit || pendingOpen != null) prompt(Prompt.PERMISSION)
    }

    private fun watchCalendar(enable: Boolean) {
        if (enable == watching) return
        if (enable) {
            try {
                app.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
            } catch (_: SecurityException) {
                return
            }
        } else app.contentResolver.unregisterContentObserver(observer)
        watching = enable
    }

    fun background() {
        foreground = false
        watchCalendar(false)
        // Android's credential activity can cover this activity. It only starts from a locked session.
        if (current.credentialRequest == null || vault.isOpen) lock()
    }

    override fun onCleared() {
        watchCalendar(false)
        session++
        pendingImport = null
        transfers.clear()
        moves.clear()
        clearCredential()
        if (!widgetOnly) graph.exports.locked()
        vault.lock()
        sealedDrafts.forEach { it.fill(0) }
        sealedDrafts.clear()
        current = CalendarState()
    }

    private fun refresh(delayMs: Long = 0) {
        listing?.cancel()
        val request = current
        current = current.copy(loading = true)
        listing = viewModelScope.launch {
            if (delayMs > 0) delay(delayMs)
            try {
                if (widgetOnly) {
                    val (sources, accounts, local) = withContext(Dispatchers.IO) {
                        val system = if (request.calendarAccess) runCatching { graph.system.calendars() }.getOrDefault(emptyList()) else emptyList()
                        val accounts = if (request.calendarAccess && request.preferences.showAccountCalendars)
                            runCatching { graph.system.accountCalendars() }.getOrDefault(emptyList()) else emptyList()
                        Triple(system, accounts, graph.privateCalendars.calendars())
                    }
                    current = current.copy(calendars = sources, accountCalendars = accounts, privateCalendars = local, loading = false,
                        encryptedCalendars = if (current.unlocked) vault.calendars() else emptyList())
                    return@launch
                }
                val result = graph.readSchedule(request)
                ensureActive()
                val next = current.copy(calendars = result.calendars, privateCalendars = result.privateCalendars, schedule = result.days,
                    holidayCountries = result.holidayCountries,
                    accountCalendars = result.accountCalendars, accountsUnavailable = result.accountsUnavailable,
                    encryptedCalendars = result.encryptedCalendars, encryptedCategoryCounts = result.encryptedCategoryCounts,
                    loading = false, message = result.failure ?: current.message)
                val edit = next.editor
                current = if (edit != null && edit.draft.holidayKey == null && edit.draft.calendarId == -1L && next.systemTarget > 0 && !edit.busy) {
                    next.copy(editor = edit.copy(
                        original = next.assignCalendar(edit.original),
                        draft = next.assignCalendar(edit.draft),
                    ))
                } else next
            } catch (_: Exception) {
                ensureActive()
                current = current.copy(loading = false, message = "Could not load events")
            }
        }
    }

    private fun CalendarState.assignCalendar(event: Event): Event {
        if (event.calendarId != -1L) return event
        return if (event.reminders.isEmpty()) event.forCalendar(systemTarget, preferences.calendarRules)
            else event.copy(calendarId = systemTarget)
    }

    private fun hasCalendarAlarms() = current.preferences.extraReminders.isNotEmpty()

    private fun refreshCalendarAlarms(delayMs: Long = 0) {
        calendarAlarms?.cancel()
        calendarAlarms = viewModelScope.launch {
            if (delayMs > 0) delay(delayMs)
            try {
                withContext(Dispatchers.IO) { graph.calendarAlarms.refresh() }
            } catch (_: Exception) {
                ensureActive()
                message("Could not schedule calendar reminders")
            }
        }
    }

    fun retryCalendars() = refresh()

    suspend fun holidayRegions() = withContext(Dispatchers.IO) { graph.holidays.regions() }

    suspend fun holidayChoices(key: String, categories: Set<String>) = withContext(Dispatchers.IO) {
        graph.holidays.choices(key, categories)
    }

    private fun hideAccountEvents() {
        if (current.accountCalendars.isEmpty() && current.editor?.isAccount != true && !current.accountsUnavailable) return
        val ids = current.accountCalendars.mapTo(hashSetOf()) { it.id }
        val filters = current.filters
        val remaining = filters.calendars?.filterNotTo(linkedSetOf()) { !it.encrypted && it.id in ids }
        val selection = remaining?.takeUnless { it.isEmpty() && !filters.calendars.isNullOrEmpty() }
        current = current.copy(accountCalendars = emptyList(), accountsUnavailable = false,
            editor = current.editor?.takeUnless { it.isAccount }, filters = filters.copy(calendars = selection),
            schedule = current.schedule.mapValues { (_, events) -> events.filterNot { !it.encrypted && it.calendarId in ids } }
                .filterValues { it.isNotEmpty() })
    }

    fun setPreferences(value: Preferences) {
        val prior = current.preferences
        if (prior.showAccountCalendars && !value.showAccountCalendars) hideAccountEvents()
        if (prior.holidays != value.holidays) {
            val keys = value.holidays.filter { it.visible }.mapTo(hashSetOf()) { it.key }
            val filters = current.filters
            val remaining = filters.calendars?.filterTo(linkedSetOf()) { it.holidayKey == null || it.holidayKey in keys }
            val selected = remaining?.takeUnless { it.isEmpty() && !filters.calendars.isNullOrEmpty() }
            current = current.copy(filters = filters.copy(calendars = selected))
        }
        current = current.copy(preferences = value)
        graph.settings.save(value)
        graph.widgets.refreshSoon()
        if (prior.holidays != value.holidays || prior.extraReminders != value.extraReminders ||
            prior.calendarRules != value.calendarRules || prior.hiddenCalendars != value.hiddenCalendars) {
            refreshCalendarAlarms()
        }
        refresh()
    }

    fun settings(open: Boolean) {
        if (current.calendarBusy) return
        cancelImport()
        transfers.clear()
        current = current.copy(settings = open, mergeSelection = null)
    }

    fun readCalendar(uri: Uri, checkProviderType: Boolean = false) {
        if (current.calendarBusy || current.working || current.importing != null || current.transfer != null) return
        val ticket = session
        current = current.copy(calendarBusy = true, settings = true)
        viewModelScope.launch {
            var plain: CalendarBackup? = null
            try {
                val input = withContext(Dispatchers.IO) {
                    if (checkProviderType) require(isCalendarType(app.contentResolver.getType(uri)))
                    app.contentResolver.readCalendarDocument(uri).also {
                        if (it is CalendarDocument.Plain) plain = it.backup
                    }
                }
                if (ticket != session) return@launch
                when (input) {
                    CalendarDocument.Encrypted -> transfers.selectBackup(uri)
                    is CalendarDocument.Plain -> {
                        transfers.stage(input.backup, plain = true)
                        plain = null
                    }
                    is CalendarDocument.Calendar -> {
                        val calendar = input.data
                        if (calendar.events.isEmpty() && calendar.skipped == 0) message("No supported events")
                        else current = current.copy(importing = calendar, importOptions = CalendarImportOptions(calendar.name.orEmpty()))
                    }
                }
            } catch (_: Exception) {
                ensureActive()
                message("Could not read calendar file")
            } finally {
                plain?.clearFiles()
                current = current.copy(calendarBusy = false)
            }
        }
    }

    fun cancelImport() {
        if (current.calendarBusy) return
        pendingImport = null
        current = current.copy(importing = null, importOptions = null)
    }

    fun setImportOptions(value: CalendarImportOptions) {
        if (current.importing != null && !current.calendarBusy && current.prompt == null) {
            current = current.copy(importOptions = value)
        }
    }

    fun importNotificationsHandled() {
        current = current.copy(requestImportNotifications = false)
    }

    fun importCalendar(name: String, color: Int, rule: CalendarRule, storage: EventStorage = EventStorage.SYSTEM) {
        val calendar = current.importing ?: return
        if (current.calendarBusy || current.working || current.prompt != null || name.isBlank()) return
        val encrypted = storage == EventStorage.ENCRYPTED
        val isPrivate = storage == EventStorage.PRIVATE
        val selectedStorage = current.importOptions?.storage
        if (selectedStorage == EventStorage.ENCRYPTED && !encrypted) return
        if (storage == EventStorage.SYSTEM && (!current.calendarAccess || selectedStorage == EventStorage.PRIVATE)) return
        val options = CalendarImportOptions(
            name, rule.copy(color = color), storage,
            excludedEvents = current.importOptions?.excludedEvents.orEmpty(),
            approvedPartials = current.importOptions?.approvedPartials.orEmpty(),
        )
        val selected = options.selectedEvents(calendar).map { event ->
            event.copy(calendarId = if (encrypted) 0L else -1L,
                reminders = event.reminders.ifEmpty { rule.remindersFor(event.allDay) })
        }.toList()
        if (selected.isEmpty()) return
        if (encrypted) {
            current = current.copy(importOptions = options)
            if (!current.unlocked) {
                // Resume only this explicit Import action. Cancelling leaves the preview private.
                pendingImport = options
                unlock()
                return
            }
            val group = VaultCalendar(name.trim(), color, timedReminders = rule.timedReminders,
                allDayReminders = rule.allDayReminders)
            writeEncryptedCalendar("Could not import calendar", onSuccess = {
                current = current.copy(importing = null, importOptions = null,
                    requestImportNotifications = selected.any { it.reminders.isNotEmpty() },
                    message = current.message ?: "Calendar imported")
            }) { limit -> vault.importCalendarAndPlanReminders(group, selected, limit) }
            return
        }
        current = current.copy(calendarBusy = true)
        viewModelScope.launch {
            try {
                var local = emptyMap<String, List<Int>>()
                val id = withContext(Dispatchers.IO) {
                    if (isPrivate) graph.privateCalendars.importCalendar(name.trim(), color, selected)
                    else graph.system.importCalendar(name.trim(), color, selected) { local = it }
                }
                // The calendar owns the imported color. Excluded events were omitted from the import.
                val defaults = rule.copy(color = null, hiddenCategories = emptySet())
                val prefs = current.preferences.withoutCalendar(id).withRule(id, defaults)
                current = current.copy(importing = null, importOptions = null)
                setPreferences(prefs.copy(extraReminders = prefs.extraReminders + local))
                if (isPrivate) refreshCalendarAlarms()
                message("Calendar imported")
            } catch (_: Exception) {
                ensureActive()
                message("Could not import calendar")
            } finally {
                current = current.copy(calendarBusy = false)
                refresh()
            }
        }
    }

    fun updateCalendar(id: Long, rule: CalendarRule, name: String) {
        if (current.calendarBusy || current.working || (id > 0 && !current.calendarAccess)) return
        val calendar = (current.calendars + current.privateCalendars).find { it.id == id && it.writable } ?: return
        current = current.copy(calendarBusy = true)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (calendar.isPrivate) graph.privateCalendars.renameCalendar(id, name)
                    else graph.system.renameCalendar(id, name)
                }
                setPreferences(current.preferences.withRule(id, rule))
            } catch (_: Exception) {
                ensureActive()
                message("Could not rename calendar")
            } finally {
                current = current.copy(calendarBusy = false)
            }
        }
    }

    fun updateEncryptedCalendar(id: Long, rule: CalendarRule, visible: Boolean, name: String? = null) {
        val calendar = current.encryptedCalendars.find { it.id == id } ?: return
        val label = name?.trim() ?: calendar.name
        if (label != calendar.name && (label.length !in 1..120 || label.any(Char::isISOControl))) return
        val updated = calendar.copy(name = label, color = rule.color ?: calendar.color, visible = visible,
            timedReminders = rule.timedReminders, allDayReminders = rule.allDayReminders,
            hiddenCategories = rule.hiddenCategories)
        if (updated == calendar) return
        writeEncryptedCalendar("Could not update calendar") { limit ->
            vault.updateCalendarAndPlanReminders(updated, limit)
        }
    }

    fun removeEncryptedCalendar(id: Long) {
        if (current.encryptedCalendars.none { it.id == id }) return
        writeEncryptedCalendar("Could not remove calendar") { limit ->
            val files = vault.events().filter { it.importId == id }.flatMap { it.attachments }
            val times = vault.removeCalendarAndPlanReminders(id, limit)
            // The vault may already be locked after the commit. Finish removing orphaned ciphertext.
            files.forEach { runCatching { graph.attachments.remove(it) } }
            times
        }
    }

    private fun writeEncryptedCalendar(failure: String, onSuccess: () -> Unit = {}, commit: (Int) -> List<Long>?) {
        if (!current.unlocked || current.calendarBusy || current.working) return
        val ticket = session
        current = current.copy(calendarBusy = true)
        vaultWrite = viewModelScope.launch {
            try {
                val scheduled = withContext(Dispatchers.IO) {
                    graph.reminders.replace { limit ->
                        check(ticket == session)
                        commit(limit)
                    }
                }
                if (ticket != session) return@launch
                onSuccess()
                if (!scheduled) message("Could not schedule reminders")
            } catch (_: Exception) {
                ensureActive()
                if (ticket == session) message(failure)
            } finally {
                current = current.copy(calendarBusy = false)
                if (foreground && ticket == session) refresh()
            }
        }
    }

    suspend fun categorySnapshot(source: CalendarSource): Map<Long, List<String>> {
        check(!widgetOnly && current.categoryCalendar(source) != null)
        val ticket = session
        val rows = withContext(Dispatchers.IO) {
            if (source.encrypted) vault.categorySnapshot(source.id.takeUnless { it == 0L })
            else if (source.isPrivate) graph.privateCalendars.categorySnapshot(source.id)
            else graph.system.categorySnapshot(source.id)
        }
        check(!source.encrypted || ticket == session && current.unlocked)
        return rows
    }

    fun editCategories(source: CalendarSource, plan: CategoryPlan, done: () -> Unit = {}) {
        if (widgetOnly || current.calendarBusy || current.working || current.editor != null || current.prompt != null ||
            plan.changes.isEmpty()) return
        val calendar = current.categoryCalendar(source) ?: return
        val failed = "Could not update categories. Reopen to refresh."
        if (calendar.hidden != plan.hidden) return message(failed)
        val count = plan.changes.size
        fun complete() {
            filter(current.filtersAfterCategoryEdit(source, plan))
            message(if (count == 1) "Updated 1 event" else "Updated $count events")
            done()
        }
        if (source.encrypted) {
            writeEncryptedCalendar(failed, ::complete) { limit ->
                vault.editCategoriesAndPlanReminders(source.id.takeUnless { it == 0L },
                    plan.snapshot, plan.changes, plan.updatedHidden, limit)
            }
            return
        }
        current = current.copy(calendarBusy = true)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (source.isPrivate) graph.privateCalendars.editCategories(source.id, plan.snapshot, plan.changes)
                    else graph.system.editCategories(source.id, plan.snapshot, plan.changes)
                }
                complete()
                val prefs = current.preferences
                val rule = prefs.calendarRules[source.id] ?: CalendarRule()
                setPreferences(prefs.withRule(source.id, rule.copy(hiddenCategories = plan.updatedHidden)))
                if ((source.isPrivate || hasCalendarAlarms()) && rule.hiddenCategories == plan.updatedHidden) refreshCalendarAlarms()
            } catch (_: Exception) {
                ensureActive()
                message(failed)
                refresh()
            } finally {
                current = current.copy(calendarBusy = false)
            }
        }
    }

    suspend fun mergePreview(source: CalendarSource): MergePreview = withContext(Dispatchers.IO) {
        val count = if (source.encrypted) {
            vault.events().count { (it.importId ?: 0L) == source.id }
        } else if (source.isPrivate) graph.privateCalendars.mergeEventCount(source.id)
        else graph.system.mergeEventCount(source.id)
        MergePreview(count, graph.exports.load())
    }

    fun setMergeSelection(value: MergeSelection?) {
        if (widgetOnly || current.calendarBusy || current.working || current.prompt != null) return
        if (value?.source?.encrypted == true && !current.unlocked) return
        current = current.copy(mergeSelection = value)
    }

    fun mergeCalendars(merge: CalendarMerge) {
        if (widgetOnly || current.calendarBusy || current.working || current.editor != null || current.prompt != null) return
        val from = current.storageCalendar(merge.from) ?: return
        val into = current.storageCalendar(merge.into) ?: return
        if (merge.removeSource && !from.removable) return
        val ticket = session
        val encrypted = merge.from.encrypted || merge.into.encrypted
        current = current.copy(calendarBusy = true, mergeSelection = null)
        val task = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO + NonCancellable) {
                    graph.mergeIntoCalendar(merge, from, into) { !encrypted || session == ticket }
                }
                val previous = current.filters
                val selected = previous.calendars
                val filters = if (selected != null && merge.from in selected && (!encrypted || ticket == session)) {
                    val updated = if (merge.removeSource) selected - merge.from else selected
                    previous.copy(calendars = updated + merge.into)
                } else previous
                current = current.copy(preferences = result.preferences, filters = filters, schedule = emptyMap(),
                    requestImportNotifications = result.hasReminders,
                    message = result.warning ?: if (merge.count == 1) "Moved 1 event" else "Moved ${merge.count} events")
            } catch (failure: Exception) {
                ensureActive()
                val issue = when (failure) {
                    is CheckBothCalendars -> "Merge interrupted. Check both calendars before retrying."
                    is UnsupportedCalendarMergeException, is UnsupportedCalendarExportException -> failure.message
                    else -> null
                }
                if (failure is CheckBothCalendars || !encrypted || ticket == session) {
                    message(issue ?: "Could not merge calendars")
                }
            } finally {
                current = current.copy(calendarBusy = false)
                if (foreground) refresh()
            }
        }
        if (encrypted) vaultWrite = task
    }

    fun removeCalendar(id: Long) {
        if (current.calendarBusy || (current.calendars + current.privateCalendars).none { it.id == id && it.imported }) return
        current = current.copy(calendarBusy = true)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (id <= PRIVATE_CALENDAR_ID) graph.privateCalendars.deleteImportedCalendar(id)
                    else graph.system.deleteImportedCalendar(id)
                }
                if (id <= PRIVATE_CALENDAR_ID) refreshCalendarAlarms()
                setPreferences(current.preferences.withoutCalendar(id))
            } catch (_: Exception) {
                ensureActive()
                message("Could not remove calendar")
            } finally {
                current = current.copy(calendarBusy = false)
                refresh()
            }
        }
    }

    fun clearMessage() { current = current.copy(message = null) }
    fun message(value: String) { current = current.copy(message = value) }

    fun select(day: LocalDate) = navigate(day, day)

    fun browse(day: LocalDate) = navigate(day, if (current.monthView) current.monthSelection else day)

    private fun navigate(day: LocalDate, selection: LocalDate) {
        if (day.year !in 1900..2100) return
        val previous = current.window
        current = current.copy(date = day, monthSelection = selection, prompt = null)
        if (current.window != previous) refresh()
    }

    fun step(delta: Long) = browse(current.steppedDate(delta))

    fun filter(filters: CalendarFilters) {
        current = current.copy(filters = filters)
    }

    fun search(text: String?) {
        current = current.copy(query = text, schedule = emptyMap())
        refresh(if (text.isNullOrBlank()) 0 else 180)
    }

    fun prompt(value: Prompt?) {
        if (current.working) return
        if (value == null) {
            schedules.cancelPending()
            pendingImport = null
            pendingOpen = null
            pendingWidget = null
            if (current.prompt in listOf(Prompt.CREATE, Prompt.UNLOCK) &&
                current.transfer != null && current.transfer != Transfer.Export) transfers.clear()
            if (document?.uri != null) document = null
        }
        current = current.copy(prompt = value, error = null)
    }

    fun unlock() {
        if (current.unlocked || current.working || current.calendarBusy) return
        if (widgetOnly && !vault.exists()) return
        val action = if (vault.exists()) Prompt.UNLOCK else Prompt.CREATE
        prompt(action)
        if (action == Prompt.UNLOCK && current.passwordSaved && current.deviceSecure) requestCredential()
    }

    fun useDeviceCredential(enable: Boolean) {
        if (current.working || current.calendarBusy || !current.vaultExists || current.editor != null) return
        if (!enable) {
            forgetPassword()
            return
        }
        if (!passwords.available()) {
            message("Set a PIN, pattern or password in Settings.")
            return
        }
        // Verify the encryption password again before enrolling it with the device.
        if (current.unlocked) lock()
        prompt(Prompt.SAVE_CREDENTIAL)
    }

    fun deleteVault() {
        if (current.working || current.calendarBusy || !current.vaultExists || current.editor != null) return
        lock()
        document = null
        sealedDrafts.forEach { it.fill(0) }
        sealedDrafts.clear()
        current = current.copy(calendarBusy = true)
        viewModelScope.launch {
            try {
                vaultWrite?.join()
                val clean = withContext(Dispatchers.IO) {
                    // Resolve the protected set before deletion. Never guess which files are public.
                    val ordinary = runCatching { graph.system.attachmentIds() + graph.privateCalendars.attachmentIds() +
                        graph.holidayDetails.attachmentIds() }.getOrNull()
                    graph.exports.forgetEncrypted()
                    vault.destroy()
                    val widgets = runCatching { graph.widgets.forgetEncrypted() }
                    val reminders = runCatching { graph.reminders.clear() }
                    val credential = runCatching { passwords.forget() }
                    val files = runCatching { graph.attachments.removeVaultFiles(checkNotNull(ordinary)) }
                    widgets.isSuccess && reminders.isSuccess && credential.isSuccess && files.isSuccess
                }
                message(if (clean) "Encrypted vault deleted" else "Vault deleted. Some local data could not be removed.")
            } catch (_: Exception) {
                ensureActive()
                message("Could not delete encrypted vault")
            } finally {
                current = current.copy(calendarBusy = false, vaultExists = vault.exists(), passwordSaved = passwords.exists())
                if (foreground) refresh()
            }
        }
    }

    fun changeStorage(storage: EventStorage) {
        val edit = current.editor ?: return
        if (edit.original.holidayKey != null || edit.busy || current.working || edit.original.id != 0L || edit.draft.storage == storage) return
        if (storage == EventStorage.ENCRYPTED && !current.unlocked) {
            unlock()
            return
        }
        val target = when (storage) {
            EventStorage.ENCRYPTED -> 0L
            EventStorage.PRIVATE -> edit.original.calendarId.takeIf { id ->
                current.privateCalendars.any { it.writable && it.id == id }
            } ?: current.privateCalendars.firstOrNull {
                it.writable && it.id !in current.preferences.hiddenCalendars
            }?.id ?: PRIVATE_CALENDAR_ID
            EventStorage.SYSTEM -> edit.original.calendarId.takeIf { id ->
                current.calendars.any { it.writable && it.id == id }
            } ?: current.systemTarget
        }
        // Ungrouped vault events have no calendar defaults. Keep the alerts already
        // in the draft and remember their source for switching to all-day and back.
        val editor = if (storage == EventStorage.ENCRYPTED) edit.copy(
            original = edit.original.copy(calendarId = edit.draft.calendarId),
            draft = edit.draft.copy(calendarId = target, importId = null),
        ) else edit.copy(draft = edit.draft.forCalendar(target, current.preferences.calendarRules))
        current = current.copy(editor = editor.copy(error = null))
    }

    fun requestCredential(save: CharArray? = null) {
        val action = current.prompt
        val valid = if (save == null) action == Prompt.UNLOCK && current.passwordSaved
            else action == Prompt.CREATE || action == Prompt.UNLOCK || action == Prompt.SAVE_CREDENTIAL
        if (!valid || current.working || current.unlocked || !passwords.available()) {
            save?.fill('\u0000')
            if (!current.working) current = current.copy(error = "Device credential unavailable")
            return
        }
        val id = ++nextCredential
        enrollment = save
        current = current.copy(working = true, credentialRequest = id, error = null)
        credentialTimeout = viewModelScope.launch {
            delay(120_000)
            credentialResult(id, false)
        }
    }

    suspend fun confirmDevice(id: Long, authenticate: suspend () -> Boolean) {
        if (current.credentialRequest != id) return
        credentialResult(id, authenticate())
    }

    private fun clearCredential() {
        enrollment?.fill('\u0000')
        enrollment = null
        credentialTimeout?.cancel()
        credentialTimeout = null
    }

    fun credentialResult(id: Long, accepted: Boolean) {
        if (id != current.credentialRequest) return
        val confirmed = accepted && foreground
        val password = enrollment
        if (confirmed) enrollment = null
        clearCredential()
        current = current.copy(working = false, credentialRequest = null)
        if (confirmed) authenticateInternal(password, null, save = password != null)
        else if (!foreground && current.transfer != null) lock()
    }

    fun authenticate(password: CharArray, replacement: CharArray? = null, remember: Boolean = false) {
        if (remember && replacement == null) requestCredential(password)
        else authenticateInternal(password, replacement, save = false)
    }

    private fun authenticateInternal(password: CharArray?, replacement: CharArray?, save: Boolean) {
        val action = current.prompt
        if (current.working || action !in listOf(Prompt.CREATE, Prompt.UNLOCK, Prompt.CHANGE, Prompt.SAVE_CREDENTIAL)) {
            password?.fill('\u0000')
            replacement?.fill('\u0000')
            return
        }
        val ticket = session
        current = current.copy(working = true, error = null)
        viewModelScope.launch {
            try {
                vaultWrite?.join()
                if (session != ticket) return@launch
                if (widgetOnly) widgetRevision = graph.widgets.revision
                val warning = withContext(Dispatchers.IO) {
                    check(session == ticket)
                    val secret = password ?: passwords.read { session == ticket }
                    val copy = if (save) secret.copyOf() else null
                    try {
                        when (action) {
                            Prompt.CREATE -> vault.create(secret) { ticket == session }
                            Prompt.UNLOCK, Prompt.SAVE_CREDENTIAL -> vault.unlock(secret) { ticket == session }
                            Prompt.CHANGE -> vault.changePassword(secret, checkNotNull(replacement))
                            else -> error("Missing password action")
                        }
                        try {
                            if (copy != null) passwords.save(copy) { session == ticket }
                            else if (action == Prompt.CHANGE && passwords.exists()) passwords.forget()
                            null
                        } catch (_: Exception) {
                            ensureActive()
                            if (copy != null) "Password not saved" else "Could not remove saved password"
                        }
                    } finally {
                        secret.fill('\u0000')
                        copy?.fill('\u0000')
                    }
                }
                if (ticket != session || !vault.isOpen) return@launch
                current = current.copy(vaultExists = true, unlocked = true, passwordSaved = passwords.exists(),
                    working = false, prompt = null, message = warning ?: if (action == Prompt.CHANGE) "Password changed" else null)
                if (widgetOnly) {
                    refresh()
                    return@launch
                }
                if (action == Prompt.UNLOCK) graph.widgets.enqueue { unlocked() }
                if (current.storageChange != null || current.mergeSelection != null) {
                    graph.exports.refreshSoon()
                    refresh()
                    scheduleReminders()
                    return@launch
                }
                if (schedules.visible) {
                    schedules.unlocked()
                    graph.exports.refreshSoon()
                    if (current.editor == null && sealedDrafts.isNotEmpty()) restoreDraft()
                    refresh()
                    scheduleReminders()
                    return@launch
                }
                graph.exports.refreshSoon()
                val target = pendingWidget
                pendingWidget = null
                if (target != null) {
                    refresh()
                    scheduleReminders()
                    openEncryptedTarget(target)
                    return@launch
                }
                if (current.transfer != null) {
                    refresh()
                    if (!transfers.resumeRestore()) scheduleReminders()
                    return@launch
                }
                val importing = pendingImport
                pendingImport = null
                if (importing != null && current.importing != null) {
                    importCalendar(importing.name, checkNotNull(importing.rule.color), importing.rule, EventStorage.ENCRYPTED)
                    return@launch
                }
                if (current.editor != null) changeStorage(EventStorage.ENCRYPTED) else restoreDraft()
                processDocument()
                refresh()
                scheduleReminders()
            } catch (failure: Exception) {
                ensureActive()
                if (ticket == session) {
                    val reason = when {
                        password == null -> "Enter your password"
                        failure is VaultAuthenticationException -> "Incorrect password or damaged data"
                        else -> "Could not open encrypted events"
                    }
                    current = current.copy(working = false, error = reason)
                }
            } finally {
                password?.fill('\u0000')
                replacement?.fill('\u0000')
            }
        }
    }

    fun forgetPassword() {
        if (current.working) return
        current = current.copy(working = true)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { passwords.forget() }
            } catch (_: Exception) {
                ensureActive()
                message("Could not remove saved password")
            } finally {
                current = current.copy(working = false, passwordSaved = passwords.exists())
            }
        }
    }

    private fun discardSealedDraft() {
        sealedDrafts.removeLastOrNull()?.fill(0)
    }

    private fun restoreDraft() {
        val held = sealedDrafts.removeLastOrNull() ?: return
        try {
            val (initial, draft) = vault.openDraft(held)
            val series = if (initial.id > 0 && initial.repeat != Repeat.NONE) {
                vault.events().single { it.id == initial.id }.also {
                    check(it.atSeriesDate(initial.firstDay) == initial)
                }
            } else null
            current = current.copy(editor = Editor(initial, draft, series = series), settings = false)
        } catch (_: Exception) {
            message("Could not restore draft")
        } finally {
            held.fill(0)
        }
    }

    private fun scheduleReminders() {
        val ticket = session
        viewModelScope.launch {
            try {
                val scheduled = withContext(Dispatchers.IO) {
                    graph.reminders.replace { limit ->
                        if (ticket == session && vault.isOpen) vault.reminderTimes(limit) else null
                    }
                }
                if (!scheduled && ticket == session) message("Could not schedule reminders")
            } catch (_: Exception) {
                ensureActive()
                if (ticket == session) message("Could not schedule reminders")
            }
        }
    }

    fun lock() {
        if (!widgetOnly && foreground && current.unlocked) graph.widgets.hideReveals()
        pendingWidget = null
        schedules.cancelPending()
        session++
        pendingImport = null
        transfers.clear()
        moves.clear()
        clearCredential()
        if (document?.uri != null) document = null
        listing?.cancel()
        opening?.cancel()
        val editor = current.editor
        val vaultEdit = editor?.draft?.encrypted == true
        if (editor != null && vaultEdit && (editor.busy || document != null || schedules.visible || editor.draft != editor.original) && vault.isOpen) {
            try {
                sealedDrafts.addLast(vault.sealDraft(editor.original, editor.draft))
            } catch (_: Exception) {
                message("Could not keep draft")
            }
        }
        if (!widgetOnly) graph.exports.locked()
        vault.lock()
        val vaultImport = current.importOptions?.storage == EventStorage.ENCRYPTED
        current = current.copy(
            unlocked = false, prompt = current.prompt.takeIf { it == Prompt.PERMISSION },
            encryptedCalendars = emptyList(), encryptedCategoryCounts = emptyMap(), mergeSelection = null,
            // The selection can contain private category names and vault calendar IDs.
            filters = if (current.unlocked) CalendarFilters() else current.filters,
            importing = current.importing.takeUnless { vaultImport },
            importOptions = current.importOptions.takeUnless { vaultImport },
            requestImportNotifications = false,
            working = false, credentialRequest = null, error = null, query = null,
            editor = editor.takeUnless { vaultEdit },
            schedule = current.schedule.mapValues { it.value.filterNot(Event::encrypted) }.filterValues { it.isNotEmpty() },
            loading = false,
        )
        if (foreground) refresh()
    }

    fun new(day: LocalDate = current.date, hour: Int? = null) {
        val base = newEvent(day, LocalDateTime.now(), current.systemTarget)
        val draft = if (hour == null) base else {
            val at = day.atTime(hour, 0)
            base.copy(start = at, end = at.plusHours(1))
        }
        current = current.copy(editor = Editor(draft.forCalendar(current.systemTarget, current.preferences.calendarRules)))
    }

    fun open(event: Event) {
        if (event.holidayKey != null) {
            current = current.copy(editor = Editor(event))
        } else if (event.encrypted) {
            if (!current.unlocked) return
            val original = vault.events().find { it.id == event.id } ?: return
            current = current.copy(editor = original.editorFor(event))
        } else openUnencrypted(event.id, event, isPrivate = event.isPrivate)
    }

    private fun openUnencrypted(id: Long, instance: Event? = null, widgetDay: LocalDate? = null, begin: Long? = null,
        isPrivate: Boolean = false) {
        if (!isPrivate && !current.calendarAccess) {
            pendingOpen = CalendarRequest.Open(id, begin)
            if (graph.settings.requestedAccess) prompt(Prompt.PERMISSION)
            return
        }
        opening?.cancel()
        opening = viewModelScope.launch {
            val prefs = current.preferences
            val editor = try {
                withContext(Dispatchers.IO) {
                    val event = if (isPrivate) graph.privateCalendars.event(id) else graph.system.event(id)
                    when {
                        event != null -> {
                            val times = if (isPrivate) event.reminders else prefs.extraReminders[event.reminderKey] ?: event.reminders
                            event.copy(reminders = times).editorFor(instance, widgetDay, begin)
                        }
                        !isPrivate && prefs.showAccountCalendars -> graph.system.accountEditor(id, instance, widgetDay, begin)
                        else -> null
                    }
                }
            } catch (_: Exception) { ensureActive(); null }
            if (editor == null) message("Event unavailable")
            else if (current.editor == null && current.prompt == null &&
                (!editor.isAccount || current.calendarAccess && current.preferences.showAccountCalendars)) {
                current = current.copy(editor = editor, settings = false)
            }
        }
    }

    suspend fun applyWidget(id: Int, config: WidgetConfig, reveal: Boolean) {
        check(widgetOnly && foreground)
        val ticket = session
        withContext(Dispatchers.IO) {
            val events = if (config.hasEncryptedData) vault.visibleEvents() else null
            check(ticket == session)
            if (reveal) graph.widgets.reveal(id, config, checkNotNull(events), widgetRevision) { ticket == session }
            else graph.widgets.configure(id, config, events, widgetRevision)
        }
    }

    fun openWidget(target: WidgetTarget) {
        if (!graph.widgets.configured(target.widgetId) || current.editor != null || current.prompt != null ||
            document != null || current.calendarBusy || current.working || current.importing != null ||
            current.mergeSelection != null || current.storageChange != null || current.transfer != null || transfers.pickingFile || schedules.visible) return
        if (current.query != null) search(null)
        current = current.copy(settings = false, filters = CalendarFilters())
        select(target.date)
        when (target.route) {
            WidgetRoute.DATE -> Unit
            WidgetRoute.ADD -> new(target.date)
            WidgetRoute.PRIVATE -> openUnencrypted(target.key.toLong(), widgetDay = target.date, isPrivate = true)
            WidgetRoute.SYSTEM -> openUnencrypted(target.key.toLong(), widgetDay = target.date)
            WidgetRoute.ENCRYPTED, WidgetRoute.UNLOCK -> {
                if (!vault.exists()) return
                if (current.unlocked) {
                    graph.widgets.enqueue { unlocked() }
                    openEncryptedTarget(target)
                } else {
                    pendingWidget = target
                    unlock()
                }
            }
        }
    }

    private fun openEncryptedTarget(target: WidgetTarget) {
        if (target.route != WidgetRoute.ENCRYPTED || target.key.isEmpty()) return
        val ticket = session
        opening?.cancel()
        opening = viewModelScope.launch {
            val event = try { withContext(Dispatchers.IO) { graph.widgets.resolve(target) } }
                catch (_: Exception) { ensureActive(); null }
            if (ticket != session || !current.unlocked || current.editor != null) return@launch
            if (event == null) message("Event unavailable")
            else current = current.copy(editor = event.editorFor(widgetDay = target.date), settings = false)
        }
    }

    fun handle(request: CalendarRequest) {
        if (document != null || current.editor != null || current.prompt != null || current.calendarBusy ||
            current.importing != null || current.mergeSelection != null || current.storageChange != null || current.transfer != null || transfers.pickingFile || schedules.visible) {
            if (request is CalendarRequest.Import) message("Close this screen, then reopen the calendar file")
            return
        }
        when (request) {
            CalendarRequest.Unlock -> {
                select(current.today)
                if (!current.unlocked && current.vaultExists) unlock()
            }
            is CalendarRequest.Date -> {
                if (request.date.year !in 1900..2100) return
                current = current.copy(date = request.date, monthSelection = request.date, settings = false,
                    query = null, filters = CalendarFilters())
                refresh()
            }
            is CalendarRequest.Import -> readCalendar(request.uri, request.checkProviderType)
            is CalendarRequest.Open -> openUnencrypted(request.id, begin = request.begin, isPrivate = request.isPrivate)
            is CalendarRequest.Insert -> {
                val event = current.assignCalendar(request.draft)
                current = current.copy(editor = Editor(event), settings = false)
            }
        }
    }

    // A document picker can background the activity. Keep neither a file key nor a draft
    // in the request. An encrypted draft is restored through the normal unlock path first.
    private data class DocumentRequest(val encrypted: Boolean, val exportId: String?, val uri: Uri? = null,
        val eventCopy: Boolean = false)
    private var document: DocumentRequest? = null

    fun beginDocument(file: Attachment?): Boolean {
        val edit = current.editor ?: return false
        if (edit.isAccount || edit.busy || document != null || (file != null && file !in edit.draft.attachments)) return false
        document = DocumentRequest(edit.draft.encrypted, file?.id)
        return true
    }

    fun beginEventExport(): Boolean {
        val edit = current.editor ?: return false
        if (edit.isAccount || edit.busy || document != null || current.prompt != null) return false
        if (edit.original.id <= 0 && edit.original.holidayKey == null) return false
        document = DocumentRequest(edit.original.encrypted, null, eventCopy = true)
        return true
    }

    fun documentResult(uri: Uri?) {
        val request = document ?: return
        document = uri?.let { request.copy(uri = it) }
        if (request.encrypted && !current.unlocked) {
            if (sealedDrafts.isNotEmpty()) unlock() else document = null
        } else processDocument()
    }

    private fun processDocument() {
        val request = document ?: return
        val uri = request.uri ?: return
        document = null
        val edit = current.editor ?: return
        if (edit.busy || request.encrypted != edit.draft.encrypted) return
        val file = request.exportId?.let { id -> edit.draft.attachments.find { it.id == id } ?: return }
        val ticket = session
        val busy = edit.copy(busy = true, error = null)
        current = current.copy(editor = busy)
        viewModelScope.launch {
            try {
                val added = withContext(Dispatchers.IO) {
                    if (request.eventCopy) {
                        val source = if (edit.original.holidayKey != null) edit.original.copy(editable = true)
                        else if (edit.original.encrypted) edit.series ?: edit.original
                        else if (edit.original.isPrivate) checkNotNull(graph.privateCalendars.event(edit.original.id))
                        else {
                            val record = checkNotNull(graph.system.event(edit.original.id, forExport = true))
                            check(record.calendarId == edit.original.calendarId)
                            record.copy(reminders = current.preferences.extraReminders[record.reminderKey] ?: record.reminders)
                        }
                        app.contentResolver.writeDocument(uri, { ticket == session }) {
                            writeICalendar(it, "Luna Calendar", listOf(source))
                        }
                        null
                    } else if (file == null) graph.attachments.attach(uri)
                    else {
                        graph.attachments.export(file, uri) { !request.encrypted || ticket == session }
                        null
                    }
                }
                if (current.editor !== busy) {
                    if (added != null) cleanFiles(listOf(added))
                    return@launch
                }
                val draft = if (added == null) edit.draft else edit.draft.copy(attachments = edit.draft.attachments + added)
                current = current.copy(editor = edit.copy(draft = draft, error = null))
                if (added == null) message(if (request.eventCopy) "Event exported" else "Copy saved")
            } catch (failure: Exception) {
                ensureActive()
                if (current.editor === busy) {
                    val issue = when {
                        failure is AttachmentStore.TooLarge -> "File exceeds 16 MiB"
                        request.eventCopy -> "Could not export this event"
                        file != null -> "Could not save copy"
                        else -> "Could not attach file"
                    }
                    current = current.copy(editor = edit.copy(error = issue))
                }
            }
        }
    }

    private fun cleanFiles(files: List<Attachment>) {
        if (files.isNotEmpty()) viewModelScope.launch(Dispatchers.IO) { files.forEach(graph.attachments::remove) }
    }

    fun draft(value: Event) {
        val edit = current.editor ?: return
        if (current.storageChange != null || current.calendarBusy || edit.busy || value.storage != edit.draft.storage || value.id != edit.original.id) return
        if (value.holidayKey != edit.original.holidayKey) return
        if (value.importId != null && (!value.encrypted || current.encryptedCalendars.none { it.id == value.importId })) return
        if (value.id != 0L && value.importId != edit.original.importId) return
        cleanFiles(edit.draft.attachments - value.attachments.toSet() - edit.original.attachments.toSet())
        current = current.copy(editor = edit.copy(draft = value, error = null))
    }

    fun closeEditor() {
        current.editor?.let { cleanFiles(it.draft.attachments - it.original.attachments.toSet()) }
        current = current.copy(editor = null)
        if (current.unlocked) restoreDraft()
    }

    fun saveHoliday() {
        val edit = current.editor ?: return
        if (edit.original.holidayKey == null || edit.busy || document != null || current.calendarBusy) return
        val busy = edit.copy(busy = true, error = null)
        current = current.copy(editor = busy)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    graph.holidayDetails.save(edit.original, edit.draft)
                    val keep = edit.draft.attachments.toSet()
                    edit.original.attachments.filterNot { it in keep }.forEach { runCatching { graph.attachments.remove(it) } }
                }
                if (current.editor === busy) current = current.copy(editor = null)
                refreshCalendarAlarms()
                refresh()
            } catch (_: Exception) {
                ensureActive()
                if (current.editor === busy) {
                    current = current.copy(editor = edit.copy(error = "Could not save holiday details"))
                }
            }
        }
    }

    fun save(event: Event, scope: SeriesScope = SeriesScope.ALL) = mutate(event, false, scope)
    fun delete(event: Event, scope: SeriesScope = SeriesScope.ALL) = mutate(event, true, scope)

    private fun mutate(event: Event, delete: Boolean, scope: SeriesScope) {
        val editor = current.editor ?: return
        if (current.storageChange != null || current.calendarBusy || editor.busy || current.working || !editor.original.editable || event.id != editor.original.id) return
        if (event.calendarId != editor.draft.calendarId || event.calendarId == -1L || event.importId != editor.draft.importId) return
        if (event.id != 0L && editor.original.calendarId != event.calendarId) return
        if (event.encrypted && !current.unlocked) return
        if (event.reminders.size > MAX_REMINDERS) return
        if (!delete && editor.series != null && event == editor.original) {
            closeEditor()
            return
        }
        val original = editor.original.takeIf { it.id != 0L }
        val wasLocal = original?.reminderKey in current.preferences.extraReminders
        val providerLimit = current.calendars.find { it.id == event.calendarId }?.maxReminders ?: 0
        val ticket = session
        val heldBefore = sealedDrafts.size
        val busy = editor.copy(busy = true, error = null)
        current = current.copy(editor = busy)
        val operation = viewModelScope.launch {
            try {
                val changes = withContext(Dispatchers.IO) {
                    graph.writeChanges(editor, event, delete, scope, wasLocal, providerLimit, vault) { session == ticket }
                }
                cleanFiles((editor.draft.attachments + original?.attachments.orEmpty()).distinct() - changes.retainedFiles)
                if (current.editor !== busy) {
                    if (event.encrypted && sealedDrafts.size > heldBefore) discardSealedDraft()
                    return@launch
                }
                var prefs = current.preferences
                if (event.storage == EventStorage.SYSTEM) {
                    val extra = (prefs.extraReminders - event.reminderKey) + changes.localReminders
                    prefs = prefs.copy(extraReminders = extra)
                }
                val date = if (delete || (original != null && original.start == event.start)) current.date
                    else event.displayDate(ZoneId.systemDefault()).takeIf { it.year in 1900..2100 } ?: current.date
                current = current.copy(editor = null, date = date, monthSelection = date, query = null)
                if (current.unlocked) restoreDraft()
                // Adding an event must not expose a hidden calendar on a widget or resume its alarms.
                if (!delete && event.calendarId in prefs.hiddenCalendars) message("Saved to a hidden calendar")
                if (prefs != current.preferences) setPreferences(prefs) else {
                    refresh()
                    if (!event.encrypted) graph.widgets.refreshSoon()
                    if (event.isPrivate || changes.localReminders.isNotEmpty()) refreshCalendarAlarms()
                }
                if (!changes.scheduled) message("Could not schedule reminders")
            } catch (_: Exception) {
                ensureActive()
                if (current.editor === busy) {
                    val failure = if (delete) "Could not delete event" else "Could not save event"
                    current = current.copy(editor = editor.copy(error = failure))
                }
            }
        }
        if (event.encrypted) vaultWrite = operation
    }
}
