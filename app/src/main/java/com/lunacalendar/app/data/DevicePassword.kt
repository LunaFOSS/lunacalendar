package com.lunacalendar.app.data

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class DevicePassword(
    private val file: File,
    private val keyguard: KeyguardManager?,
    private val keys: PasswordKeys,
) : PasswordStore {
    constructor(context: Context) : this(
        context.noBackupFilesDir.resolve("device-password"),
        context.getSystemService(KeyguardManager::class.java),
        AndroidPasswordKeys("com.lunacalendar.password"),
    )

    private val staging = File(file.parentFile, file.name + ".new")

    override fun available() = keyguard?.isDeviceSecure == true
    override fun exists() = file.isFile

    private fun checkAccess(active: () -> Boolean) {
        check(active() && available() && keyguard?.isDeviceLocked == false)
    }

    @Synchronized
    override fun save(password: CharArray, active: () -> Boolean) {
        try {
            checkAccess(active)
            require(password.size in 1..MAX_CHARS)
            // Rotate between two aliases so an interrupted replacement leaves the original key usable.
            val previous = if (exists()) file.inputStream().use {
                it.read()
                it.read()
            } else -1
            val slot = if (previous == 0) 1 else 0
            val header = byteArrayOf(VERSION, slot.toByte())
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, keys.create(slot))
            cipher.updateAAD(header)
            val nonce = cipher.iv
            check(nonce.size == IV_SIZE)
            val bytes = ByteArray(password.size * 2)
            val encrypted = try {
                ByteBuffer.wrap(bytes).asCharBuffer().put(password)
                cipher.doFinal(bytes)
            } finally {
                bytes.fill(0)
            }
            try {
                staging.outputStream().use {
                    it.write(header)
                    it.write(nonce)
                    it.write(encrypted)
                    it.fd.sync()
                }
                checkAccess(active)
                Files.move(staging.toPath(), file.toPath(), ATOMIC_MOVE)
            } finally {
                staging.delete()
            }
            keys.remove(1 - slot)
        } finally {
            password.fill('\u0000')
        }
    }

    @Synchronized
    override fun read(active: () -> Boolean): CharArray {
        checkAccess(active)
        val data = file.inputStream().use { stream ->
            val length = stream.channel.size()
            require(length in (OVERHEAD + 2).toLong()..(OVERHEAD + MAX_CHARS * 2).toLong() && length % 2 == 0L)
            ByteArray(length.toInt()).also { DataInputStream(stream).readFully(it) }
        }
        val slot = data[1].toInt()
        require(data[0] == VERSION && slot in 0..1)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, checkNotNull(keys.load(slot)), GCMParameterSpec(TAG_BITS, data, 2, IV_SIZE))
        cipher.updateAAD(data, 0, 2)
        val bytes = cipher.doFinal(data, 2 + IV_SIZE, data.size - (2 + IV_SIZE))
        try {
            checkAccess(active)
            return CharArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).asCharBuffer().get(it) }
        } finally {
            bytes.fill(0)
        }
    }

    @Synchronized
    override fun forget() {
        try {
            Files.deleteIfExists(file.toPath())
            Files.deleteIfExists(staging.toPath())
        } finally {
            try {
                keys.remove(0)
            } finally {
                keys.remove(1)
            }
        }
    }

    private companion object {
        const val VERSION: Byte = 2
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
        const val OVERHEAD = 2 + IV_SIZE + TAG_BITS / 8
        const val MAX_CHARS = 65536
    }
}

internal interface PasswordKeys {
    fun create(slot: Int): SecretKey
    fun load(slot: Int): SecretKey?
    fun remove(slot: Int)
}

internal class AndroidPasswordKeys(private val prefix: String) : PasswordKeys {
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    override fun create(slot: Int): SecretKey {
        val spec = KeyGenParameterSpec.Builder("$prefix.$slot",
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
            .apply {
                // The prompt runs before the vault verifies the password and initializes this cipher.
                if (Build.VERSION.SDK_INT >= 30) {
                    setUserAuthenticationParameters(10,
                        KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                } else {
                    @Suppress("DEPRECATION")
                    setUserAuthenticationValidityDurationSeconds(10)
                }
                if (Build.VERSION.SDK_INT >= 35) setUnlockedDeviceRequired(true)
            }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    override fun load(slot: Int) = store.getKey("$prefix.$slot", null) as? SecretKey

    override fun remove(slot: Int) {
        store.deleteEntry("$prefix.$slot")
    }
}
