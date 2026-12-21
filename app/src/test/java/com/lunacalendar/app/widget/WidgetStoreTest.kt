package com.lunacalendar.app.widget

import android.content.Context
import androidx.core.content.edit
import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.model.MarkerStyle
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetStoreTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private fun store() = WidgetStore(app, WidgetCache(app))
    private val mixed = EventMarkers(defaultStyle = MarkerStyle.CORNERS, privateStyle = MarkerStyle.HIDDEN,
        encryptedStyle = MarkerStyle.COMPACT, holidayStyle = MarkerStyle.FULL_ICONS)

    @Test fun independentWidgetsCanReturnToFollowingTheCalendar() {
        val options = WidgetConfig(eventMarkers = mixed, wrapTitles = true, agendaDays = 6)
        val other = WidgetConfig(eventMarkers = EventMarkers(privateStyle = MarkerStyle.COMPACT))
        val widgets = store()
        assertNull(widgets.config(7).eventMarkers)
        widgets.put(7, options)
        widgets.put(8, other)
        assertEquals(options, store().config(7))
        assertEquals(other, store().config(8))
        widgets.put(7, options.copy(eventMarkers = null))
        assertEquals(options.copy(eventMarkers = null), store().config(7))
        assertEquals(other, store().config(8))
        widgets.remove(8)
        assertNull(store().config(8).eventMarkers)
    }

    @Test fun clearingEncryptedDataKeepsTheWidgetStyleAndOtherDisplayOptions() {
        val options = WidgetConfig(eventMarkers = mixed, system = setOf(5L), wrapTitles = true,
            privateCalendars = setOf(-2L), holidayCalendars = setOf("US"), privacy = WidgetPrivacy.BUSY)
        val widgets = store()
        widgets.put(7, options)
        widgets.forgetEncrypted()
        assertEquals(options.copy(privacy = WidgetPrivacy.HIDDEN), store().config(7))
    }

    @Test fun unrecognizedStylesFallBackWithoutChangingPrivacyOrSelections() {
        val options = WidgetConfig(system = emptySet(), privateCalendars = setOf(-2L),
            privacy = WidgetPrivacy.INDICATORS, wrapTitles = true)
        val widgets = store()
        widgets.put(7, options)
        val prefs = app.getSharedPreferences("widgets", Context.MODE_PRIVATE)
        val json = JSONObject(prefs.getString("widget:7", null)!!)
        assertFalse(json.has("eventMarkers"))
        fun withMarkers(value: JSONObject): WidgetConfig {
            prefs.edit { putString("widget:7", json.put("eventMarkers", value).toString()) }
            return widgets.config(7)
        }
        assertEquals(options, withMarkers(JSONObject().put("default", "UNKNOWN")))
        assertEquals(options, withMarkers(JSONObject().put("holiday", "CORNERS")))
        val custom = JSONObject().put("default", "BACKGROUNDS").put("private", "UNKNOWN").put("holiday", "HIDDEN")
        assertEquals(options.copy(eventMarkers = EventMarkers(MarkerStyle.BACKGROUNDS,
            holidayStyle = MarkerStyle.HIDDEN)), withMarkers(custom))
    }
}
