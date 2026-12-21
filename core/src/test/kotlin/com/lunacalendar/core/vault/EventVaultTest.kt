package com.lunacalendar.core.vault

import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class EventVaultTest {
    @get:Rule val temporary = TemporaryFolder()
    private val file by lazy { File(temporary.root, "private/calendar") }
    private val vault by lazy { EventVault(file) }
    private val passphrase get() = "  clé 🗓 a long password  ".toCharArray()
    private val start = LocalDateTime.of(2028, 2, 29, 18, 30)
    private val appointment = Event(
        title = "Private appointment", start = start, end = start.plusHours(1),
        location = "Private location", notes = "Notes with symbols\n😺", zoneId = "Europe/Paris",
        repeat = Repeat.WEEKLY, repeatUntil = start.toLocalDate().plusMonths(1),
        reminders = listOf(0, 15),
    )

    @Test fun `lock requires authentication again and event details stay out of files`() {
        val password = passphrase
        vault.create(password)
        assertTrue(password.all { it == '\u0000' })
        assertTrue(vault.exists())
        val saved = vault.save(appointment)
        val bytes = file.readBytes()
        val raw = bytes.decodeToString()
        for (secret in listOf(appointment.title, appointment.location, appointment.notes, start.toString(),
            appointment.zoneId, "long password")) {
            assertFalse(raw.contains(secret))
        }
        assertEquals(listOf(file), file.parentFile!!.listFiles()!!.toList())
        vault.lock()
        assertFalse(vault.isOpen)
        assertThrows(IllegalStateException::class.java) { vault.events() }
        assertThrows(IllegalStateException::class.java) { vault.save(appointment) }
        assertThrows(IllegalStateException::class.java) { vault.delete(saved.id) }
        assertThrows(IllegalStateException::class.java) { vault.changePassword(passphrase, passphrase) }
        val incorrect = "clé 🗓 a long password".toCharArray()
        assertThrows(VaultAuthenticationException::class.java) { vault.unlock(incorrect) }
        assertTrue(incorrect.all { it == '\u0000' })
        assertFalse(vault.isOpen)
        assertArrayEquals(bytes, file.readBytes())
        val restarted = EventVault(file)
        assertFalse(restarted.isOpen)
        restarted.unlock(passphrase)
        assertEquals(listOf(saved), restarted.events())
    }

    @Test fun `edits and deletes persist and stale IDs cannot target later events`() {
        vault.create(passphrase)
        val old = vault.save(appointment)
        val keep = vault.save(appointment.copy(allDay = true, start = start.toLocalDate().atStartOfDay(),
            end = start.toLocalDate().plusDays(1).atStartOfDay(), reminders = listOf(-1439, -540, 0, 900)))
        assertThrows(IllegalArgumentException::class.java) { vault.save(keep.copy(reminders = listOf(-1440))) }
        assertThrows(IllegalArgumentException::class.java) { vault.save(old.copy(reminders = listOf(-1))) }
        val edited = vault.save(keep.copy(title = "Updated"))
        vault.delete(old.id)
        vault.lock()
        vault.unlock(passphrase)
        assertEquals(listOf(edited), vault.events())
        vault.delete(edited.id)
        vault.lock()
        vault.unlock(passphrase)
        val newest = vault.save(appointment)
        assertNotEquals(old.id, newest.id)
        assertNotEquals(edited.id, newest.id)
        val previous = file.readBytes()
        assertThrows(IllegalArgumentException::class.java) { vault.save(edited) }
        assertThrows(IllegalArgumentException::class.java) { vault.delete(old.id) }
        assertThrows(IllegalArgumentException::class.java) { vault.save(appointment.copy(calendarId = 42)) }
        assertArrayEquals(previous, file.readBytes())
        assertEquals(listOf(newest), vault.events())
    }

    @Test fun `saving the same content uses fresh ciphertext and isolates caller lists`() {
        vault.create(passphrase)
        val reminders = mutableListOf(5, 15)
        val saved = vault.save(appointment.copy(reminders = reminders))
        reminders.clear()
        assertEquals(listOf(5, 15), vault.events().single().reminders)
        val previous = file.readBytes()
        vault.save(saved)
        assertFalse(previous.contentEquals(file.readBytes()))
        vault.lock()
        vault.unlock(passphrase)
        assertEquals(listOf(saved), vault.events())
    }

    @Test fun `change password authenticates current key and reencrypts every event`() {
        vault.create(passphrase)
        val saved = vault.save(appointment)
        val before = file.readBytes()
        val wrong = "wrong password".toCharArray()
        val candidate = "replacement password".toCharArray()
        assertThrows(VaultAuthenticationException::class.java) { vault.changePassword(wrong, candidate) }
        assertTrue(wrong.all { it == '\u0000' } && candidate.all { it == '\u0000' })
        assertArrayEquals(before, file.readBytes())
        vault.changePassword(passphrase, "replacement password".toCharArray())
        assertTrue(vault.isOpen)
        assertEquals(listOf(saved), vault.events())
        vault.lock()
        assertThrows(VaultAuthenticationException::class.java) { vault.unlock(passphrase) }
        vault.unlock("replacement password".toCharArray())
        assertEquals(listOf(saved), vault.events())
    }

    @Test fun `corruption never opens or resets the existing vault`() {
        vault.create(passphrase)
        vault.save(appointment)
        vault.lock()
        val original = file.readBytes()
        val damaged = listOf(0, 7, 9, 30, original.size / 2, original.lastIndex).map { offset ->
            original.copyOf().apply { this[offset] = (this[offset].toInt() xor 1).toByte() }
        } + listOf(original.copyOf(12), original.copyOf(original.lastIndex))
        for (bytes in damaged) {
            file.writeBytes(bytes)
            assertThrows(VaultAuthenticationException::class.java) { vault.unlock(passphrase) }
            assertThrows(IllegalStateException::class.java) { vault.create(passphrase) }
            assertFalse(vault.isOpen)
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test fun `a stale writer cannot overwrite a newer snapshot`() {
        vault.create(passphrase)
        val other = EventVault(file)
        other.unlock(passphrase)
        val saved = vault.save(appointment)
        val latest = file.readBytes()
        assertThrows(VaultAuthenticationException::class.java) { other.save(appointment.copy(title = "Stale")) }
        assertTrue(other.events().isEmpty())
        assertArrayEquals(latest, file.readBytes())
        other.lock()
        other.unlock(passphrase)
        assertEquals(listOf(saved), other.events())
    }

    @Test fun `drafts survive locking without touching storage and require an authentic open session`() {
        vault.create(passphrase)
        val before = file.readBytes()
        val initial = appointment.copy(calendarId = -1, title = "")
        val sealed = vault.sealDraft(initial, appointment)
        assertFalse(sealed.contentEquals(vault.sealDraft(initial, appointment)))
        assertFalse(sealed.decodeToString().contains(appointment.title))
        assertArrayEquals(before, file.readBytes())
        vault.lock()
        assertThrows(IllegalStateException::class.java) { vault.openDraft(sealed) }
        vault.unlock(passphrase)
        assertEquals(initial to appointment, vault.openDraft(sealed))
        assertThrows(VaultAuthenticationException::class.java) { vault.openDraft(before) }
        sealed[0] = (sealed[0].toInt() xor 1).toByte()
        assertThrows(VaultAuthenticationException::class.java) { vault.openDraft(sealed) }
    }

    @Test fun `canceled work cannot publish a new vault or unlock one`() {
        var checks = 0
        assertThrows(IllegalStateException::class.java) { vault.create(passphrase) { ++checks == 1 } }
        assertFalse(vault.exists())
        assertFalse(vault.isOpen)
        vault.create(passphrase)
        vault.lock()
        assertThrows(IllegalStateException::class.java) { vault.unlock(passphrase) { false } }
        assertFalse(vault.isOpen)
    }

    @Test fun `lock invalidates an unlock still running on the worker`() {
        vault.create(passphrase)
        vault.lock()
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val pending = worker.submit {
                assertThrows(IllegalStateException::class.java) {
                    vault.unlock(passphrase) {
                        started.countDown()
                        assertTrue(resume.await(10, TimeUnit.SECONDS))
                        true
                    }
                }
            }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            vault.lock()
            resume.countDown()
            pending.get(10, TimeUnit.SECONDS)
            assertFalse(vault.isOpen)
        } finally {
            resume.countDown()
            worker.shutdownNow()
        }
    }
}
