package com.lunacalendar.core.vault

import com.lunacalendar.core.Event
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.DigestOutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private val random = SecureRandom()
private const val SALT_BYTES = 16
private const val NONCE_BYTES = 12
private const val TAG_BYTES = 16
private val json = Json { encodeDefaults = true }

@Serializable
private data class Draft(val initial: Event, val draft: Event)

private fun cipher(mode: Int, key: ByteArray, header: ByteArray, size: Int) = Cipher.getInstance("AES/GCM/NoPadding").apply {
    val nonce = GCMParameterSpec(TAG_BYTES * 8, header, size - NONCE_BYTES, NONCE_BYTES)
    init(mode, SecretKeySpec(key, "AES"), nonce)
    updateAAD(header, 0, size)
}

internal class VaultKey private constructor(val salt: ByteArray, val bytes: ByteArray) : Closeable {
    fun copy() = VaultKey(salt, bytes.copyOf())

    override fun close() = bytes.fill(0)

    fun sealDraft(initial: Event, draft: Event): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val plaintext = json.encodeToString(Draft.serializer(), Draft(initial, draft)).encodeToByteArray()
        try {
            return nonce + draftCipher(Cipher.ENCRYPT_MODE, nonce).doFinal(plaintext)
        } finally {
            plaintext.fill(0)
        }
    }

    fun openDraft(bytes: ByteArray): Pair<Event, Event> {
        if (bytes.size < NONCE_BYTES + TAG_BYTES) throw VaultAuthenticationException()
        val plaintext = try {
            draftCipher(Cipher.DECRYPT_MODE, bytes).doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES)
        } catch (_: GeneralSecurityException) {
            throw VaultAuthenticationException()
        }
        try {
            val draft = json.decodeFromString(Draft.serializer(), plaintext.decodeToString())
            return draft.initial to draft.draft
        } catch (_: Exception) {
            throw VaultAuthenticationException()
        } finally {
            plaintext.fill(0)
        }
    }

    private fun draftCipher(mode: Int, nonce: ByteArray): Cipher {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(bytes, "HmacSHA256"))
        val subkey = mac.doFinal("com.lunacalendar.vault.draft.v1".encodeToByteArray())
        try {
            return cipher(mode, subkey, nonce, NONCE_BYTES)
        } finally {
            subkey.fill(0)
        }
    }

    companion object {
        fun derive(password: CharArray, salt: ByteArray = ByteArray(SALT_BYTES).also(random::nextBytes)): VaultKey {
            require(password.isNotEmpty())
            val spec = PBEKeySpec(password, salt, 600_000, 256)
            try {
                val secret = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec)
                return VaultKey(salt, secret.encoded)
            } finally {
                spec.clearPassword()
            }
        }
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal class VaultFile(file: File) {
    private val target = file.absoluteFile

    fun exists(): Boolean = target.exists()

    fun delete() = synchronized(publication) { Files.deleteIfExists(target.toPath()) }

    fun read(password: CharArray, accept: (VaultKey, VaultData, ByteArray) -> Unit) {
        val contents = target.inputStream().use { stream ->
            val size = stream.channel.size()
            if (size !in (HEADER_BYTES + TAG_BYTES).toLong()..MAX_BYTES.toLong()) throw VaultAuthenticationException()
            try {
                ByteArray(size.toInt()).also { DataInputStream(stream).readFully(it) }
            } catch (_: EOFException) {
                throw VaultAuthenticationException()
            }
        }
        val header = ByteBuffer.wrap(contents)
        if (header.int != MAGIC || header.int != VERSION) throw VaultAuthenticationException()
        val salt = ByteArray(SALT_BYTES).also { header.get(it) }
        VaultKey.derive(password, salt).use { key ->
            val cipher = cipher(Cipher.DECRYPT_MODE, key.bytes, contents, HEADER_BYTES)
            val plaintext = try {
                cipher.doFinal(contents, HEADER_BYTES, contents.size - HEADER_BYTES)
            } catch (_: GeneralSecurityException) {
                throw VaultAuthenticationException()
            }
            val data = try {
                json.decodeFromStream(VaultData.serializer(), plaintext.inputStream()).snapshot()
            } catch (_: Exception) {
                // Parser exceptions can include the input.
                throw VaultAuthenticationException()
            } finally {
                plaintext.fill(0)
            }
            accept(key, data, sha256().digest(contents))
        }
    }

    fun write(key: VaultKey, data: VaultData, previous: ByteArray?, checkCurrent: () -> Unit): ByteArray {
        val directory = checkNotNull(target.parentFile)
        Files.createDirectories(directory.toPath())
        val staging = Files.createTempFile(directory.toPath(), ".vault-", ".tmp").toFile()
        try {
            val digest = sha256()
            staging.outputStream().use { stream ->
                val output = DigestOutputStream(stream, digest)
                val header = ByteBuffer.allocate(HEADER_BYTES)
                    .putInt(MAGIC).putInt(VERSION).put(key.salt)
                    .put(ByteArray(NONCE_BYTES).also(random::nextBytes)).array()
                output.write(header)
                val cipher = cipher(Cipher.ENCRYPT_MODE, key.bytes, header, HEADER_BYTES)
                json.encodeToStream(VaultData.serializer(), data, EncryptingStream(output, cipher))
                output.write(cipher.doFinal())
                stream.fd.sync()
            }
            synchronized(publication) {
                if (previous != null && !previous.contentEquals(currentDigest())) throw VaultAuthenticationException()
                checkCurrent()
                if (previous == null) {
                    // ATOMIC_MOVE can replace an existing file even without REPLACE_EXISTING.
                    Files.move(staging.toPath(), target.toPath())
                } else {
                    Files.move(staging.toPath(), target.toPath(), ATOMIC_MOVE)
                }
            }
            return digest.digest()
        } finally {
            staging.delete()
        }
    }

    private fun currentDigest(): ByteArray {
        val digest = sha256()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        target.inputStream().use { stream ->
            if (stream.channel.size() > MAX_BYTES) throw VaultAuthenticationException()
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }

    private class EncryptingStream(private val output: OutputStream, private val cipher: Cipher) : OutputStream() {
        private var available = MAX_BYTES - HEADER_BYTES - TAG_BYTES

        override fun write(b: Int) = write(byteArrayOf(b.toByte()))

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len > available) throw IOException("Vault too large")
            available -= len
            cipher.update(b, off, len)?.let { output.write(it) }
        }
    }

    private companion object {
        const val MAGIC = 0x4c554e41
        const val VERSION = 1
        const val HEADER_BYTES = 8 + SALT_BYTES + NONCE_BYTES
        const val MAX_BYTES = 16 * 1024 * 1024
        val publication = Any()
        fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")
    }
}
