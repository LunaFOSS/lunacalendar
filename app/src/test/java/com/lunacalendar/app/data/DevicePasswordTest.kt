package com.lunacalendar.app.data

import android.app.KeyguardManager
import android.content.Context
import java.io.File
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DevicePasswordTest {
    @get:Rule val directory = TemporaryFolder()
    private lateinit var file: File
    private lateinit var manager: KeyguardManager
    private lateinit var password: DevicePassword
    private val keys = FakeKeys()
    private val original get() = "test \u0000 🔐 密碼".toCharArray()

    @Before fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        manager = context.getSystemService(KeyguardManager::class.java)
        shadowOf(manager).setIsDeviceSecure(true)
        shadowOf(manager).setIsDeviceLocked(false)
        file = directory.root.resolve("saved")
        password = DevicePassword(file, manager, keys)
    }

    @Test fun storesOnlyCiphertextAndClearsInput() {
        val value = original
        password.save(value)
        assertTrue(value.all { it == '\u0000' })
        assertTrue(password.exists())
        assertEquals(listOf(file), directory.root.listFiles()?.toList())
        assertFalse(file.readText(Charsets.UTF_16BE).contains(String(original)))
        assertArrayEquals(original, DevicePassword(file, manager, keys).read())
        val encrypted = file.readBytes()
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        file.writeBytes(encrypted)
        assertThrows(GeneralSecurityException::class.java) { password.read() }
        file.writeBytes(encrypted.copyOf(4))
        assertThrows(IllegalArgumentException::class.java) { password.read() }
    }

    @Test fun unsupportedPasswordFormatIsRejectedBeforeKeyAccess() {
        password.save(original)
        file.writeBytes(file.readBytes().apply { this[0] = 0 })
        keys.afterKeyAccess = { fail("Unexpected key access") }
        assertThrows(IllegalArgumentException::class.java) { password.read() }
    }

    @Test fun noSecureScreenLockOrLockedDeviceRejectsPasswordAccess() {
        shadowOf(manager).setIsDeviceSecure(false)
        assertFalse(password.available())
        val rejected = original
        assertThrows(IllegalStateException::class.java) { password.save(rejected) }
        assertTrue(rejected.all { it == '\u0000' })
        assertTrue(keys.values.isEmpty())
        assertFalse(password.exists())
        shadowOf(manager).setIsDeviceSecure(true)
        password.save(original)
        shadowOf(manager).setIsDeviceLocked(true)
        assertThrows(IllegalStateException::class.java) { password.read() }
        assertThrows(IllegalStateException::class.java) { password.save(original) }
        password.forget()
        assertTrue(keys.values.isEmpty())
        assertFalse(password.exists())
    }

    @Test fun inactiveRequestsCannotPublishOrReplaceAStoredPassword() {
        password.save(original)
        val previous = file.readBytes()
        var active = true
        keys.afterKeyAccess = { active = false }
        val next = "cancelled".toCharArray()
        assertThrows(IllegalStateException::class.java) { password.save(next) { active } }
        assertTrue(next.all { it == '\u0000' })
        assertArrayEquals(previous, file.readBytes())
        assertEquals(listOf(file), directory.root.listFiles()?.toList())
        active = true
        assertThrows(IllegalStateException::class.java) { password.read { active } }
        keys.afterKeyAccess = {}
        assertArrayEquals(original, password.read())
    }

    @Test fun aMissingKeyRequiresReEnrollmentAndRotationInvalidatesPreviousFiles() {
        password.save(original)
        keys.values.clear()
        assertThrows(IllegalStateException::class.java) { password.read() }
        assertTrue(keys.values.isEmpty())
        password.save(original)
        val previous = file.readBytes()
        password.save("replacement".toCharArray())
        assertArrayEquals("replacement".toCharArray(), password.read())
        assertEquals(1, keys.values.size)
        file.writeBytes(previous)
        assertThrows(IllegalStateException::class.java) { password.read() }
        password.forget()
        assertFalse(password.exists())
        assertTrue(keys.values.isEmpty())
    }

    private class FakeKeys : PasswordKeys {
        val values = mutableMapOf<Int, SecretKey>()
        var afterKeyAccess: () -> Unit = {}

        override fun create(slot: Int): SecretKey {
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            values[slot] = key
            afterKeyAccess()
            return key
        }

        override fun load(slot: Int) = values[slot].also { afterKeyAccess() }

        override fun remove(slot: Int) {
            values.remove(slot)
        }
    }
}
