package com.lunacalendar.core

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.URI
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.zone.ZoneOffsetTransition
import java.time.zone.ZoneOffsetTransitionRule
import java.util.Locale
import java.util.UUID
import kotlin.math.absoluteValue

private val stamp = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)

/** Writes one UTF-8 calendar, omitting private identifiers and attachments. The caller owns the stream. */
fun writeICalendar(output: OutputStream, name: String, events: List<Event>, color: Int? = null) {
    require(name.isNotBlank() && name.trim() == name && name.length <= MAX_ICAL_LINE)
    require(events.size <= MAX_ICAL_EVENTS)
    val counts = CountLimits()
    val zones = mutableMapOf<ZoneId, Int>()
    for (event in events) {
        event.validateForExchange()
        require(event.start.nano == 0 && event.end.nano == 0)
        counts.accept(event)
        if (!event.allDay && event.zoneId != "UTC") {
            val zone = ZoneId.of(event.zoneId)
            zones[zone] = minOf(zones[zone] ?: event.start.year, event.start.year)
        }
    }
    // Finish all validation, including byte and unfolding limits, before publishing anything.
    val writer = CalendarLines()
    with(writer) {
        line("BEGIN:VCALENDAR")
        line("VERSION:2.0")
        line("PRODID:-//Luna Calendar//Calendar//EN")
        line("CALSCALE:GREGORIAN")
        line("NAME:${name.escaped()}")
        line("X-WR-CALNAME:${name.escaped()}")
        color?.let { writeColor(it, "X-APPLE-CALENDAR-COLOR") }
        for ((zone, year) in zones) timeZone(zone, year)
        val created = LocalDateTime.now(ZoneOffset.UTC).format(stamp) + "Z"
        for (event in events) writeEvent(event, created)
        line("END:VCALENDAR")
        writeTo(output)
    }
}

private fun String.escaped() = replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
    .replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\\n")

private class CalendarLines {
    private val output = ByteArrayOutputStream()
    private var lines = 0

    fun writeTo(target: OutputStream) {
        output.writeTo(target)
        target.flush()
    }

    fun line(text: String) {
        require(++lines <= MAX_ICAL_LINES && text.length in 1..MAX_ICAL_LINE)
        require(text.none { it != '\t' && (it < ' ' || it == '\u007f') })
        val bytes = text.encodeToByteArray(throwOnInvalidSequence = true)
        require(bytes.size <= MAX_ICAL_LINE)
        var start = 0
        while (start < bytes.size) {
            val indent = if (start == 0) 0 else 1
            var end = minOf(start + 75 - indent, bytes.size)
            while (end < bytes.size && (bytes[end].toInt() and 0xc0) == 0x80) end--
            require(output.size() + indent + (end - start) + 2 <= MAX_ICAL_BYTES)
            if (indent != 0) output.write(' '.code)
            output.write(bytes, start, end - start)
            output.write(13)
            output.write(10)
            start = end
        }
    }

    fun writeColor(argb: Int, property: String) {
        val digits = argb.toUInt().toString(16).uppercase().padStart(8, '0')
        line("$property:#${digits.takeLast(6)}")
        if (argb ushr 24 != 255) line("X-LUNA-ARGB:$digits")
    }

    fun writeEvent(event: Event, created: String) {
        line("BEGIN:VEVENT")
        line("UID:${UUID.randomUUID()}@lunacalendar")
        line("DTSTAMP:$created")
        fun dateTime(property: String, value: LocalDateTime) {
            line(when {
                event.allDay -> "$property;VALUE=DATE:${value.toLocalDate().format(DateTimeFormatter.BASIC_ISO_DATE)}"
                event.zoneId == "UTC" -> "$property:${value.format(stamp)}Z"
                else -> {
                    val id = if (':' in event.zoneId) "\"${event.zoneId}\"" else event.zoneId
                    "$property;TZID=$id:${value.format(stamp)}"
                }
            })
        }
        dateTime("DTSTART", event.start)
        dateTime("DTEND", event.end)
        if (event.repeat != Repeat.NONE) {
            val rule = event.recurrenceText()
            require(event.withRecurrence(rule) == event)
            line("RRULE:$rule")
            for (day in event.excludedDates) dateTime("EXDATE", day.atTime(event.start.toLocalTime()))
        }
        line("SUMMARY:${event.title.escaped()}")
        if (event.location.isNotEmpty()) line("LOCATION:${event.location.escaped()}")
        if (event.notes.isNotEmpty()) line("DESCRIPTION:${event.notes.escaped()}")
        if (event.url.isNotEmpty()) {
            require(URI.create(event.url).isAbsolute)
            line("URL:${event.url}")
        }
        if (event.categories.isNotEmpty()) {
            require(event.categories.sumOf { it.length.toLong() } <= MAX_ICAL_LINE)
            line("CATEGORIES:" + event.categories.joinToString(",") { it.escaped() })
        }
        event.color?.let { writeColor(it, "X-APPLE-EVENT-COLOR") }
        for (offset in event.reminders) {
            line("BEGIN:VALARM")
            line("ACTION:DISPLAY")
            line("TRIGGER:" + reminderDuration(offset, event.allDay))
            line("DESCRIPTION:Reminder")
            line("END:VALARM")
        }
        line("END:VEVENT")
    }

    // Include the zone definition even for clients without an IANA database. Historical
    // transitions use exact local onsets, then yearly rules continue beyond that table.
    fun timeZone(zone: ZoneId, year: Int) {
        val rules = zone.rules
        val first = LocalDateTime.of(maxOf(1, year - 1), 1, 1, 0, 0)
        val offset = rules.getOffset(first)
        line("BEGIN:VTIMEZONE")
        line("TZID:${zone.id}")
        observation(first, offset, offset, daylight = rules.isDaylightSavings(first.atZone(zone).toInstant()))
        val history = rules.transitions
        val groups = history.filter { it.dateTimeBefore >= first }.groupBy {
            Triple(it.offsetBefore, it.offsetAfter, rules.isDaylightSavings(it.instant))
        }
        for ((type, entries) in groups) {
            val (from, to, daylight) = type
            val dates = entries.map(ZoneOffsetTransition::getDateTimeBefore)
            observation(dates.first(), from, to, daylight, dates.drop(1))
        }
        val last = history.lastOrNull()?.dateTimeBefore
        for (rule in rules.transitionRules) {
            var onset = rule.createTransition(maxOf(first.year, last?.year ?: first.year))
            if (last != null && onset.dateTimeBefore <= last) onset = rule.createTransition(last.year + 1)
            observation(onset.dateTimeBefore, onset.offsetBefore, onset.offsetAfter,
                rules.isDaylightSavings(onset.instant), repeat = rule.annualRule())
        }
        line("END:VTIMEZONE")
    }

    private fun observation(
        start: LocalDateTime, from: ZoneOffset, to: ZoneOffset, daylight: Boolean,
        dates: List<LocalDateTime> = emptyList(), repeat: String? = null,
    ) {
        val type = if (daylight) "DAYLIGHT" else "STANDARD"
        line("BEGIN:$type")
        line("DTSTART:${start.format(stamp)}")
        line("TZOFFSETFROM:${from.offsetText()}")
        line("TZOFFSETTO:${to.offsetText()}")
        if (dates.isNotEmpty()) line("RDATE:" + dates.joinToString(",") { it.format(stamp) })
        if (repeat != null) line("RRULE:$repeat")
        line("END:$type")
    }
}

// All-day leads include nominal calendar days. Timed leads use elapsed hours even
// across a daylight saving change.
private fun reminderDuration(offset: Int, allDay: Boolean): String = buildString {
    if (offset > 0) append('-')
    append('P')
    val days = if (allDay) offset.absoluteValue / 1440 else 0
    val minutes = offset.absoluteValue - days * 1440
    if (days > 0) append(days).append('D')
    if (offset == 0) append("T0S")
    if (minutes != 0) {
        append('T')
        if (minutes >= 60) append(minutes / 60).append('H')
        if (minutes % 60 != 0) append(minutes % 60).append('M')
    }
}

private fun ZoneOffset.offsetText(): String = if (this == ZoneOffset.UTC) "+0000" else id.replace(":", "")

// Translate the local onset, including rules originally expressed in UTC or standard time.
// Check a complete Gregorian cycle before expressing a rule with BYDAY or BYMONTHDAY.
private fun ZoneOffsetTransitionRule.annualRule(): String {
    val sample = (2000..2399).map { createTransition(it).dateTimeBefore }
    val first = sample.first()
    require(sample.all { it.month == first.month && it.toLocalTime() == first.toLocalTime() })
    val prefix = "FREQ=YEARLY;BYMONTH=${first.monthValue};"
    val days = sample.map { it.dayOfMonth }.toSortedSet()
    if (days.size == 1) return prefix + "BYMONTHDAY=${first.dayOfMonth}"
    require(sample.all { it.dayOfWeek == first.dayOfWeek })
    val weekday = first.dayOfWeek.name.take(2)
    val ordinal = (first.dayOfMonth + 6) / 7
    if (days.all { (it + 6) / 7 == ordinal }) return prefix + "BYDAY=$ordinal$weekday"
    val reverse = sample.map { it.dayOfMonth - it.toLocalDate().lengthOfMonth() - 1 }.toSortedSet()
    if (reverse.first() >= -7) return prefix + "BYDAY=-1$weekday"
    val range = if (days.size == 7) days else reverse
    require(range.size == 7 && range.last() - range.first() == 6)
    return prefix + "BYDAY=$weekday;BYMONTHDAY=" + range.joinToString(",")
}
