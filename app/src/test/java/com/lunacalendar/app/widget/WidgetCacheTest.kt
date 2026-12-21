package com.lunacalendar.app.widget

import com.lunacalendar.core.Attachment
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import java.io.File
import java.security.GeneralSecurityException
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WidgetCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val folder get() = temp.root.resolve("widgets")
    private val keys = TestKeys()
    private var zone = ZoneId.of("UTC")
    private var elapsed = 100L
    private fun restart() = WidgetCache(folder, keys, { elapsed }, { zone })
    private val cache by lazy { restart() }
    private val today = LocalDate.of(2026, 12, 15)
    private val window = DateWindow(today, today.plusDays(3))
    private val event = Event(
        id = 5678901234L, title = "Private appointment", location = "Test clinic", notes = "Confidential notes",
        url = "https://example.org/private", categories = listOf("Sensitive"), color = 0xff336688.toInt(),
        start = today.atTime(12, 30), end = today.atTime(13, 30), zoneId = "UTC",
        attachments = listOf(Attachment("doc", "secret.pdf", "application/pdf", 1, "private key")),
    )
    private val busy = WidgetConfig(privacy = WidgetPrivacy.BUSY, revealMinutes = 1)
    private val full = WidgetConfig(privacy = WidgetPrivacy.FULL)
    private fun saved(id: Int = 7): File = folder.resolve("widget-$id")

    @Test fun hiddenAndEmptySelectionsRemoveAllPrivateRowsAndAvoidKeyCreation() {
        val hidden = WidgetConfig()
        cache.save(7, hidden, listOf(event), window)
        assertFalse(folder.exists())
        assertNull(keys.aes)
        assertNull(keys.mac)
        assertEquals(emptyList<WidgetEntry>(), cache.read(7, hidden, window))
        cache.save(7, full, listOf(event), window)
        assertTrue(saved().exists())
        cache.save(7, hidden, listOf(event), window)
        assertFalse(saved().exists())
        val empty = busy.copy(encryptedCalendars = emptySet())
        cache.save(7, empty, listOf(event), window)
        cache.reveal(7, empty, listOf(event), window, 500L)
        assertNull(cache.expiry(7))
        assertEquals(emptyList<WidgetEntry>(), cache.read(7, empty, window))
        assertFalse(saved().exists())
    }

    @Test fun indicatorsCoalesceByDateAndRespectExclusiveMidnightAndCalendarScope() {
        val indicators = WidgetConfig(encryptedCalendars = setOf(0L), privacy = WidgetPrivacy.INDICATORS)
        val span = event.copy(id = 2, start = today.minusDays(2).atStartOfDay(),
            end = today.plusDays(2).atStartOfDay(), allDay = true)
        val excluded = event.copy(id = 3, start = today.plusDays(2).atTime(8, 0),
            end = today.plusDays(2).atTime(9, 0))
        cache.save(7, indicators, listOf(event, span, excluded.copy(importId = 5), excluded.copy(calendarId = 5)), window)
        val markers = restart().read(7, indicators, window)!!
        assertEquals(listOf(today, today.plusDays(1)), markers.map { it.firstDay })
        for (marker in markers) {
            assertEquals(WidgetEntry(marker.firstDay.atStartOfDay(), marker.firstDay.plusDays(1).atStartOfDay(),
                true, "Encrypted event"), marker)
            assertTrue(marker.indicator)
        }
        assertNull(keys.mac)
    }

    @Test fun redactionOccursBeforePersistenceAndUsesOnlyTheSelectedEncryptedCalendar() {
        val source = event.copy(id = 123, importId = 9)
        val config = full.copy(encryptedCalendars = setOf(9L))
        fun row(mode: WidgetPrivacy): WidgetEntry {
            val options = config.copy(privacy = mode)
            cache.save(7, options, listOf(event, source, event.copy(calendarId = 9), event.copy(calendarId = -2)), window)
            val file = saved().readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(file.contains(event.title))
            assertFalse(file.contains(event.location))
            return restart().read(7, options, window)!!.single()
        }
        val hiddenName = row(WidgetPrivacy.BUSY)
        assertEquals(WidgetEntry(event.start, event.end, false, "Encrypted event", token = hiddenName.token), hiddenName)
        assertNotNull(hiddenName.token)
        val busySize = saved().length()
        val named = row(WidgetPrivacy.TITLES)
        assertEquals(hiddenName.copy(title = event.title), named)
        assertEquals(busySize + event.title.length + 2, saved().length())
        val detailed = row(WidgetPrivacy.FULL)
        assertEquals(named.copy(location = event.location, color = event.color), detailed)
        // Changing omitted fields cannot change the encoded length, even if those fields are huge.
        val fullSize = saved().length()
        cache.save(7, config, listOf(source.copy(notes = "x".repeat(600_000), url = "",
            attachments = emptyList(), categories = emptyList())), window)
        assertEquals(fullSize, saved().length())
    }

    @Test fun opaqueTokensAreStableForOneWidgetAndResolveOnlyAgainstAuthenticatedEvents() {
        cache.save(7, busy, listOf(event), window)
        val token = cache.read(7, busy, window)!!.single().token!!
        assertTrue(token.matches(Regex("[a-zA-Z0-9_-]{22}")))
        val next = event.copy(title = "Rescheduled")
        cache.save(7, full, listOf(next), window)
        cache.save(8, full, listOf(next), window)
        val later = restart()
        assertEquals(token, later.read(7, full, window)!!.single().token)
        assertNotEquals(token, later.read(8, full, window)!!.single().token)
        assertEquals(next, later.resolve(7, token, listOf(event.copy(id = 1), next)))
        assertNull(later.resolve(8, token, listOf(next)))
        assertNull(later.resolve(7, token, listOf(event.copy(calendarId = 10))))
        assertNull(later.resolve(7, token, listOf(event.copy(calendarId = -2))))
        assertNull(later.resolve(7, token, emptyList()))
        assertNull(later.resolve(7, event.id.toString(), listOf(event)))
        later.destroy()
        assertFalse(folder.exists())
        later.save(7, full, listOf(event), window)
        assertNull(later.resolve(7, token, listOf(event)))
    }

    @Test fun rangesUseLocalOccurrenceTimesAndDoNotPretendUncachedDaysAreEmpty() {
        val timed = event.copy(start = today.atTime(0, 30), end = today.atTime(1, 30),
            zoneId = "Asia/Tokyo", repeat = Repeat.DAILY)
        cache.save(7, full, listOf(timed), window)
        val rows = cache.read(7, full, window)!!
        assertEquals(window.days().map { it.atTime(15, 30) }.toList(), rows.map { it.start })
        assertEquals(1, rows.map { it.token }.distinct().size)
        assertEquals(rows.drop(1), cache.read(7, full, window.copy(from = today.plusDays(1))))
        assertNull(cache.read(7, full, window.copy(until = window.until.plusDays(1))))
        assertNull(cache.read(7, full, window.copy(from = today.minusDays(1))))
        zone = ZoneId.of("America/New_York")
        assertNull(cache.read(7, full, window))
        cache.save(7, full, emptyList(), window)
        assertEquals(emptyList<WidgetEntry>(), cache.read(7, full, window))
    }

    @Test fun tamperingMissingKeysCrossWidgetCopiesAndPrivacyChangesFailClosed() {
        cache.save(7, full, listOf(event), window)
        val original = saved().readBytes()
        saved(8).writeBytes(original)
        assertNull(cache.read(8, full, window))
        assertNull(cache.read(7, busy, window))
        assertNull(cache.read(7, full.copy(encryptedCalendars = setOf(0L)), window))
        saved().writeBytes(original.copyOf(10))
        assertNull(cache.read(7, full, window))
        saved().writeBytes(original.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() })
        assertNull(cache.read(7, full, window))
        saved().writeBytes(original)
        keys.destroy()
        assertNull(cache.read(7, full, window))
        assertNull(keys.aes)
    }

    @Test fun calendarSelectionIsEncryptedBoundToOneWidgetAndSeparateFromSnapshots() {
        val ids = setOf(0L, 999999999999L, 7L)
        val value = cache.sealSelection(7, ids)
        assertTrue(folder.isDirectory)
        assertTrue(folder.listFiles()!!.isEmpty())
        assertNotEquals(value, cache.sealSelection(7, ids))
        assertEquals(ids, restart().openSelection(7, value))
        assertEquals(emptySet<Long>(), cache.openSelection(7, cache.sealSelection(7, emptySet())))
        assertThrows(GeneralSecurityException::class.java) { cache.openSelection(8, value) }
        val data = Base64.getUrlDecoder().decode(value)
        saved().writeBytes(data)
        assertNull(cache.read(7, full, window))
        data[0] = (data[0].toInt() xor 1).toByte()
        val changed = Base64.getUrlEncoder().withoutPadding().encodeToString(data)
        assertThrows(GeneralSecurityException::class.java) { cache.openSelection(7, changed) }
        cache.destroy()
        assertNull(keys.aes)
        assertThrows(IllegalStateException::class.java) { cache.openSelection(7, value) }
    }

    @Test fun revealNeverOverwritesBaselineAndExpiryIsCappedByUserChoice() {
        cache.save(7, busy, listOf(event), window)
        val original = saved().readBytes()
        cache.reveal(7, busy, listOf(event), window, Long.MAX_VALUE)
        assertEquals(elapsed + 60_000, cache.expiry(7))
        assertEquals(event.location, cache.read(7, busy, window)!!.single().location)
        assertArrayEquals(original, saved().readBytes())
        assertEquals("Encrypted event", restart().read(7, busy, window)!!.single().title)
        elapsed += 60_000
        assertNull(cache.expiry(7))
        assertEquals("Encrypted event", cache.read(7, busy, window)!!.single().title)
        cache.reveal(7, busy, listOf(event), window, elapsed + 500)
        cache.save(7, busy, emptyList(), window)
        assertNull(cache.expiry(7))
        assertTrue(cache.read(7, busy, window)!!.isEmpty())
    }

    @Test fun hiddenRevealIsMemoryOnlyCanBeCancelledDuringProjectionAndWipesItsHandleKeyOnDestroy() {
        val hidden = WidgetConfig(revealMinutes = 5)
        keys.onHandle = { cache.hide(7) }
        cache.reveal(7, hidden, listOf(event), window, elapsed + 500)
        assertNull(cache.expiry(7))
        assertTrue(cache.read(7, hidden, window)!!.isEmpty())
        keys.onHandle = {}
        cache.reveal(7, hidden, listOf(event), window, elapsed + 500)
        assertEquals(event.title, cache.read(7, hidden, window)!!.single().title)
        assertTrue(folder.listFiles()!!.isEmpty())
        assertTrue(restart().read(7, hidden, window)!!.isEmpty())
        cache.hide(7)
        assertTrue(cache.read(7, hidden, window)!!.isEmpty())
        cache.destroy()
        assertNull(keys.mac)
        assertNull(keys.aes)
    }

    @Test fun oversizedProjectionCannotLeaveOldRowsOrPartiallyPopulatedDates() {
        cache.save(7, busy, listOf(event), window)
        val repeated = List(50) { event.copy(id = it + 1L, repeat = Repeat.DAILY) }
        val year = DateWindow(today, today.plusYears(1))
        assertThrows(IllegalStateException::class.java) { cache.save(7, busy, repeated, year) }
        assertNull(cache.read(7, busy, window))
        assertFalse(saved().exists())
    }

    private class TestKeys : WidgetKeys {
        var aes: SecretKey? = null
        var mac: SecretKey? = null
        var onHandle: () -> Unit = {}
        override fun encryption(create: Boolean): SecretKey? {
            if (aes == null && create) aes = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            return aes
        }
        override fun handles(create: Boolean): SecretKey? {
            if (mac == null && create) mac = KeyGenerator.getInstance("HmacSHA256").generateKey()
            onHandle()
            return mac
        }
        override fun destroy() {
            aes = null
            mac = null
        }
    }
}
