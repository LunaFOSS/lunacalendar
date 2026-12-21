package com.lunacalendar.core

import com.lunacalendar.core.vault.VaultKey
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val MAGIC = 0x4c43424b // LCBK
private const val VERSION = 2
private const val HEADER = 24
private const val BLOCK = 64 * 1024
private const val TAG = 16

/** Consumes up to four bytes. Callers can mark and reset a buffered stream. */
fun isCalendarBackup(input: InputStream): Boolean = try {
    DataInputStream(input).readInt() == MAGIC
} catch (_: EOFException) {
    false
}

// The version fixes the KDF and chunk size. The header includes a random 128-bit salt.
// Authenticate independent chunks so GCM providers never buffer a whole backup. A final
// short block (possibly empty) is mandatory, detecting truncation even at a block boundary.
private class BackupCipher(private val header: ByteArray, password: CharArray) : Closeable {
    private val clear = ByteArray(BLOCK)
    private val sealed = ByteArray(BLOCK + TAG)
    private val key = VaultKey.derive(password, header)
    private var index = 0

    private fun cipher(mode: Int, size: Int): Cipher {
        val nonce = ByteBuffer.allocate(12).put(header, 8, 8).putInt(index++).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key.bytes, "AES"), GCMParameterSpec(TAG * 8, nonce))
            updateAAD(header)
            updateAAD(ByteBuffer.allocate(4).putInt(size).array())
        }
    }

    inner class Writer(private val output: DataOutputStream) : OutputStream() {
        private var used = 0

        override fun write(b: Int) {
            clear[used++] = b.toByte()
            if (used == BLOCK) emit()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var copied = 0
            while (copied < len) {
                val n = minOf(len - copied, BLOCK - used)
                b.copyInto(clear, used, off + copied, off + copied + n)
                copied += n
                used += n
                if (used == BLOCK) emit()
            }
        }

        fun emit() {
            val length = cipher(Cipher.ENCRYPT_MODE, used).doFinal(clear, 0, used, sealed)
            check(length == used + TAG)
            output.writeInt(used)
            output.write(sealed, 0, length)
            used = 0
        }
    }

    inner class Reader(private val input: DataInputStream) : InputStream() {
        private var position = 0
        private var count = 0
        private var last = false

        private fun availableBlock(): Boolean {
            if (position < count) return true
            if (last) return false
            count = input.readInt()
            require(count in 0..BLOCK)
            input.readFully(sealed, 0, count + TAG)
            val length = cipher(Cipher.DECRYPT_MODE, count).doFinal(sealed, 0, count + TAG, clear)
            require(length == count)
            position = 0
            last = count < BLOCK
            return count != 0
        }

        override fun read(): Int = if (availableBlock()) clear[position++].toInt() and 255 else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!availableBlock()) return -1
            val n = minOf(len, count - position)
            clear.copyInto(b, off, position, position + n)
            position += n
            return n
        }
    }

    override fun close() {
        clear.fill(0)
        sealed.fill(0)
        key.close()
    }
}

internal fun encryptBackup(output: OutputStream, password: CharArray, write: (DataOutputStream) -> Unit) {
    val header = ByteBuffer.allocate(HEADER).putInt(MAGIC).putInt(VERSION)
        .put(ByteArray(16).also(SecureRandom()::nextBytes)).array()
    BackupCipher(header, password).use { cipher ->
        output.write(header)
        val stream = cipher.Writer(DataOutputStream(output))
        write(DataOutputStream(stream))
        stream.emit()
        output.flush()
    }
}

internal fun <T> decryptBackup(input: InputStream, password: CharArray, read: (DataInputStream) -> T): T {
    val source = DataInputStream(input)
    val header = ByteArray(HEADER).also { source.readFully(it) }
    val fields = ByteBuffer.wrap(header)
    require(fields.int == MAGIC && fields.int == VERSION)
    return BackupCipher(header, password).use { cipher ->
        val stream = DataInputStream(cipher.Reader(source))
        val result = read(stream)
        require(stream.read() == -1 && source.read() == -1)
        result
    }
}
