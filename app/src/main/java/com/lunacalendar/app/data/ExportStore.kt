package com.lunacalendar.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.lunacalendar.app.model.*
import java.nio.ByteBuffer
import java.security.KeyStore
import java.time.LocalDateTime
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

private const val ALIAS = "com.lunacalendar.export.schedules.v1"

private val planFields = setOf(
    "format", "system", "encrypted", "private", "holidayCountries", "files", "folder", "every",
    "unit", "start", "next", "enabled", "last", "issue", "password",
)

private fun scheduleKey(create: Boolean): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
    check(create)
    val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        .apply { init(spec) }.generateKey()
}

// Authenticate the folder, scope and format together. No event content or vault secret belongs
// here. Keep the backup password separately sealed even when listing or updating a schedule.
@SuppressLint("UseKtx") // KTX discards the commit result. A failed write must not report success.
internal class ExportStore(
    context: Context,
    private val key: (Boolean) -> SecretKey = ::scheduleKey,
) {
    private val storage = context.getSharedPreferences("export-schedules", Context.MODE_PRIVATE)
    private val secret by lazy { key(storage.all.isEmpty()) }
    fun exists() = storage.all.isNotEmpty()

    private fun seal(purpose: String, bytes: ByteArray): String = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        check(cipher.iv.size == 12)
        cipher.updateAAD(purpose.toByteArray())
        Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(bytes))
    } finally { bytes.fill(0) }

    private fun open(purpose: String, sealed: String): ByteArray {
        val raw = Base64.getDecoder().decode(sealed)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, raw, 0, 12))
        cipher.updateAAD(purpose.toByteArray())
        return cipher.doFinal(raw, 12, raw.size - 12)
    }

    private fun read(id: String): JSONObject {
        val bytes = open("plan:$id", checkNotNull(storage.getString(id, null)))
        return try { JSONObject(bytes.decodeToString()) } finally { bytes.fill(0) }
    }

    fun plans(): List<ExportPlan> = storage.all.keys.sorted().map { id -> plan(id, read(id)) }

    private fun plan(id: String, json: JSONObject): ExportPlan {
        fun ids(field: String) = json.getJSONArray(field).let { values ->
            (0 until values.length()).mapTo(linkedSetOf()) { values.getLong(it) }
        }
        // Reject unknown scope restrictions instead of silently broadening a scheduled export.
        require(json.keys().asSequence().all { it in planFields })
        val countries = json.getJSONArray("holidayCountries")
        val options = ExportOptions(
            format = TransferFile.valueOf(json.getString("format")),
            system = ids("system"),
            encryptedCalendars = ids("encrypted"),
            attachments = json.getBoolean("files"),
            privateCalendars = ids("private"),
            holidayCountries = (0 until countries.length()).mapTo(linkedSetOf(), countries::getString),
        )
        return ExportPlan(id, options, json.getString("folder"), json.getInt("every"),
            ExportUnit.valueOf(json.getString("unit")), LocalDateTime.parse(json.getString("start")),
            LocalDateTime.parse(json.getString("next")), json.getBoolean("enabled"),
            if (json.has("last")) json.getLong("last") else null,
            if (json.has("issue")) json.getString("issue") else null).also { it.validate() }
    }

    fun password(id: String): CharArray {
        val bytes = open("password:$id", read(id).getString("password"))
        return try {
            check(bytes.size % 2 == 0)
            val chars = ByteBuffer.wrap(bytes).asCharBuffer()
            CharArray(chars.remaining()).also { chars.get(it) }
        } finally { bytes.fill(0) }
    }

    fun put(plan: ExportPlan, password: CharArray? = null) {
        try {
            plan.validate()
            val json = JSONObject().put("format", plan.format.name)
                .put("system", JSONArray(plan.options.system.orEmpty().toList()))
                .put("encrypted", JSONArray(plan.options.encryptedCalendars.orEmpty().toList()))
                .put("private", JSONArray(plan.options.privateCalendars.orEmpty().toList()))
                .put("holidayCountries", JSONArray(plan.options.holidayCountries.toList()))
                .put("files", plan.options.attachments).put("folder", plan.folder)
                .put("every", plan.every).put("unit", plan.unit.name)
                .put("start", plan.start.toString()).put("next", plan.next.toString())
                .put("enabled", plan.enabled).put("last", plan.last)
                .put("issue", plan.issue)
            if (plan.format == TransferFile.BACKUP) {
                val protected = if (password == null) read(plan.id).getString("password") else {
                    require(password.size >= 8)
                    val raw = ByteArray(password.size * 2)
                    ByteBuffer.wrap(raw).asCharBuffer().put(password)
                    seal("password:${plan.id}", raw)
                }
                json.put("password", protected)
            }
            val encrypted = seal("plan:${plan.id}", json.toString().toByteArray())
            check(storage.edit().putString(plan.id, encrypted).commit())
        } finally { password?.fill('\u0000') }
    }

    // Registration can fail after a write. Restore the original encrypted record including
    // its sealed password, without ever decoding the old password in the scheduler.
    fun replace(plan: ExportPlan, password: CharArray? = null, register: () -> Unit) {
        val previous = storage.getString(plan.id, null)
        try {
            put(plan, password)
            register()
        } catch (failure: Exception) {
            check(storage.edit().putString(plan.id, previous).commit())
            throw failure
        }
    }

    fun clear() {
        check(storage.edit().clear().commit())
    }

    fun remove(ids: Set<String>) {
        val editor = storage.edit()
        ids.forEach { editor.remove(it) }
        check(editor.commit())
    }
}
