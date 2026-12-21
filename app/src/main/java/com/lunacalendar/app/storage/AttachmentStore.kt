package com.lunacalendar.app.storage

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.lunacalendar.core.Attachment
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Files always enter the sandbox as ciphertext, even if Encrypt is checked after adding a file.
// The only persistent copy of an encrypted event's file key is inside its authenticated vault record.
internal class AttachmentStore(context: Context) {
    private val resolver = context.contentResolver
    private val directory = context.noBackupFilesDir.resolve("attachments")
    private val random = SecureRandom()

    private fun path(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return directory.resolve(id)
    }

    fun attach(uri: Uri): Attachment {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }?.filterNot { it.isISOControl() || it == '/' || it == '\\' }?.trim()?.take(200).orEmpty()
        val type = resolver.getType(uri) ?: "application/octet-stream"
        return checkNotNull(resolver.openInputStream(uri)).use { store(name.ifBlank { "Attachment" }, type, it) }
    }

    internal fun store(name: String, type: String, input: InputStream): Attachment {
        val id = UUID.randomUUID().toString()
        val target = path(id)
        val key = ByteArray(32).also(random::nextBytes)
        val buffer = ByteArray(64 * 1024)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        var size = 0L
        try {
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            check(cipher.iv.size == 12)
            cipher.updateAAD(id.toByteArray())
            directory.mkdirs()
            target.outputStream().use { out ->
                out.write(cipher.iv)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    size += count
                    if (size > MAX_SIZE) throw TooLarge()
                    cipher.update(buffer, 0, count)?.let(out::write)
                }
                out.write(cipher.doFinal())
                out.fd.sync()
            }
            return Attachment(id, name, type, size, Base64.getEncoder().encodeToString(key))
        } catch (error: Exception) {
            target.delete()
            throw error
        } finally {
            key.fill(0)
            buffer.fill(0)
        }
    }

    internal fun read(file: Attachment): ByteArray {
        val target = path(file.id)
        require(file.size in 0..MAX_SIZE && target.length() == file.size + 12 + 16)
        val input = target.readBytes()
        val key = Base64.getDecoder().decode(file.key)
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, input, 0, 12))
                updateAAD(file.id.toByteArray())
                doFinal(input, 12, input.size - 12)
            }
        } finally {
            key.fill(0)
        }
    }

    fun export(file: Attachment, uri: Uri, active: () -> Boolean) {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        check(active())
        val bytes = read(file)
        try {
            check(active())
            checkNotNull(resolver.openOutputStream(uri, "wt")).use {
                check(active())
                it.write(bytes)
            }
        } finally {
            bytes.fill(0)
        }
    }

    fun remove(file: Attachment) { path(file.id).delete() }

    // The locked vault cannot enumerate attachments. Preserve every file referenced by
    // an ordinary event, including those whose provider is currently unavailable.
    fun removeVaultFiles(ordinary: Set<String>) {
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.name !in ordinary) Files.deleteIfExists(file.toPath())
        }
    }
    class TooLarge : IllegalArgumentException()
    private companion object { const val MAX_SIZE = 16L * 1024 * 1024 }
}
