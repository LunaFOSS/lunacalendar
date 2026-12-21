package com.lunacalendar.app.data

import android.app.KeyguardManager
import android.os.Build
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import javax.crypto.SecretKeyFactory
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DevicePasswordKeyTest {
    @Test fun generatedKeyRequiresDeviceAuthenticationAndCannotBeExported() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        val keys = AndroidPasswordKeys("test.password." + UUID.randomUUID())
        try {
            val key = keys.create(0)
            assertNull(key.encoded)
            val factory = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
            val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
            assertTrue(info.isUserAuthenticationRequired)
            assertTrue(info.userAuthenticationValidityDurationSeconds in 1..10)
            if (Build.VERSION.SDK_INT >= 30) {
                assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                    info.userAuthenticationType)
            }
            if (Build.VERSION.SDK_INT >= 35) assertTrue(info.isUnlockedDeviceRequired)
        } finally {
            keys.remove(0)
        }
        assertNull(keys.load(0))
    }
}
