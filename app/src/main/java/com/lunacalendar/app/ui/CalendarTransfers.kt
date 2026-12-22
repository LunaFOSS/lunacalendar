package com.lunacalendar.app.ui

import android.net.Uri
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.data.*
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.UnsupportedCalendarExportException
import com.lunacalendar.core.CalendarBackup
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.readCalendarBackup
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

// The file bytes and vault keys never enter UI state. Release the document, decoded files
// and selection on lock or dismissal, including after a cancelled credential request.
internal class CalendarTransfers(
    private val app: LunaApplication,
    private val state: MutableStateFlow<CalendarState>,
    private val scope: CoroutineScope,
    private val unlock: () -> Unit,
    private val setPreferences: (Preferences) -> Unit,
) {
    private val graph = app.graph
    private val vault = graph.vault
    private var current: CalendarState
        get() = state.value
        set(value) { state.value = value }
    @Volatile private var session = 0L

    val pickingFile get() = picker != null

    private fun message(text: String) { current = current.copy(message = text) }

    // Only the file type and requested scope survive the system picker. Ask for any passwords
    // after it returns because opening another activity can lock this one.
    private data class FileRequest(val kind: TransferFile, val systemAccess: Boolean, val options: ExportOptions,
        val settings: Transfer.Settings?)
    private var picker: FileRequest? = null
    private var destination: Uri? = null
    private var includeSystem = false
    private var staged: CalendarBackup? = null
    private var reviewedSettings: ReviewedSettings? = null
    private var pendingRestore: RestoreOptions? = null

    fun clear() {
        session++
        pendingRestore = null
        reviewedSettings = null
        destination = null
        staged?.clearFiles()
        staged = null
        if (current.transfer != null) current = current.copy(transfer = null, exportOptions = ExportOptions(), error = null)
    }

    fun cancelTransfer() {
        if (!current.calendarBusy) clear()
    }

    fun exportMenu() {
        if (!current.calendarBusy && !current.working && current.prompt == null) {
            current = current.copy(settings = true, transfer = Transfer.Export, exportOptions = current.defaultExportOptions())
        }
    }

    fun setExportOptions(value: ExportOptions) {
        if (current.transfer == Transfer.Export && !current.calendarBusy && picker == null) {
            current = current.copy(exportOptions = value)
        }
    }

    fun exportSettings() {
        if (current.calendarBusy || current.working || current.transfer != null) return
        if (current.loading) return message("Wait for calendars to load")
        val calendars = current.calendars.takeIf { current.calendarAccess }.orEmpty() + current.privateCalendars
        current = current.copy(transfer = Transfer.Settings(false, exportRows(current.preferences, calendars)))
    }

    fun selectSettings(selected: Set<String>) {
        val page = current.transfer as? Transfer.Settings ?: return
        if (current.calendarBusy || picker != null) return
        current = current.copy(transfer = page.copy(selected = page.rows.filter { it.available && it.id in selected }
            .mapTo(linkedSetOf()) { it.id }))
    }

    fun beginTransfer(kind: TransferFile): Boolean {
        if (current.calendarBusy || current.working || picker != null || current.prompt != null || current.editor != null) return false
        val settings = current.transfer as? Transfer.Settings
        when (kind) {
            TransferFile.READ_SETTINGS -> if (current.transfer != null) return false
            TransferFile.SETTINGS -> if (settings == null || settings.importing || settings.selected.isEmpty()) return false
            else -> {
                val options = current.exportOptions
                if (current.loading || current.transfer != Transfer.Export || kind != options.format) return false
                if (!options.hasSources) return false
                if (options.includesSystem && !current.calendarAccess || options.includesEncrypted && !current.vaultExists) return false
            }
        }
        val options = current.exportOptions
        // Freeze the visible sources before opening the file picker. A locked vault can only be
        // selected as a whole, unless the user already picked specific calendars while unlocked.
        val scope = if (current.transfer == Transfer.Export) {
            options.copy(system = options.system ?: current.exportSystemIds,
                privateCalendars = options.privateCalendars ?: current.exportPrivateIds,
                encryptedCalendars = options.encryptedCalendars ?: current.exportEncryptedIds.takeIf { current.unlocked })
        } else options
        picker = FileRequest(kind, current.calendarAccess, scope, settings)
        return true
    }

    fun transferResult(uri: Uri?) {
        val request = picker ?: return
        picker = null
        if (current.calendarBusy) return
        if (uri == null || uri.scheme != "content") {
            if (request.settings != null) {
                current = current.copy(settings = true, transfer = request.settings)
            } else if (request.kind != TransferFile.READ_SETTINGS) {
                current = current.copy(settings = true, transfer = Transfer.Export, exportOptions = request.options)
            }
            return
        }
        destination = uri
        includeSystem = request.systemAccess
        val options = request.options
        val page = when (request.kind) {
            TransferFile.READ_SETTINGS -> Transfer.ReadingSettings
            TransferFile.BACKUP -> Transfer.SaveBackup
            TransferFile.ICS, TransferFile.PLAIN -> if (options.confirmPlaintext) Transfer.ConfirmPlaintext else null
            TransferFile.SETTINGS -> null
        }
        current = current.copy(settings = true, transfer = page, exportOptions = options)
        when (page) {
            Transfer.SaveBackup, Transfer.ConfirmPlaintext -> if (options.includesEncrypted && !current.unlocked) unlock()
            Transfer.ReadingSettings -> reviewSettings(uri)
            null -> writeTransfer(request.kind, settings = request.settings)
            else -> Unit
        }
    }

    fun exportPlaintext() {
        if (current.transfer == Transfer.ConfirmPlaintext) writeTransfer(current.exportOptions.format)
    }

    fun backupPassword(password: CharArray) {
        when {
            current.transfer == Transfer.OpenBackup && !current.calendarBusy -> openBackup(password)
            current.transfer == Transfer.SaveBackup && password.size >= 8 -> writeTransfer(TransferFile.BACKUP, password)
            else -> password.fill('\u0000')
        }
    }

    private fun writeTransfer(kind: TransferFile, password: CharArray? = null, settings: Transfer.Settings? = null) {
        val uri = destination
        val options = current.exportOptions
        val needsVault = kind != TransferFile.SETTINGS && options.includesEncrypted
        if (uri == null || current.calendarBusy || current.prompt != null ||
            (needsVault && !current.unlocked)) {
            password?.fill('\u0000')
            return
        }
        val prefs = current.preferences
        val systemAccess = includeSystem
        val ticket = session
        val active = { ticket == session }
        current = current.copy(calendarBusy = true, error = null)
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (kind == TransferFile.SETTINGS) {
                        val calendars = graph.settingsCalendars(systemAccess)
                        checkNotNull(settings)
                        checkSelectedCalendars(settings.rows, settings.selected, calendars)
                        app.contentResolver.writeDocument(uri, active) { writeSettings(it, prefs, calendars, settings.selected) }
                    } else {
                        graph.exportCalendar(app.contentResolver, uri, prefs, options, password, active)
                    }
                }
                if (ticket == session) message(when (kind) {
                    TransferFile.BACKUP -> "Encrypted backup saved"
                    TransferFile.PLAIN -> "Plaintext backup saved"
                    TransferFile.SETTINGS -> "Settings exported"
                    else -> "Calendar exported"
                })
            } catch (failure: Exception) {
                ensureActive()
                if (ticket == session) message(when (failure) {
                    is NoEventsException -> "No events to export"
                    is BackupFilesTooLarge -> "Attachments exceed 64 MiB"
                    is UnsupportedCalendarExportException -> failure.message ?: "Calendar contains unsupported events"
                    else -> if (kind == TransferFile.SETTINGS) "Could not export settings" else "Could not export calendar"
                })
            } finally {
                password?.fill('\u0000')
                clear()
                current = current.copy(calendarBusy = false)
            }
        }
    }

    private fun reviewSettings(uri: Uri) {
        destination = null
        val ticket = session
        val prefs = current.preferences
        val systemAccess = current.calendarAccess
        current = current.copy(calendarBusy = true)
        scope.launch {
            try {
                val review = withContext(Dispatchers.IO) {
                    val calendars = graph.settingsCalendars(systemAccess)
                    checkNotNull(app.contentResolver.openInputStream(uri)).use { reviewSettings(it, prefs, calendars) }
                }
                if (ticket == session) {
                    reviewedSettings = review
                    current = current.copy(transfer = Transfer.Settings(true, review.rows))
                }
            } catch (_: Exception) {
                ensureActive()
                if (ticket == session) {
                    clear()
                    message("Could not read Luna Calendar settings")
                }
            } finally {
                current = current.copy(calendarBusy = false)
            }
        }
    }

    fun importSettings() {
        val page = current.transfer as? Transfer.Settings ?: return
        val review = reviewedSettings ?: return
        if (!page.importing || page.selected.isEmpty() || current.calendarBusy) return
        val ticket = session
        val prefs = current.preferences
        val systemAccess = current.calendarAccess
        current = current.copy(calendarBusy = true)
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    if (page.selected.any { it.startsWith("calendar:") }) {
                        checkSelectedCalendars(page.rows, page.selected, graph.settingsCalendars(systemAccess))
                    }
                    review.apply(prefs, page.selected)
                }
                if (ticket == session) {
                    setPreferences(result)
                    if (prefs.holidays != result.holidays && result.holidays.any { it.visible && it.hasReminders })
                        current = current.copy(requestImportNotifications = true)
                    message("Settings imported")
                }
            } catch (_: Exception) {
                ensureActive()
                if (ticket == session) message("Calendars changed. Review the file again.")
            } finally {
                if (ticket == session) clear()
                current = current.copy(calendarBusy = false)
            }
        }
    }

    fun selectBackup(uri: Uri) {
        require(uri.scheme == "content")
        destination = uri
        current = current.copy(transfer = Transfer.OpenBackup, error = null)
    }

    private fun openBackup(password: CharArray) {
        val uri = destination
        if (uri == null) {
            password.fill('\u0000')
            return
        }
        val ticket = session
        current = current.copy(calendarBusy = true, error = null)
        scope.launch {
            var decoded: CalendarBackup? = null
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(app.contentResolver.openInputStream(uri)).use { decoded = readCalendarBackup(it, password) }
                }
                if (ticket != session) return@launch
                stage(checkNotNull(decoded), plain = false)
                decoded = null
            } catch (_: Exception) {
                ensureActive()
                if (ticket == session) current = current.copy(error = "Incorrect password or damaged backup")
            } finally {
                password.fill('\u0000')
                decoded?.clearFiles()
                current = current.copy(calendarBusy = false)
            }
        }
    }

    fun stage(backup: CalendarBackup, plain: Boolean) {
        require(backup.calendars.isNotEmpty())
        staged = backup
        destination = null
        current = current.copy(transfer = Transfer.Restore(backup.calendars.map(::RestoreGroup), plain))
    }

    fun eventChoices(index: Int): List<EventChoice> =
        staged?.calendars?.getOrNull(index)?.events?.mapIndexed { id, event ->
            EventChoice(id, event.title, event.firstDay)
        }.orEmpty()

    fun resumeRestore(): Boolean {
        val options = pendingRestore ?: return false
        pendingRestore = null
        restoreBackup(options)
        return true
    }

    fun restoreBackup(options: RestoreOptions, confirmLessProtection: Boolean = false) {
        val backup = staged ?: return
        if (current.calendarBusy || current.working || current.prompt != null || options.calendars.isEmpty()) return
        val selected = options.calendars.map { index -> backup.calendars.getOrNull(index) ?: return }
        val destinations = selected.map { options.target.destination(it.storage) }
        if (!current.calendarAccess && EventStorage.SYSTEM in destinations) return
        if (!confirmLessProtection && selected.any { options.target.reducesProtection(it.storage) }) return
        if (!current.unlocked && EventStorage.ENCRYPTED in destinations) {
            pendingRestore = options
            unlock()
            return
        }
        val ticket = session
        val prefs = current.preferences
        staged = null // Ownership passes to the writer until it commits or rolls back.
        current = current.copy(calendarBusy = true)
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    graph.restoreCalendar(backup, options, prefs) { ticket == session }
                }
                setPreferences(result.preferences)
                current = current.copy(requestImportNotifications = result.hasReminders, message = when {
                    !result.scheduled -> "Imported. Could not schedule reminders."
                    result.skippedEvents == 0 -> "Backup imported"
                    result.skippedEvents == 1 -> "Backup imported. Skipped 1 identical event."
                    else -> "Backup imported. Skipped ${result.skippedEvents} identical events."
                })
            } catch (error: Exception) {
                ensureActive()
                if (ticket == session) when (error) {
                    is AmbiguousRestoreException -> {
                        staged = backup
                        message("Multiple calendars match. Rename one or turn off merging.")
                    }
                    is UnsupportedCalendarExportException -> {
                        staged = backup
                        message("Could not compare events. Try importing with merging off.")
                    }
                    else -> message("Could not import backup")
                }
            } finally {
                if (staged !== backup) {
                    backup.clearFiles()
                    if (ticket == session) clear()
                }
                current = current.copy(calendarBusy = false)
            }
        }
    }
}
