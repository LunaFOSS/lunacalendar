package com.lunacalendar.core

import com.lunacalendar.core.vault.VaultCalendar
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

const val MAX_BACKUP_FILE_BYTES = 64L * 1024 * 1024
const val MAX_BACKUP_ATTACHMENT_BYTES = 16L * 1024 * 1024
const val MAX_BACKUP_EVENTS = 5_000
private const val TOTAL_EVENTS = 25_000
private const val MAX_CALENDARS = 1_024
private const val MAX_METADATA = 16 * 1024 * 1024
private const val MAX_RECORD = 1024 * 1024
private val json = Json { encodeDefaults = true }

// A decoded attachment always has an empty key. The importer must store its bytes using a fresh
// identifier and local key before publishing the event. No device key belongs in a portable file.
data class CalendarBackup(val calendars: List<BackupCalendar>, val files: Map<String, ByteArray> = emptyMap())

data class BackupCalendar(
    val name: String,
    val color: Int,
    val storage: EventStorage,
    val events: List<Event>,
    val vaultCalendar: VaultCalendar? = null,
    // Personal holiday details are local. Their identities are country, date and title.
    val holidayCountry: String? = null,
) {
    val encrypted get() = storage == EventStorage.ENCRYPTED
}

class CalendarBackupException : IOException("Invalid calendar backup or password")

// The event carries the effective times. One flag per date distinguishes an
// override (including an explicit empty list) from inherited reminders.
@Serializable
private data class Holidays(val country: String, val overrides: String)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class Header(
    val name: String, val color: Int, val storage: EventStorage, val count: Int, val vaultCalendar: VaultCalendar?,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val holidays: Holidays? = null,
)

private fun BackupCalendar.header() = Header(name, color, storage, events.size, vaultCalendar, holidayCountry?.let { country ->
    Holidays(country, buildString { for (event in events) append(if (event.holidayDefaults == null) '0' else '1') })
})

/** The caller owns the stream and the attachment arrays. The password is consumed and cleared. */
fun writeCalendarBackup(output: OutputStream, backup: CalendarBackup, password: CharArray) {
    try {
        val files = backup.validate()
        encryptBackup(output, password) { backup.write(it, files, Format.ENCRYPTED) }
    } finally {
        password.fill('\u0000')
    }
}

/** No files are opened. Clear the returned file arrays after restoring or discarding the backup. */
fun readCalendarBackup(input: InputStream, password: CharArray): CalendarBackup = try {
    readBackup { files ->
        decryptBackup(input, password) { readPayload(it, files, Format.ENCRYPTED) }
    }
} finally {
    password.fill('\u0000')
}

private const val PLAIN_MAGIC = 0x4c43504c // LCPL
private const val PLAIN_VERSION = " 2\n"

/** Consumes up to four bytes. Callers can mark and reset a buffered stream. */
fun isPlainCalendarBackup(input: InputStream): Boolean = try {
    DataInputStream(input).readInt() == PLAIN_MAGIC
} catch (_: EOFException) {
    false
}

// Text header, decimal counts, length-prefixed UTF-8 JSON lines, then optional raw file contents
// in reference order. The digest detects accidental damage. It cannot authenticate a plaintext file.
private fun MessageDigest.trailer(): ByteArray =
    "\nSHA-256 ${Base64.getEncoder().encodeToString(digest())}\n".encodeToByteArray()

fun writePlainCalendarBackup(output: OutputStream, backup: CalendarBackup) {
    val files = backup.validate()
    val digest = MessageDigest.getInstance("SHA-256")
    val out = DataOutputStream(DigestOutputStream(output, digest))
    out.writeInt(PLAIN_MAGIC)
    out.writeBytes(PLAIN_VERSION)
    backup.write(out, files, Format.PLAIN)
    output.write(digest.trailer())
    output.flush()
}

fun readPlainCalendarBackup(input: InputStream): CalendarBackup = readBackup { files ->
    val digest = MessageDigest.getInstance("SHA-256")
    val source = DataInputStream(DigestInputStream(input, digest))
    require(isPlainCalendarBackup(source))
    for (char in PLAIN_VERSION) require(source.readUnsignedByte() == char.code)
    val result = readPayload(source, files, Format.PLAIN)
    val expected = digest.trailer()
    val actual = ByteArray(expected.size)
    DataInputStream(input).readFully(actual)
    require(MessageDigest.isEqual(expected, actual) && input.read() == -1)
    result
}

private fun CalendarBackup.validate(): Collection<Attachment> {
    require(calendars.size <= MAX_CALENDARS)
    val limits = BackupLimits()
    for (calendar in calendars) {
        val header = calendar.header()
        limits.check(header)
        for (event in calendar.events) limits.check(header, event)
    }
    val attachments = limits.files.values
    require(files.size == attachments.size)
    for (file in attachments) require(files[file.id]?.size?.toLong() == file.size)
    return attachments
}

private fun Event.portable() = if (attachments.none { it.key.isNotEmpty() }) this else
    copy(attachments = attachments.map { it.copy(key = "") })

private fun CalendarBackup.write(out: DataOutputStream, attachments: Collection<Attachment>, format: Format) {
    format.writeSize(out, calendars.size)
    Records(format).use { records ->
        for (calendar in calendars) {
            records.write(out, Header.serializer(), calendar.header())
            for (event in calendar.events) records.write(out, Event.serializer(), event.portable())
        }
    }
    for (file in attachments) out.write(files.getValue(file.id))
}

private inline fun readBackup(decode: (MutableMap<String, ByteArray>) -> CalendarBackup): CalendarBackup {
    val files = mutableMapOf<String, ByteArray>()
    var complete = false
    try {
        return decode(files).also { complete = true }
    } catch (_: Exception) {
        // Authentication and parser errors can contain sensitive information.
        throw CalendarBackupException()
    } finally {
        if (!complete) files.values.forEach { it.fill(0) }
    }
}

private fun readPayload(source: DataInputStream, files: MutableMap<String, ByteArray>, format: Format): CalendarBackup {
    val limits = BackupLimits()
    val count = format.readSize(source)
    require(count in 0..MAX_CALENDARS)
    val calendars = Records(format).use { records ->
        List(count) {
            val header = records.read(source, Header.serializer())
            limits.check(header)
            val holidays = header.holidays
            val events = List(header.count) { index ->
                val record = records.read(source, Event.serializer())
                val event = if (holidays == null) record else record.copy(holidayKey = holidays.country,
                    holidayDefaults = if (holidays.overrides[index] == '1') emptyList() else null)
                require(event.attachments.all { it.key.isEmpty() })
                limits.check(header, event)
                event
            }
            BackupCalendar(header.name, header.color, header.storage, events, header.vaultCalendar, holidays?.country)
        }
    }
    for (file in limits.files.values) {
        val bytes = ByteArray(file.size.toInt())
        files[file.id] = bytes
        source.readFully(bytes)
    }
    return CalendarBackup(calendars, files)
}

private enum class Format {
    ENCRYPTED, PLAIN;

    fun writeSize(out: DataOutputStream, value: Int) {
        if (this == PLAIN) out.writeBytes("$value\n") else out.writeInt(value)
    }

    fun readSize(input: DataInputStream): Int {
        if (this == ENCRYPTED) return input.readInt()
        // Counts and JSON record sizes are at most seven decimal digits. Never allocate a line
        // from an untrusted stream or scan to an unbounded newline.
        var value = 0
        repeat(8) { index ->
            val char = input.readUnsignedByte()
            if (index > 0 && char == '\n'.code) return value
            require(char in '0'.code..'9'.code)
            value = value * 10 + (char - '0'.code)
        }
        error("Size exceeds backup limits")
    }
}

// Each header and event has an independent bound. Avoid a document-sized JSON tree or Base64 file data.
@OptIn(ExperimentalSerializationApi::class)
private class Records(private val format: Format) : OutputStream() {
    private val buffer = ByteArray(MAX_RECORD)
    private var used = 0
    private var remaining = MAX_METADATA

    override fun write(b: Int) {
        require(used < buffer.size)
        buffer[used++] = b.toByte()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        require(len <= buffer.size - used)
        b.copyInto(buffer, used, off, off + len)
        used += len
    }

    fun <T> write(out: DataOutputStream, serializer: KSerializer<T>, value: T) {
        used = 0
        json.encodeToStream(serializer, value, this)
        require(used <= remaining)
        remaining -= used
        format.writeSize(out, used)
        out.write(buffer, 0, used)
        if (format == Format.PLAIN) out.writeByte('\n'.code)
    }

    fun <T> read(input: DataInputStream, serializer: KSerializer<T>): T {
        val size = format.readSize(input)
        require(size in 1..minOf(remaining, buffer.size))
        remaining -= size
        input.readFully(buffer, 0, size)
        if (format == Format.PLAIN) require(input.readUnsignedByte() == '\n'.code)
        return json.decodeFromStream(serializer, ByteArrayInputStream(buffer, 0, size))
    }

    override fun close() = buffer.fill(0)
}

// Check each record before retaining it. A small JSON array can expand into many objects.
private class BackupLimits {
    val files = linkedMapOf<String, Attachment>()
    private val eventIds = EventStorage.entries.associateWith { mutableSetOf<Long>() }
    private val imports = mutableSetOf<Long?>()
    private val calendars = mutableSetOf<Long>()
    private val holidayCountries = mutableSetOf<String>()
    private val holidayDates = mutableSetOf<Pair<LocalDate, String>>()
    private var sourceId: Long? = null
    private var remaining = TOTAL_EVENTS
    private var bytes = MAX_BACKUP_FILE_BYTES
    private var labels = 250_000
    private val counts = CountLimits()

    fun check(calendar: Header) {
        require(calendar.name.isNotBlank() && calendar.name.length <= 65_536 && '\u0000' !in calendar.name)
        require(calendar.count in 0..remaining)
        remaining -= calendar.count
        sourceId = null
        calendar.holidays?.let { holidays ->
            require(calendar.storage == EventStorage.PRIVATE)
            require(holidays.country.length == 2 && holidays.country.all { it in 'A'..'Z' })
            require(holidayCountries.add(holidays.country))
            require(holidays.overrides.length == calendar.count && holidays.overrides.all { it == '0' || it == '1' })
            holidayDates.clear()
        }
        val group = calendar.vaultCalendar
        if (calendar.storage == EventStorage.ENCRYPTED) {
            require(imports.add(group?.id))
            if (group != null) {
                require(group.id > 0 && group.name == calendar.name && group.color == calendar.color)
                group.timedReminders.validateReminders(false)
                group.allDayReminders.validateReminders(true)
                require(group.hiddenCategories.size <= 10_000)
                labels -= group.hiddenCategories.size
                require(labels >= 0 && group.hiddenCategories.none { '\u0000' in it })
            }
        } else {
            require(group == null && calendar.count <= MAX_BACKUP_EVENTS)
        }
    }

    fun check(calendar: Header, event: Event) {
        if (calendar.holidays == null) {
            checkStoredEvent(calendar, event)
        } else {
            require(event.holidayKey == calendar.holidays.country && event.calendarId == -1L && event.id == 0L)
            require(!event.editable && event.allDay && event.repeat == Repeat.NONE)
            require(event.start.year in 2020..2040 && event.end == event.start.plusDays(1))
            require(event.title.isNotBlank() && event.title.length <= 256 && event.title.none { it.isISOControl() })
            require(event.reminders.all { it <= 525_600 })
            require(holidayDates.add(event.firstDay to event.title))
        }
        event.validateFields()
        counts.accept(event)
        labels -= event.categories.size
        require(labels >= 0 && event.attachments.size <= 256)
        for (file in event.attachments) {
            require(files.size < 10_000 && files.put(file.id, file) == null)
            file.validate()
            bytes -= file.size
            require(bytes >= 0)
        }
    }

    private fun checkStoredEvent(calendar: Header, event: Event) {
        require(event.editable && event.holidayKey == null && event.holidayDefaults == null)
        require(event.id > 0 && eventIds.getValue(calendar.storage).add(event.id))
        require(event.storage == calendar.storage && event.importId == calendar.vaultCalendar?.id)
        if (!event.encrypted) {
            if (sourceId == null) {
                require(event.calendarId != -1L && calendars.add(event.calendarId))
                sourceId = event.calendarId
            }
            require(event.calendarId == sourceId)
        }
    }
}

private val mediaType = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+/[A-Za-z0-9!#$%&'*+.^_`|~-]+")

private fun Attachment.validate() {
    require(id.length == 36 && UUID.fromString(id).toString() == id)
    require(name.length in 1..200 && name.isNotBlank() && name != "." && name != "..")
    require(name.none { it.isISOControl() || it == '/' || it == '\\' })
    require(type.length <= 255 && type.matches(mediaType))
    require(size in 0..MAX_BACKUP_ATTACHMENT_BYTES)
    if (key.isEmpty()) return
    require(key.length == 44)
    val decoded = Base64.getDecoder().decode(key)
    try {
        require(decoded.size == 32)
    } finally {
        decoded.fill(0)
    }
}

private fun List<Int>.validateReminders(allDay: Boolean) {
    val minimum = if (allDay) -1439 else 0
    require(size <= MAX_REMINDERS && distinct().size == size && all { it >= minimum })
}

fun Event.validateForExchange() {
    require(editable)
    validateFields()
}

private fun Event.validateFields() {
    require(validRepeat() && start < end)
    require(start.year in 1..9999 && end.year in 1..9999 && (repeatUntil == null || repeatUntil.year in 1..9999))
    val source = ZoneId.of(zoneId)
    val zone = if (allDay) ZoneOffset.UTC else source
    if (allDay) require(start.toLocalTime() == LocalTime.MIDNIGHT && end.toLocalTime() == LocalTime.MIDNIGHT)
    require(zone.rules.getValidOffsets(start).isNotEmpty() && zone.rules.getValidOffsets(end).isNotEmpty())
    if (repeat != Repeat.NONE) {
        require(Duration.between(start.atZone(zone), end.atZone(zone)).seconds in 1..Int.MAX_VALUE.toLong())
    }
    reminders.validateReminders(allDay)
    require(categories.validCategoryLabels())
    require(listOf(title, location, notes, url).all { it.length <= MAX_RECORD && '\u0000' !in it })
}
