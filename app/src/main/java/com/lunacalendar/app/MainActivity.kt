package com.lunacalendar.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import com.lunacalendar.app.data.parseCalendarRequest
import com.lunacalendar.app.ui.CalendarViewModel
import com.lunacalendar.app.ui.LunaApp
import com.lunacalendar.app.widget.widgetTarget

class MainActivity : FragmentActivity() {
    private val model: CalendarViewModel by viewModels { ViewModelProvider.AndroidViewModelFactory(application) }
    private val changes = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) model.lock() else model.resume()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (model.state.value.preferences.blockScreenshots) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        if (savedInstanceState == null) navigate(intent)
        val authentication = DeviceAuthentication(this)
        setContent { LunaApp(model, authentication::authenticate) }
    }

    private fun navigate(intent: Intent) {
        val widget = widgetTarget(intent)
        if (widget != null) model.openWidget(widget)
        else parseCalendarRequest(intent)?.let(model::handle)
    }

    override fun onDestroy() {
        if (isChangingConfigurations) model.state.value.credentialRequest?.let { model.credentialResult(it, false) }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        navigate(intent)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(this, changes, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        model.resume()
    }

    override fun onStop() {
        unregisterReceiver(changes)
        if (!isChangingConfigurations) model.background()
        super.onStop()
    }
}
