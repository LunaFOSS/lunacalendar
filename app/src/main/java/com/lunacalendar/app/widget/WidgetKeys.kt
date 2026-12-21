package com.lunacalendar.app.widget

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

internal interface WidgetKeys {
    fun encryption(create: Boolean): SecretKey?
    fun handles(create: Boolean): SecretKey?
    fun destroy()
}

// These aliases authorize background reads of the opt-in projection only. No widget operation
// accepts the vault key, the vault password or the biometric password wrapping key.
internal class AndroidWidgetKeys(private val prefix: String = "com.lunacalendar.widgets") : WidgetKeys {
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    override fun encryption(create: Boolean): SecretKey? {
        val alias = "$prefix.cache"
        val existing = store.getKey(alias, null) as? SecretKey
        if (existing != null || !create) return existing
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    override fun handles(create: Boolean): SecretKey? {
        val alias = "$prefix.handles"
        val existing = store.getKey(alias, null) as? SecretKey
        if (existing != null || !create) return existing
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setKeySize(256).setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    override fun destroy() {
        try { store.deleteEntry("$prefix.cache") } finally { store.deleteEntry("$prefix.handles") }
    }
}
