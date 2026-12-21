package com.lunacalendar.app.widget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.lunacalendar.app.DeviceAuthentication
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.ui.*
import kotlinx.coroutines.*

// Only the launcher configuration entry point is exported. An intent supplied to it
// cannot trigger a reveal or bypass the user's Save action.
class WidgetRevealActivity : WidgetSetupActivity()

private class WidgetForm : ViewModel() {
    val markerEditor = WidgetMarkerEditor()
    var config by mutableStateOf<WidgetConfig?>(null)
    var pending by mutableStateOf(false)
}

open class WidgetSetupActivity : FragmentActivity() {
    private val graph get() = (application as LunaApplication).graph
    private val reveal get() = this is WidgetRevealActivity
    private val model by viewModels<CalendarViewModel> {
        viewModelFactory { initializer { CalendarViewModel(application, graph.password, widgetOnly = true) } }
    }
    private val form by viewModels<WidgetForm> { viewModelFactory { initializer { WidgetForm() } } }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            model.lock()
            form.pending = false
            if (reveal) finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        setResult(RESULT_CANCELED, result)
        val kind = if (id > 0) graph.widgets.kind(id) else null
        if (kind == null || intent.action != (if (reveal) WIDGET_ACTION else AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)) {
            finish()
            return
        }
        if (model.state.value.preferences.blockScreenshots) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val authentication = DeviceAuthentication(this)
        setContent {
            val state by model.state.collectAsState()
            val snackbar = remember { SnackbarHostState() }
            var saving by remember { mutableStateOf(false) }
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                model.resume()
            }
            LaunchedEffect(id) {
                if (form.config != null) return@LaunchedEffect
                val config = withContext(Dispatchers.IO) {
                    runCatching { graph.widgets.config(id) }.getOrNull()
                }
                if (reveal) {
                    if (config == null || config.revealMinutes == 0 || !state.vaultExists) {
                        finish()
                        return@LaunchedEffect
                    }
                    form.pending = true
                    model.unlock()
                } else if (config == null) model.message("Choose calendars again")
                form.config = config ?: WidgetConfig(system = emptySet())
            }
            state.credentialRequest?.let { request ->
                LaunchedEffect(request) { model.confirmDevice(request, authentication::authenticate) }
            }
            LaunchedEffect(state.message) {
                state.message?.let { snackbar.showSnackbar(it); model.clearMessage() }
            }
            val config = form.config
            // Observe the actual model after dismissing the password UI. Cancellation leaves
            // the setup draft intact and never publishes a privileged configuration.
            LaunchedEffect(form.pending, state.prompt, state.unlocked, config) {
                if (!form.pending || config == null || model.state.value.prompt != null) return@LaunchedEffect
                if (config.normalized().hasEncryptedData && !model.state.value.unlocked) {
                    form.pending = false
                    if (reveal) finish()
                    return@LaunchedEffect
                }
                saving = true
                try {
                    // A new widget set up without calendar permission can show Luna events on its own.
                    // Granting permission later must not add unselected System calendars to that widget.
                    val localOnly = !state.calendarAccess && !graph.widgets.configured(id) &&
                        (config.privateCalendars?.isEmpty() != true || config.hasEncryptedData ||
                            config.visibleHolidays(state.preferences).isNotEmpty())
                    val selected = if (localOnly) config.copy(system = emptySet()) else config
                    model.applyWidget(id, selected.normalized(), reveal)
                    setResult(RESULT_OK, result)
                    finish()
                } catch (failure: Exception) {
                    ensureActive()
                    if (reveal) {
                        android.widget.Toast.makeText(this@WidgetSetupActivity, "Could not reveal events",
                            android.widget.Toast.LENGTH_SHORT).show()
                        finish()
                    } else {
                        model.lock()
                        model.message("Could not update widget. Try again.")
                    }
                } finally {
                    saving = false
                    form.pending = false
                }
            }
            LunaTheme(state.preferences) {
                PrivateInput {
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                            val prompt = state.prompt
                            if (prompt != null) {
                                PasswordPrompt(prompt, state, model)
                            } else if (config == null || reveal) {
                                CircularProgressIndicator(Modifier.align(Alignment.Center))
                            } else {
                                WidgetOptions(kind, state.copy(calendarBusy = saving || form.pending), config,
                                    markerEditor = form.markerEditor,
                                    change = { form.config = it }, unlock = model::unlock,
                                    requestAccess = { permission.launch(calendarPermissions) }, cancel = ::finish,
                                    save = {
                                        if (config.normalized().hasEncryptedData && !state.unlocked) model.unlock()
                                        form.pending = true
                                    })
                            }
                            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(8.dp))
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        model.resume()
    }

    override fun onStop() {
        unregisterReceiver(screenOff)
        if (!isChangingConfigurations) model.background()
        super.onStop()
    }

    override fun onDestroy() {
        if (isChangingConfigurations) model.state.value.credentialRequest?.let { model.credentialResult(it, false) }
        super.onDestroy()
    }
}
