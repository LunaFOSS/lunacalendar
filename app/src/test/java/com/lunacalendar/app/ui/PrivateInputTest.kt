package com.lunacalendar.app.ui

import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PrivateInputTest {
    // Keep Android's UI dispatcher here. The Compose test clock changes IME command ordering.
    @Test fun tapsAndNextKeepTheKeyboardOpenUntilDone() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().windowFocusChanged(true).use { controller ->
            ShadowChoreographer.setPaused(true)
            val activity = controller.get()
            val visibility = mutableListOf<Boolean>()
            shadowOf(activity.getSystemService(InputMethodManager::class.java))
                .setSoftInputVisibilityHandler { visibility.add(it) }
            lateinit var view: View
            var location = Offset.Unspecified
            var url = Offset.Unspecified
            activity.setContent {
                view = LocalView.current
                PrivateInput {
                    Column {
                        Box(Modifier.onGloballyPositioned { location = it.boundsInRoot().center }) {
                            EventField("Location", "", true, true) {}
                        }
                        Box(Modifier.onGloballyPositioned { url = it.boundsInRoot().center }) {
                            EventField("URL", "", true, true, uri = true) {}
                        }
                    }
                }
            }
            fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            fun tap(at: Offset) {
                val start = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
                    view.dispatchTouchEvent(event)
                    event.recycle()
                    settle()
                }
            }
            fun action(expected: Int) {
                val info = EditorInfo()
                val connection = checkNotNull(view.onCreateInputConnection(info))
                assertEquals(expected, info.imeOptions and EditorInfo.IME_MASK_ACTION)
                assertTrue(info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
                if (expected == EditorInfo.IME_ACTION_DONE) {
                    assertEquals(InputType.TYPE_TEXT_VARIATION_URI, info.inputType and InputType.TYPE_MASK_VARIATION)
                }
                connection.performEditorAction(expected)
                settle()
            }
            settle()
            tap(location)
            tap(url)
            tap(location)
            action(EditorInfo.IME_ACTION_NEXT)
            assertEquals(listOf(true), visibility)
            action(EditorInfo.IME_ACTION_DONE)
            assertEquals(listOf(true, false), visibility)
        }
    }
}
