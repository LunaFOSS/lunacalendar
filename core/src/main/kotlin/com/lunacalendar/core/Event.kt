package com.lunacalendar.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

const val MAX_REMINDERS = 25

// -1 indicates no backing calendar, used by unassigned drafts and built-in holidays. Private calendar IDs start at -2 and decrease.
const val PRIVATE_CALENDAR_ID = -2L

enum class EventStorage { SYSTEM, PRIVATE, ENCRYPTED }

@Serializable
data class Attachment(val id: String, val name: String, val type: String, val size: Long, val key: String) {
    override fun toString() = "Attachment($id)"
}

enum class Repeat { NONE, DAILY, WEEKLY, MONTHLY, YEARLY, CUSTOM }

// The provider allocates positive calendar IDs. Zero belongs exclusively to the vault.
@Serializable
data class Event(
    val id: Long = 0,
    val calendarId: Long = 0,
    val title: String,
    @Serializable(with = DateTimeCodec::class) val start: LocalDateTime,
    @Serializable(with = DateTimeCodec::class) val end: LocalDateTime,
    val allDay: Boolean = false,
    val zoneId: String = ZoneId.systemDefault().id,
    val location: String = "",
    val notes: String = "",
    val repeat: Repeat = Repeat.NONE,
    @Serializable(with = DateCodec::class) val repeatUntil: LocalDate? = null,
    // Minutes before the start. All-day offsets count from local midnight and can fall later that day.
    val reminders: List<Int> = emptyList(),
    val editable: Boolean = true,
    val color: Int? = null,
    val repeatRule: RepeatRule = RepeatRule(),
    val url: String = "",
    val categories: List<String> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val importId: Long? = null,
    // Supported rules have at most one start per date, in the series' original time zone.
    val excludedDates: List<@Serializable(with = DateCodec::class) LocalDate> = emptyList(),
    // Built-in holiday names and dates come from the bundled catalog. Personal details are stored separately.
    @kotlinx.serialization.Transient val holidayKey: String? = null,
    // Present only when this date overrides its holiday calendar’s current reminders.
    @kotlinx.serialization.Transient val holidayDefaults: List<Int>? = null,
) {
    init { require(importId == null || (calendarId == 0L && importId > 0L)) }

    val encrypted get() = calendarId == 0L
    val isPrivate get() = calendarId <= PRIVATE_CALENDAR_ID
    val storage get() = when {
        encrypted -> EventStorage.ENCRYPTED
        isPrivate -> EventStorage.PRIVATE
        else -> EventStorage.SYSTEM
    }
    val firstDay: LocalDate get() = start.toLocalDate()
    val lastDay: LocalDate get() = maxOf(firstDay, end.minusNanos(1).toLocalDate())
}

private object DateTimeCodec : KSerializer<LocalDateTime> {
    override val descriptor = PrimitiveSerialDescriptor("LocalDateTime", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalDateTime) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalDateTime = LocalDateTime.parse(decoder.decodeString())
}

private object DateCodec : KSerializer<LocalDate> {
    override val descriptor = PrimitiveSerialDescriptor("LocalDate", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalDate) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalDate = LocalDate.parse(decoder.decodeString())
}

fun Event.inCategories(excluded: Set<String>): Boolean =
    categories.visibleIn(excluded)

fun List<Event>.categoryCounts(): Map<String, Int> {
    val counts = flatMap { it.categories.ifEmpty { listOf("") } }.groupingBy { it }.eachCount()
    return counts.takeIf { it.keys.any(String::isNotEmpty) }.orEmpty()
}
