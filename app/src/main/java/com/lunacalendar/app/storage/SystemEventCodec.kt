package com.lunacalendar.app.storage

import android.content.ContentValues
import android.database.Cursor
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import com.lunacalendar.core.Event
import com.lunacalendar.core.MAX_REMINDERS
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.recurrenceText
import com.lunacalendar.core.validRepeat
import com.lunacalendar.core.withRecurrence
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

private val utc = ZoneId.of("UTC")
private val providerTime = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)

// Android's RecurrenceSet defaults to UTC. Derive each offset independently so a series
// spanning a clock change still excludes the original local start on either side.
private fun Event.exdates(zone: ZoneId): String? {
    if (excludedDates.isEmpty()) return null
    require(repeat != Repeat.NONE && start.nano == 0)
    return excludedDates.joinToString(",") { day ->
        if (allDay) day.format(DateTimeFormatter.BASIC_ISO_DATE)
        else day.atTime(start.toLocalTime()).atZone(zone).withZoneSameInstant(ZoneOffset.UTC)
            .format(providerTime) + "Z"
    }
}

private fun readExdates(
    raw: String, allDay: Boolean, eventZone: ZoneId, masterTime: LocalTime?,
): List<LocalDate> {
    if (raw.isEmpty()) return emptyList()
    val days = linkedSetOf<LocalDate>()
    for (line in raw.lineSequence()) {
        val prefix = if (';' in line) ZoneId.of(line.substringBefore(';')) else ZoneOffset.UTC
        for (entry in line.substringAfter(';').split(',')) {
            val instant = if (entry.length == 8) {
                require(allDay)
                LocalDate.parse(entry, DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay(prefix).toInstant()
            } else {
                val tz = if (entry.endsWith('Z')) ZoneOffset.UTC else prefix
                LocalDateTime.parse(entry.removeSuffix("Z"), providerTime).atZone(tz).toInstant()
            }
            val day = instant.atZone(eventZone).toLocalDate()
            // An arbitrary external exception may not correspond to the start of a day in
            // this series. Editing it as a date-only exclusion would change its meaning.
            if (masterTime != null) require(day.atTime(masterTime).atZone(eventZone).toInstant() == instant)
            require(day.year in 1..9999)
            days.add(day)
        }
    }
    return days.toList()
}

internal fun Event.providerValues(before: Event?): ContentValues {
    require(end > start && validRepeat())
    val zone = if (allDay) utc else ZoneId.of(zoneId)
    if (allDay) require(start.toLocalTime() == LocalTime.MIDNIGHT && end.toLocalTime() == LocalTime.MIDNIGHT)
    require(zone.rules.getValidOffsets(start).isNotEmpty() && zone.rules.getValidOffsets(end).isNotEmpty())
    val begin = start.atZone(zone).toInstant()
    val finish = end.atZone(zone).toInstant()
    return ContentValues().apply {
        put(Events.TITLE, title)
        put(Events.EVENT_LOCATION, location)
        put(Events.DESCRIPTION, notes)
        if (color != before?.color) {
            // Keep an external calendar's palette link unless the user overrides its color.
            if (before != null) putNull(Events.EVENT_COLOR_KEY)
            put(Events.EVENT_COLOR, color)
        }
        put(Events.ALL_DAY, if (allDay) 1 else 0)
        put(Events.EVENT_TIMEZONE, zone.id)
        put(Events.EVENT_END_TIMEZONE, zone.id)
        put(Events.DTSTART, begin.toEpochMilli())
        put(Events.EXDATE, exdates(zone))
        if (repeat == Repeat.NONE) {
            put(Events.DTEND, finish.toEpochMilli())
            putNull(Events.DURATION)
            putNull(Events.RRULE)
        } else {
            val duration = Duration.between(begin, finish)
            require(duration.seconds in 1..Int.MAX_VALUE.toLong())
            putNull(Events.DTEND)
            put(Events.DURATION, if (allDay) "P${duration.toDays()}D" else "PT${duration.seconds}S")
            put(Events.RRULE, recurrenceText())
        }
    }
}

private val commonColumns = arrayOf(
    Events.CALENDAR_ID, Events.CALENDAR_ACCESS_LEVEL, Events.TITLE, Events.EVENT_LOCATION, Events.EVENT_COLOR,
    Events.DESCRIPTION, Events.ALL_DAY, Events.EVENT_TIMEZONE, Events.EVENT_END_TIMEZONE,
    Events.RRULE, Events.RDATE, Events.EXDATE, Events.EXRULE, Events.ORIGINAL_ID,
    Events.ORIGINAL_SYNC_ID, Events.ORIGINAL_INSTANCE_TIME, Events.HAS_ALARM,
)
internal val masterColumns = commonColumns + arrayOf(Events._ID, Events.DTSTART, Events.DTEND, Events.DURATION)
internal val instanceColumns = commonColumns + arrayOf(Instances.EVENT_ID, Instances.BEGIN, Instances.END)

internal fun Cursor.text(column: String): String = getString(getColumnIndexOrThrow(column)).orEmpty()
internal fun Cursor.long(column: String): Long = getLong(getColumnIndexOrThrow(column))

internal fun Cursor.readEvent(displayZone: ZoneId? = null, forExport: Boolean = false): Event? {
    val instance = displayZone != null
    val allDay = long(Events.ALL_DAY) != 0L
    val startZone = text(Events.EVENT_TIMEZONE)
    val endZone = text(Events.EVENT_END_TIMEZONE)
    val source = try {
        if (allDay) utc else ZoneId.of(startZone)
    } catch (_: DateTimeException) {
        null
    }
    val zone = if (allDay) utc else displayZone ?: source ?: ZoneId.systemDefault()
    val begin = Instant.ofEpochMilli(long(if (instance) Instances.BEGIN else Events.DTSTART))
    val finish = when {
        instance -> Instant.ofEpochMilli(long(Instances.END))
        !isNull(getColumnIndexOrThrow(Events.DTEND)) -> Instant.ofEpochMilli(long(Events.DTEND))
        else -> durationEnd(begin, text(Events.DURATION))
    }
    val start = LocalDateTime.ofInstant(begin, zone)
    val end = finish?.let { LocalDateTime.ofInstant(it, zone) }
    // A readable calendar can be copied even when the original is read-only.
    val editable = (forExport || long(Events.CALENDAR_ACCESS_LEVEL) >= Calendars.CAL_ACCESS_CONTRIBUTOR) &&
        source != null && (allDay || endZone.isEmpty() || endZone == startZone) &&
        end != null && end > start && (instance ||
        (start.atZone(zone).toInstant() == begin && end.atZone(zone).toInstant() == finish))
    val id = long(if (instance) Instances.EVENT_ID else Events._ID)
    val calendar = long(Events.CALENDAR_ID)
    if (id <= 0 || calendar <= 0) return null
    val event = Event(
        id = id,
        calendarId = calendar,
        title = text(Events.TITLE),
        location = text(Events.EVENT_LOCATION),
        notes = text(Events.DESCRIPTION),
        color = if (isNull(getColumnIndexOrThrow(Events.EVENT_COLOR))) null
            else long(Events.EVENT_COLOR).toInt() or 0xff000000.toInt(),
        start = start,
        end = end ?: start,
        zoneId = zone.id,
        allDay = allDay,
        editable = editable,
    )
    if (isRecurrenceException() || customFields.any { text(it).isNotEmpty() }) {
        return event.copy(repeat = Repeat.CUSTOM, editable = false)
    }
    val rule = text(Events.RRULE)
    val exdates = text(Events.EXDATE)
    if (rule.isEmpty()) return if (exdates.isEmpty()) event else event.copy(repeat = Repeat.CUSTOM, editable = false)
    return try {
        // Instances are displayed in the viewer's zone, but weekdays belong to the series' original zone.
        val local = if (source == null || source == zone) event
            else event.copy(start = LocalDateTime.ofInstant(begin, source), zoneId = source.id)
        val exclusions = readExdates(exdates, allDay, source ?: zone, if (instance) null else local.start.toLocalTime())
        local.copy(excludedDates = exclusions).withRecurrence(rule).copy(start = event.start, zoneId = event.zoneId)
    } catch (_: IllegalArgumentException) {
        event.copy(repeat = Repeat.CUSTOM, editable = false)
    } catch (_: DateTimeException) {
        event.copy(repeat = Repeat.CUSTOM, editable = false)
    }
}

private val secondsOnly = Regex("[+]?[P]([0-9]+)S")
private val weeksOnly = Regex("[+]?[P]([0-9]+)W")

private fun durationEnd(start: Instant, value: String): Instant? = try {
    // Some Android calendars write P3600S instead of the RFC form PT3600S.
    val duration = when {
        secondsOnly.matches(value) -> Duration.ofSeconds(value.substringAfter('P').dropLast(1).toLong())
        weeksOnly.matches(value) -> Duration.ofDays(Math.multiplyExact(value.substringAfter('P').dropLast(1).toLong(), 7L))
        else -> Duration.parse(value)
    }
    start.plus(duration)
} catch (_: DateTimeException) {
    null
} catch (_: ArithmeticException) {
    null
} catch (_: NumberFormatException) {
    null
}

private val customFields = listOf(Events.RDATE, Events.EXRULE)

internal fun Cursor.isRecurrenceException(): Boolean =
    text(Events.ORIGINAL_ID).isNotEmpty() || text(Events.ORIGINAL_SYNC_ID).isNotEmpty() ||
        text(Events.ORIGINAL_INSTANCE_TIME).isNotEmpty()

internal fun Event.asStored(appAlarms: Boolean = false) = copy(
    zoneId = if (allDay) "UTC" else zoneId, color = color?.or(0xff000000.toInt()),
    reminders = if (appAlarms) emptyList() else reminders.sorted(),
)

internal fun Event.providerFields() = asStored().copy(
    url = "", categories = emptyList(), attachments = emptyList(),
)

internal fun Event.checkReminders(limit: Int, minimum: Int = 0) {
    require(reminders.size <= limit && reminders.all { it >= minimum })
    require(reminders.distinct().size == reminders.size)
}

// A malformed account row should not hide the rest of the calendar.
internal fun Cursor.readAccountEvent(displayZone: ZoneId? = null): Event? {
    if (isNull(getColumnIndexOrThrow(if (displayZone == null) Events.DTSTART else Instances.BEGIN))) return null
    return try {
        readEvent(displayZone)?.takeIf { it.start.year in 1..9999 && it.end.year in 1..9999 }?.copy(editable = false)
    } catch (_: DateTimeException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: ArithmeticException) {
        null
    }
}

internal data class ProviderReminder(val minutes: Int, val method: Int)

internal fun Event.withReminders(alarms: List<ProviderReminder>): Event {
    if (alarms.isEmpty()) return this
    val minutes = alarms.map { it.minutes }.sorted()
    val supported = alarms.all {
        it.minutes >= 0 && (it.method == Reminders.METHOD_ALERT || it.method == Reminders.METHOD_DEFAULT)
    } && minutes.distinct().size == minutes.size && minutes.size <= MAX_REMINDERS
    return copy(reminders = minutes.filter { it >= 0 }, editable = editable && supported)
}
