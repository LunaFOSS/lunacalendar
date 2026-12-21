package com.lunacalendar.app.storage

import android.net.Uri
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event
import com.lunacalendar.core.vault.EventVault
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import java.time.LocalDateTime
import java.util.Base64
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AttachmentStoreTest {
    private val app = RuntimeEnvironment.getApplication()
    private val store = AttachmentStore(app)
    private val directory = app.noBackupFilesDir.resolve("attachments")
    private val content = "Private file marker: calendar attachment"
    private val name = "Confidential report.txt"
    private val type = "text/plain"
    private val start = LocalDateTime.of(2026, 6, 19, 10, 0)
    private val event = Event(title = "Private appointment", start = start, end = start.plusHours(1),
        url = "https://example.invalid/private/appointment", categories = listOf("Private category", "Office"))

    private fun save(data: ByteArray = content.toByteArray()) = store.store(name, type, data.inputStream())
    private fun path(file: Attachment) = directory.resolve(file.id)

    @Test fun filesUseIndependentKeysAndOpaqueNamesWithoutExposingContentsOrKeys() {
        val data = content.repeat(4200).toByteArray() + ByteArray(256) { it.toByte() }
        val first = save(data)
        val second = save(data)
        assertNotEquals(first.id, second.id)
        assertNotEquals(first.key, second.key)
        assertEquals(setOf(first.id, second.id), directory.list().orEmpty().toSet())
        assertFalse(path(first).readBytes().contentEquals(path(second).readBytes()))
        for (file in listOf(first, second)) {
            assertEquals(file.id, UUID.fromString(file.id).toString())
            assertEquals(data.size.toLong(), file.size)
            val disk = path(file).readText(Charsets.ISO_8859_1)
            val rawKey = String(Base64.getDecoder().decode(file.key), Charsets.ISO_8859_1)
            for (secret in listOf(name, type, content, file.key, rawKey)) {
                assertFalse(disk.contains(secret))
                assertFalse(file.toString().contains(secret))
                assertFalse(event.copy(attachments = listOf(file)).toString().contains(secret))
            }
            assertArrayEquals(data, AttachmentStore(app).read(file))
        }
        store.remove(first)
        assertFalse(path(first).exists())
        assertArrayEquals(data, store.read(second))
        assertArrayEquals(byteArrayOf(), store.read(save(byteArrayOf())))
    }

    @Test fun tamperedOrSubstitutedCiphertextAndUntrustedPathsAreRejected() {
        val file = save()
        val encrypted = path(file).readBytes()
        for (offset in listOf(0, 12, encrypted.lastIndex)) {
            val corrupted = encrypted.copyOf()
            corrupted[offset] = (corrupted[offset].toInt() xor 1).toByte()
            path(file).writeBytes(corrupted)
            assertThrows(GeneralSecurityException::class.java) { store.read(file) }
        }
        path(file).writeBytes(encrypted.copyOf(encrypted.size - 1))
        assertThrows(IllegalArgumentException::class.java) { store.read(file) }
        path(file).writeBytes(encrypted)
        val other = save()
        assertThrows(GeneralSecurityException::class.java) { store.read(file.copy(key = other.key)) }
        path(other).writeBytes(encrypted)
        assertThrows(GeneralSecurityException::class.java) { store.read(file.copy(id = other.id)) }
        val unsafe = file.copy(id = "../attachments/" + file.id)
        assertThrows(IllegalArgumentException::class.java) { store.read(unsafe) }
        assertThrows(IllegalArgumentException::class.java) { store.remove(unsafe) }
        assertArrayEquals(content.toByteArray(), store.read(file))
    }

    @Test fun failedAndOversizedImportsLeaveNoPartialFiles() {
        val existing = save()
        fun source(limit: Long) = object : InputStream() {
            var read = 0L
            override fun read(): Int = throw IOException()
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (read >= limit) throw IOException()
                read += length
                return length
            }
        }
        assertThrows(IOException::class.java) { store.store(name, type, source(1024)) }
        assertThrows(AttachmentStore.TooLarge::class.java) { store.store(name, type, source(17L * 1024 * 1024)) }
        assertEquals(listOf(existing.id), directory.list()?.toList())
        assertArrayEquals(content.toByteArray(), store.read(existing))
    }

    @Test fun exportingRequiresAnActiveSessionThroughTheFinalWrite() {
        val file = save()
        val destination = Uri.parse("content://documents/export")
        val output = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(destination, output)
        for (until in 0..2) {
            var checks = 0
            assertThrows(IllegalStateException::class.java) { store.export(file, destination) { checks++ < until } }
            assertEquals(0, output.size())
        }
        val local = Uri.fromFile(path(file))
        assertThrows(IllegalArgumentException::class.java) { store.attach(local) }
        assertThrows(IllegalArgumentException::class.java) { store.export(file, local) { true } }
        store.export(file, destination) { true }
        assertArrayEquals(content.toByteArray(), output.toByteArray())
    }

    @Test fun vaultPersistsAttachmentKeysAndEventDetailsOnlyInsideTheEncryptedRecord() {
        val file = save()
        val tags = event.categories.toMutableList()
        val files = mutableListOf(file)
        val password = "calendar test password"
        val disk = app.noBackupFilesDir.resolve("appointment.luna")
        val vault = EventVault(disk)
        vault.create(password.toCharArray())
        val result = vault.save(event.copy(categories = tags, attachments = files))
        tags.clear()
        files.clear()
        val expected = event.copy(id = result.id, attachments = listOf(file))
        assertEquals(expected, vault.events().single())
        EventDetails(app).use { details ->
            assertThrows(IllegalArgumentException::class.java) { details.save(listOf(result)) }
            assertTrue(details.categoryCounts().isEmpty())
        }
        vault.lock()
        assertThrows(IllegalStateException::class.java) { vault.events() }
        val encrypted = disk.readText(Charsets.ISO_8859_1)
        for (secret in event.categories + listOf(event.title, event.url, file.name, file.id, file.key, content)) {
            assertFalse(encrypted.contains(secret))
        }
        val restored = EventVault(disk)
        restored.unlock(password.toCharArray())
        val opened = restored.events().single()
        assertEquals(expected, opened)
        assertArrayEquals(content.toByteArray(), AttachmentStore(app).read(opened.attachments.single()))
        restored.lock()
    }

    @Test fun ordinaryEventDetailsRetainTheFileAndRemovingItsCalendarCleansItUp() {
        val file = save()
        val saved = event.copy(calendarId = 41, id = 7, attachments = listOf(file))
        EventDetails(app).use { it.save(listOf(saved)) }
        val basic = saved.copy(categories = emptyList(), url = "", attachments = emptyList())
        EventDetails(app).use { details ->
            assertEquals(saved, details.enrich(listOf(basic)).single())
            val other = basic.copy(calendarId = 42)
            assertEquals(other, details.enrich(listOf(other)).single())
            assertArrayEquals(content.toByteArray(), store.read(file))
            details.remove(saved.calendarId)
            assertFalse(path(file).exists())
            assertEquals(basic, details.enrich(listOf(basic)).single())
        }
    }
}
