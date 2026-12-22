package com.lunacalendar.app.data

import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event
import java.io.IOException
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class RestoreEventsTest {
    private val start = LocalDateTime.of(2027, 1, 5, 12, 0)
    private val event = Event(id = 1, importId = 7, title = "Lunch", start = start,
        end = start.plusHours(1), zoneId = "UTC", reminders = listOf(10, 5))
    private val file = Attachment("a", "menu.txt", "text/plain", 2, "")

    @Test fun eachExistingEventMatchesOneSelectionDespiteLocalIdsAndReminderOrder() {
        val local = event.copy(id = 12, importId = 8, reminders = listOf(5, 10))
        val second = event.copy(id = 2)
        val edited = event.copy(id = 3, notes = "Changed")
        val silent = event.copy(id = 4, reminders = emptyList())
        val selected = listOf(event, edited, second, silent)
        val result = eventsToRestore(selected, listOf(local), emptyMap(), true, { true }) { error("No files") }
        assertEquals(listOf(edited, second, silent), result)
        assertSame(second, result[1])
        assertTrue(eventsToRestore(selected, listOf(local) + result, emptyMap(), true, { true }) {
            error("No files")
        }.isEmpty())
    }

    @Test fun compareFileContentsOnlyForMatchingMetadataAndWipeLocalBytes() {
        fun withFile(id: Long, attachment: Attachment) = event.copy(
            id = id, calendarId = -2, importId = null, attachments = listOf(attachment),
        )
        val selected = listOf(withFile(1, file), withFile(2, file.copy(id = "b")), withFile(3, file.copy(id = "c")))
        val files = mapOf("a" to byteArrayOf(1, 2), "b" to byteArrayOf(1, 3), "c" to byteArrayOf(1, 3))
        val local = withFile(10, file.copy(id = "local", key = "local key")).copy(calendarId = -4)
        val other = local.copy(attachments = listOf(file.copy(name = "other.txt")))
        val scratch = byteArrayOf(1, 3)
        val result = eventsToRestore(selected, listOf(other, local), files, true, { true }) {
            assertEquals("local", it.id)
            scratch
        }
        assertEquals(listOf(selected[0], selected[2]), result)
        assertArrayEquals(byteArrayOf(0, 0), scratch)
        assertArrayEquals(byteArrayOf(1, 3), files.getValue("b"))
    }

    @Test fun omittingAttachmentsIgnoresThemOnBothSidesWithoutReads() {
        val selected = listOf(event.copy(attachments = listOf(file)), event.copy(id = 2, notes = "Extra"))
        val local = listOf(event, event.copy(id = 9, notes = "Extra", attachments = listOf(file)))
        assertTrue(eventsToRestore(selected, local, emptyMap(), false, { true }) { error("Unexpected read") }.isEmpty())
    }

    @Test fun unreadableLocalFileDoesNotSuppressRestore() {
        val selected = listOf(event.copy(attachments = listOf(file)))
        assertEquals(selected, eventsToRestore(selected, selected, mapOf("a" to byteArrayOf(1, 2)), true, { true }) {
            throw IOException()
        })
    }

    @Test fun cancellationDuringReadWipesBytesAndStopsMatching() {
        val selected = listOf(event.copy(attachments = listOf(file)))
        val scratch = byteArrayOf(1, 2)
        var active = true
        assertThrows(IllegalStateException::class.java) {
            eventsToRestore(selected, selected, mapOf("a" to scratch.copyOf()), true, { active }) {
                active = false
                scratch
            }
        }
        assertArrayEquals(byteArrayOf(0, 0), scratch)
    }
}
