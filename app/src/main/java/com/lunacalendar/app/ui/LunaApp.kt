package com.lunacalendar.app.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.canUseCalendar
import com.lunacalendar.app.model.Prompt
import com.lunacalendar.app.model.TransferFile
import com.lunacalendar.core.Attachment

@Composable
internal fun LunaApp(model: CalendarViewModel, authenticate: suspend () -> Boolean) {
    val state by model.state.collectAsState()
    val context = LocalContext.current
    val initialAccess = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        model.accessResult(explicit = false)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        model.accessResult(explicit = true)
    }
    val requestAccess = {
        if (context.canUseCalendar()) model.resume() else permission.launch(calendarPermissions)
    }
    LaunchedEffect(Unit) { if (model.requestOnStart()) initialAccess.launch(calendarPermissions) }
    state.credentialRequest?.let { id ->
        LaunchedEffect(id) { model.confirmDevice(id, authenticate) }
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) model.message("Notifications off")
    }
    var requested by remember { mutableStateOf(false) }
    val requestNotifications = {
        if (!requested && Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            requested = true
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(state.calendarAccess, state.prompt) {
        if (state.calendarAccess && state.prompt == null && model.firstNotificationRequest()) requestNotifications()
    }
    LaunchedEffect(state.requestImportNotifications) {
        if (state.requestImportNotifications) {
            model.importNotificationsHandled()
            requestNotifications()
        }
    }
    val attachment = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        model.documentResult(result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK })
    }
    val fileAction: (Attachment?) -> Unit = { file ->
        if (model.beginDocument(file)) {
            val intent = if (file == null) Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                else Intent(Intent.ACTION_CREATE_DOCUMENT).setType(file.type).putExtra(Intent.EXTRA_TITLE, file.name)
            try {
                attachment.launch(intent.addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY, true))
            } catch (_: ActivityNotFoundException) {
                model.documentResult(null)
                model.message("No file picker available")
            }
        }
    }
    val exportEvent: () -> Unit = {
        if (model.beginEventExport()) {
            try {
                attachment.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/calendar")
                    .putExtra(Intent.EXTRA_TITLE, "LunaCalendar-event-${java.time.LocalDate.now()}.ics").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_LOCAL_ONLY, true))
            } catch (_: ActivityNotFoundException) {
                model.documentResult(null)
                model.message("No file picker available")
            }
        }
    }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) it.data?.data?.let(model::readCalendar)
    }
    val pickFile = {
        try {
            // File managers often classify ICS files as text/plain or application/octet-stream.
            document.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true))
        } catch (_: ActivityNotFoundException) {
            model.message("No file picker available")
        }
    }
    val transfer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        model.transfers.transferResult(result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK })
    }
    val transferFile: (TransferFile) -> Unit = { kind ->
        if (model.transfers.beginTransfer(kind)) {
            val intent = kind.nameHint()?.let { Intent(Intent.ACTION_CREATE_DOCUMENT).putExtra(Intent.EXTRA_TITLE, it) }
                ?: Intent(Intent.ACTION_OPEN_DOCUMENT)
            try {
                transfer.launch(intent.setType(kind.mimeType).addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_LOCAL_ONLY, true))
            } catch (_: ActivityNotFoundException) {
                model.transfers.transferResult(null)
                model.message("No file picker available")
            }
        }
    }
    val scheduleScreen by model.schedules.screen.collectAsState()
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        model.schedules.folder(result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK })
    }
    val pickFolder: () -> Unit = {
        if (model.schedules.beginFolder()) {
            try {
                tree.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
            } catch (_: ActivityNotFoundException) {
                model.schedules.folder(null)
                model.message("No folder picker available")
            }
        }
    }
    val messages = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        messages.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Short)
        model.clearMessage()
    }

    LunaTheme(state.preferences) {
        val blockScreenshots = state.preferences.blockScreenshots
        DisposableEffect(context, blockScreenshots) {
            val window = (context as? Activity)?.window
            if (blockScreenshots) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            else window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose {}
        }
        PrivateInput {
            Surface(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    val editor = state.editor
                    val action = state.prompt
                    when {
                        action == Prompt.CREATE || action == Prompt.UNLOCK || action == Prompt.CHANGE || action == Prompt.SAVE_CREDENTIAL -> key(action) {
                            PasswordPrompt(action, state, model)
                        }
                        scheduleScreen != null -> ExportSchedulesScreen(state, model, requestAccess, pickFolder)
                        editor?.original?.holidayKey != null -> key(editor.original) {
                            HolidayEditor(state, model, fileAction, requestNotifications, exportEvent)
                        }
                        editor != null -> key(editor.original) {
                            EventEditor(editor.original, state.displayCalendars, state.unlocked, editor.busy || state.calendarBusy, editor.error,
                                model::changeStorage, requestAccess, onSave = { event, scope ->
                                    if (event.reminders.isNotEmpty()) requestNotifications()
                                    model.save(event, scope)
                                }, model::delete, model::closeEditor, { value ->
                                    if (value.reminders.isNotEmpty() && value.reminders != editor.draft.reminders) {
                                        requestNotifications()
                                    }
                                    model.draft(value)
                                }, editor.draft, state.preferences.calendarRules,
                                state.encryptedCalendars, state.encryptedCategoryCounts, fileAction, exportEvent.takeUnless { editor.isAccount },
                                onMove = { model.moves.open() },
                                privateCalendars = state.privateCalendars, hiddenCalendars = state.preferences.hiddenCalendars)
                        }
                        state.settings -> {
                            BackHandler { model.settings(false) }
                            SettingsScreen(state, model, requestAccess, pickFile, requestNotifications, transferFile)
                        }
                        else -> {
                            BackHandler(enabled = state.query != null) { model.search(null) }
                            CalendarScreen(state, model)
                        }
                    }
                    SnackbarHost(messages, Modifier.align(Alignment.BottomCenter).padding(8.dp))
                }
            }
            val prompt = state.prompt
            if (prompt == null && state.storageChange != null) StorageChangeDialog(state, model, requestAccess)
            if (prompt != null) key(prompt) {
                CalendarPrompt(prompt, state, model) {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)))
                }
            }
        }
    }
}
