package com.lunacalendar.app.widget

import android.security.keystore.KeyInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import java.time.LocalDate
import java.util.UUID
import javax.crypto.SecretKeyFactory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetCacheKeyTest {
    @Test fun dedicatedKeysAreNonExportableAndSupportBackgroundProjectionReads() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test.widget." + UUID.randomUUID()
        val folder = context.noBackupFilesDir.resolve(name)
        val keys = AndroidWidgetKeys(name)
        val cache = WidgetCache(folder, keys, { 100L })
        val today = LocalDate.now()
        val window = DateWindow(today, today.plusDays(1))
        val event = Event(id = 123, title = "Hidden", start = today.atTime(9, 0), end = today.atTime(10, 0))
        val config = WidgetConfig(privacy = WidgetPrivacy.BUSY)
        try {
            cache.save(7, config, listOf(event), window)
            for (key in listOf(keys.encryption(false), keys.handles(false))) {
                assertNull(checkNotNull(key).encoded)
                val factory = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
                val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
                assertFalse(info.isUserAuthenticationRequired)
            }
            val restored = WidgetCache(folder, AndroidWidgetKeys(name), { 200L })
            val row = restored.read(7, config, window)!!.single()
            assertEquals("Encrypted event", row.title)
            assertEquals(event, restored.resolve(7, row.token!!, listOf(event)))
            val selection = cache.sealSelection(7, emptySet())
            assertTrue(restored.openSelection(7, selection).isEmpty())
        } finally {
            cache.destroy()
        }
        assertNull(keys.encryption(false))
        assertNull(keys.handles(false))
    }
}
