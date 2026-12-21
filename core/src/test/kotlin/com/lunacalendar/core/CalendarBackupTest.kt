package com.lunacalendar.core

import com.lunacalendar.core.vault.VaultCalendar
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.Base64
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class CalendarBackupTest {
    private val password get() = "Backup password 🦉".toCharArray()
    private val bytes = ByteArray(150_000) { (it * 31).toByte() }
    private val file = Attachment("be369c84-9631-468f-b560-abf98cf72d84", "Class notes.pdf",
        "application/pdf", bytes.size.toLong(), Base64.getEncoder().encodeToString(ByteArray(32) { 3 }))
    private val start = LocalDateTime.of(2028, 2, 29, 0, 0)
    private val event = Event(id = 17, title = "Private workshop", start = start, end = start.plusDays(1),
        allDay = true, reminders = listOf(-540, 900), zoneId = "UTC", categories = listOf("Study"),
        repeat = Repeat.YEARLY, repeatRule = RepeatRule(count = 3), attachments = listOf(file))
    private val group = VaultCalendar("Private group", -58, 3, timedReminders = listOf(10),
        allDayReminders = listOf(-720), hiddenCategories = setOf("Study"), visible = false)
    private val holiday = Event(calendarId = -1, title = "Christmas Day", start = LocalDateTime.of(2026, 12, 25, 0, 0),
        end = LocalDateTime.of(2026, 12, 26, 0, 0), editable = false, allDay = true, holidayKey = "US",
        location = "Kitchen", notes = "Bring dessert", url = "https://example.org/menu", reminders = listOf(-540),
        categories = listOf("Public"), color = -17)
    private val holidays = BackupCalendar("United States", -17, EventStorage.PRIVATE, listOf(holiday), holidayCountry = "US")
    private val original = CalendarBackup(listOf(
        BackupCalendar("Personal", -2, EventStorage.ENCRYPTED, listOf(event)),
        BackupCalendar("Device", -24, EventStorage.SYSTEM, listOf(event.copy(calendarId = 4, attachments = emptyList()))),
        BackupCalendar(group.name, group.color, EventStorage.ENCRYPTED,
            listOf(event.copy(id = 18, importId = group.id, attachments = emptyList())), group),
        BackupCalendar("Empty", -4, EventStorage.SYSTEM, emptyList()),
        BackupCalendar("Local", -5, EventStorage.PRIVATE, listOf(event.copy(calendarId = -2, attachments = emptyList()))),
        BackupCalendar("Empty local", -5, EventStorage.PRIVATE, emptyList()),
    ), mapOf(file.id to bytes))

    private val portable = original.calendars.map { calendar ->
        calendar.copy(events = calendar.events.map { source ->
            source.copy(attachments = source.attachments.map { it.copy(key = "") })
        })
    }

    private fun plain(value: CalendarBackup) = ByteArrayOutputStream().also {
        writePlainCalendarBackup(it, value)
    }.toByteArray()

    private fun encode(value: CalendarBackup): ByteArray {
        val pass = password
        val output = ByteArrayOutputStream()
        writeCalendarBackup(output, value, pass)
        assertTrue(pass.all { it == '\u0000' })
        return output.toByteArray()
    }

    @Test fun independentBackupRoundTripsCalendarMetadataAndBinaryAttachments() {
        val encoded = encode(original)
        assertTrue(isCalendarBackup(encoded.inputStream()))
        assertFalse(isCalendarBackup("BEGIN:VCALENDAR".byteInputStream()))
        assertFalse(isCalendarBackup(byteArrayOf().inputStream()))
        assertFalse(encoded.contentEquals(encode(original)))
        assertTrue(encoded.size - bytes.size < 8192)
        for (secret in listOf(group.name, event.title, file.id, file.key, file.name)) {
            assertFalse(encoded.decodeToString().contains(secret))
        }
        val pass = password
        val restored = readCalendarBackup(encoded.inputStream(), pass)
        assertTrue(pass.all { it == '\u0000' })
        assertEquals(portable, restored.calendars)
        val payload = decryptBackup(encoded.inputStream(), password) { it.readBytes() }
        assertFalse(payload.decodeToString().contains(file.key))
        assertEquals(setOf(file.id), restored.files.keys)
        assertArrayEquals(bytes, restored.files.getValue(file.id))
        assertNotSame(bytes, restored.files.getValue(file.id))
        val empty = CalendarBackup(emptyList())
        assertEquals(empty, readCalendarBackup(encode(empty).inputStream(), password))
    }

    @Test fun plainBackupHasReadableMetadataAndExactBinaryContentsWithoutDeviceKeys() {
        val encoded = plain(original)
        val stream = encoded.inputStream().buffered()
        stream.mark(8)
        assertFalse(isCalendarBackup(stream))
        stream.reset()
        assertTrue(isPlainCalendarBackup(stream))
        stream.reset()
        val metadata = encoded.decodeToString()
        assertTrue(metadata.startsWith("LCPL 2\n6\n"))
        for (field in listOf(group.name, event.title, file.name, "Device")) assertTrue(metadata.contains(field))
        assertFalse(metadata.contains(file.key))
        val restored = readPlainCalendarBackup(stream)
        assertEquals(portable, restored.calendars)
        assertArrayEquals(bytes, restored.files.getValue(file.id))
        assertNotSame(bytes, restored.files.getValue(file.id))
        assertArrayEquals(encoded, plain(restored))
        assertFalse(file.key.isEmpty())
    }

    @Test fun plainBackupsWithoutAttachmentsAreEntirelyTextAndKeepAllUnicode() {
        val title = "Day one\nBreak 🐈 漢字"
        val source = event.copy(title = title, attachments = emptyList())
        val backup = CalendarBackup(listOf(BackupCalendar("Personal", -2, EventStorage.ENCRYPTED, listOf(source))))
        val encoded = plain(backup)
        val text = encoded.decodeToString(throwOnInvalidSequence = true)
        assertTrue(text.none { it.isISOControl() && it != '\n' })
        assertFalse(text.contains(file.id))
        assertFalse(text.contains(file.name))
        assertEquals(backup, readPlainCalendarBackup(encoded.inputStream()))
        val empty = CalendarBackup(emptyList())
        assertEquals(empty, readPlainCalendarBackup(plain(empty).inputStream()))
        assertFalse(isPlainCalendarBackup("BEGIN:VCALENDAR".byteInputStream()))
        assertFalse(isPlainCalendarBackup("LCP".byteInputStream()))
    }

    @Test fun personalHolidaysKeepInheritedCustomAndSilentRemindersInBothFormats() {
        val custom = holiday.copy(start = holiday.start.plusYears(1), end = holiday.end.plusYears(1),
            holidayDefaults = emptyList(), reminders = listOf(720), attachments = listOf(file))
        val silent = holiday.copy(start = holiday.start.plusYears(2), end = holiday.end.plusYears(2),
            holidayDefaults = emptyList(), reminders = emptyList())
        val other = holidays.copy(name = "Canada", holidayCountry = "CA", events = listOf(holiday.copy(holidayKey = "CA")))
        val local = original.calendars.first { it.storage == EventStorage.PRIVATE }
        val source = holidays.copy(events = listOf(holiday, custom, silent))
        val backup = CalendarBackup(listOf(local, source, other), original.files)
        val expected = source.copy(events = listOf(holiday, custom.copy(attachments = listOf(file.copy(key = ""))), silent))
        val encrypted = encode(backup)
        assertFalse(encrypted.decodeToString().contains(holiday.notes))
        val text = plain(backup)
        assertFalse(text.decodeToString().contains(file.key))
        for (result in listOf(readPlainCalendarBackup(text.inputStream()), readCalendarBackup(encrypted.inputStream(), password))) {
            assertEquals(listOf(local, expected, other), result.calendars)
            assertArrayEquals(bytes, result.files.getValue(file.id))
        }
    }

    @Test fun holidayGroupsRequireUniqueLocalIdentitiesAndSingleCatalogDates() {
        fun invalid(vararg groups: BackupCalendar) {
            assertThrows(IllegalArgumentException::class.java) { plain(CalendarBackup(groups.toList())) }
        }
        invalid(holidays, holidays)
        invalid(holidays.copy(events = listOf(holiday, holiday.copy(notes = "Duplicate"))))
        invalid(holidays.copy(holidayCountry = null))
        invalid(holidays.copy(storage = EventStorage.SYSTEM))
        invalid(holidays.copy(storage = EventStorage.ENCRYPTED))
        invalid(holidays.copy(holidayCountry = "US-CA", events = listOf(holiday.copy(holidayKey = "US-CA"))))
        val past = holiday.start.withYear(2019)
        for (bad in listOf(holiday.copy(holidayKey = "CA"), holiday.copy(calendarId = -2), holiday.copy(id = 1),
            holiday.copy(editable = true), holiday.copy(title = " "), holiday.copy(allDay = false),
            holiday.copy(start = past, end = past.plusDays(1)), holiday.copy(end = holiday.end.plusDays(1)),
            holiday.copy(repeat = Repeat.YEARLY), holiday.copy(excludedDates = listOf(holiday.firstDay)),
            holiday.copy(reminders = listOf(525601)), holiday.copy(reminders = listOf(-1440)))) {
            invalid(holidays.copy(events = listOf(bad)))
        }
        assertThrows(IllegalArgumentException::class.java) { holiday.validateForExchange() }
    }

    @Test fun plainReaderRejectsCorruptionAndCannotBeUsedToBypassAuthentication() {
        val encoded = plain(original)
        fun fails(data: ByteArray) {
            assertThrows(CalendarBackupException::class.java) { readPlainCalendarBackup(data.inputStream()) }
        }
        for (index in listOf(0, 5, 8, 22, 32, 2048, encoded.lastIndex - 59, encoded.lastIndex)) {
            fails(encoded.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() })
        }
        fails(encoded.copyOf(encoded.size - 1))
        fails(encoded.copyOf(60))
        fails(encoded + byteArrayOf(1))
        fails(encode(original))
        assertThrows(CalendarBackupException::class.java) { readCalendarBackup(encoded.inputStream(), password) }
    }

    @Test fun plainReaderValidatesUntrustedMetadataEvenWithACorrectChecksum() {
        fun fails(body: String) {
            val content = body.encodeToByteArray()
            val checksum = MessageDigest.getInstance("SHA-256").digest(content)
            val complete = content + "\nSHA-256 ${Base64.getEncoder().encodeToString(checksum)}\n".encodeToByteArray()
            assertThrows(CalendarBackupException::class.java) { readPlainCalendarBackup(complete.inputStream()) }
        }
        listOf("-1", "1025", "99999999999999999999").forEach { fails("LCPL 2\n$it\n") }
        fails("LCPL 2\n1\n1048577\n")
        val header = """{"name":"Personal","color":-2,"storage":"ENCRYPTED","count":1,"vaultCalendar":null}"""
        val emptyFile = file.copy(size = 0, key = "")
        for (forged in listOf(event.copy(calendarId = 5, attachments = emptyList()),
            event.copy(importId = 99, attachments = emptyList()),
            event.copy(attachments = listOf(emptyFile.copy(name = "../file"))),
            event.copy(attachments = listOf(emptyFile.copy(key = file.key))),
            event.copy(attachments = listOf(emptyFile, emptyFile)))) {
            val record = Json.encodeToString(Event.serializer(), forged)
            fails("LCPL 2\n1\n${header.length}\n$header\n${record.length}\n$record\n")
        }
        val record = Json.encodeToString(Event.serializer(), holiday)
        for (flags in listOf("", "2", "11")) {
            val forged = """{"name":"US","color":0,"storage":"PRIVATE","count":1,"vaultCalendar":null,"holidays":{"country":"US","overrides":"$flags"}}"""
            fails("LCPL 2\n1\n${forged.length}\n$forged\n${record.length}\n$record\n")
        }
    }

    @Test fun wrongPasswordTamperingTruncationAndExtraDataFailClosed() {
        val encoded = encode(original)
        fun fails(data: ByteArray, pass: CharArray = password) {
            assertThrows(CalendarBackupException::class.java) { readCalendarBackup(data.inputStream(), pass) }
            assertTrue(pass.all { it == '\u0000' })
        }
        fails(encoded, "wrong password".toCharArray())
        for (index in listOf(0, 7, 22, 32, encoded.lastIndex)) {
            fails(encoded.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() })
        }
        fails(encoded.copyOf(24 + 4 + 65536 + 16))
        fails(encoded + byteArrayOf(1))
    }

    @Test fun exactBlockBoundaryStillRequiresAnAuthenticatedEnd() {
        val block = bytes.copyOf(65_536)
        val out = ByteArrayOutputStream()
        encryptBackup(out, password) { it.write(block) }
        val encoded = out.toByteArray()
        val restored = decryptBackup(encoded.inputStream(), password) { it.readBytes() }
        assertArrayEquals(block, restored)
        assertThrows(java.io.EOFException::class.java) {
            decryptBackup(encoded.copyOf(encoded.size - 20).inputStream(), password) { it.readBytes() }
        }
    }

    @Test fun rejectsInvalidReferencesAndUnsafeMetadataBeforeWriting() {
        fun invalid(calendar: BackupCalendar, files: Map<String, ByteArray> = original.files) {
            val pass = password
            val out = ByteArrayOutputStream()
            assertThrows(IllegalArgumentException::class.java) {
                writeCalendarBackup(out, CalendarBackup(listOf(calendar), files), pass)
            }
            assertEquals(0, out.size())
            assertThrows(IllegalArgumentException::class.java) {
                writePlainCalendarBackup(out, CalendarBackup(listOf(calendar), files))
            }
            assertEquals(0, out.size())
            assertTrue(pass.all { it == '\u0000' })
        }
        val personal = original.calendars.first()
        invalid(personal, emptyMap())
        invalid(personal, original.files + ("unknown" to bytes))
        invalid(personal.copy(storage = EventStorage.SYSTEM))
        val privateEvent = event.copy(calendarId = -2)
        invalid(personal.copy(events = listOf(privateEvent), storage = EventStorage.SYSTEM))
        invalid(personal.copy(events = listOf(event.copy(calendarId = -1)), storage = EventStorage.SYSTEM))
        invalid(personal.copy(events = listOf(event.copy(calendarId = 1)), storage = EventStorage.PRIVATE))
        invalid(personal.copy(events = listOf(privateEvent), storage = EventStorage.PRIVATE, vaultCalendar = group))
        invalid(personal.copy(vaultCalendar = group))
        invalid(personal.copy(events = listOf(event, event)))
        invalid(personal.copy(events = listOf(event.copy(importId = 3))))
        invalid(personal.copy(events = listOf(event.copy(repeat = Repeat.CUSTOM))))
        invalid(personal.copy(events = listOf(event.copy(categories = listOf("x".repeat(65_537))))))
        for (bad in listOf(file.copy(id = "../files"), file.copy(name = "../other"),
            file.copy(size = -1), file.copy(size = MAX_BACKUP_ATTACHMENT_BYTES + 1), file.copy(size = 1),
            file.copy(type = "application/pdf\nforged"), file.copy(key = "bad"))) {
            invalid(personal.copy(events = listOf(event.copy(attachments = listOf(bad)))))
        }
    }

    @Test fun authenticatedInputStillRequiresValidReferencesAndBoundedRecordSizes() {
        fun invalid(body: (java.io.DataOutputStream) -> Unit) {
            val out = ByteArrayOutputStream()
            encryptBackup(out, password, body)
            assertThrows(CalendarBackupException::class.java) {
                readCalendarBackup(out.toByteArray().inputStream(), password)
            }
        }
        invalid { it.writeInt(1); it.writeInt(Int.MAX_VALUE) }
        val header = """{"name":"Personal","color":-2,"storage":"ENCRYPTED","count":1,"vaultCalendar":null}"""
        for (forged in listOf(
            event.copy(importId = 99, attachments = emptyList()),
            event.copy(attachments = listOf(file.copy(size = 0))),
        )) {
            invalid { out ->
                out.writeInt(1)
                for (record in listOf(header, Json.encodeToString(Event.serializer(), forged))) {
                    val encoded = record.toByteArray()
                    out.writeInt(encoded.size)
                    out.write(encoded)
                }
            }
        }
    }
}
