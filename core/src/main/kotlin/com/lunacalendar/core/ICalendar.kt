package com.lunacalendar.core

import java.io.InputStream
import java.time.DateTimeException
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

data class ImportedCalendar(
    val name: String?, val color: Int?, val events: List<Event>,
    val skippedEntries: List<SkippedEntry> = emptyList(),
    val partials: Map<Int, PartialImport> = emptyMap(),
) {
    val skipped get() = skippedEntries.size

    // Stable negative indices keep the event picker and category filters independent of the
    // order in which the user approves or removes partial entries.
    fun choices(approved: Set<Int>) = buildList {
        addAll(events.withIndex())
        for ((position, candidate) in partials) {
            if (position in approved) add(IndexedValue(-position, candidate.event))
        }
    }
}

data class PartialImport(val event: Event, val changes: Set<SkipReason>) {
    override fun toString() = "PartialImport($changes)"
}

// Position is the 1-based VEVENT number in the file. Keep no raw calendar data, exception
// messages or extra fields such as attendees, descriptions or URLs in the rejection report.
data class SkippedEntry(val position: Int, val title: String, val date: LocalDate?, val reason: SkipReason)

enum class SkipReason {
    METHOD, CANCELLED, STATUS, DUPLICATE_ID, SERIES_EXCEPTION, REPEATED_FIELD, TEXT_ENCODING,
    MISSING_START, START, TIME_ZONE, END, DURATION, REMINDER, REMINDER_LIMIT, REPEAT, REPEAT_LIMIT,
    EXTRA_DATES, EXCLUSION_RULE, DETACHED, EXCLUSION_LIMIT, MALFORMED
}

private class Rejected(val reason: SkipReason) : RuntimeException()

private inline fun <T> parseField(reason: SkipReason, parse: () -> T): T = try {
    parse()
} catch (_: IllegalArgumentException) {
    throw Rejected(reason)
} catch (_: DateTimeException) {
    throw Rejected(reason)
} catch (_: ArithmeticException) {
    throw Rejected(reason)
}

private inline fun <T> MutableSet<SkipReason>.optional(parse: () -> T): T? = try {
    parse()
} catch (failure: Rejected) {
    add(failure.reason)
    null
}

private class ParsedEntry(
    val position: Int,
    val uid: String?,
    val instance: Property?,
    val explicit: Set<String>,
    var event: Event?,
    val rejection: SkippedEntry?,
    val changes: MutableSet<SkipReason>,
    val exclusions: MutableSet<LocalDate>,
) {
    var consumed = false
    val cancelled get() = rejection?.reason == SkipReason.CANCELLED

    fun exclude(day: LocalDate) {
        if (exclusions.size < RepeatRule.MAX_COUNT || day in exclusions) exclusions.add(day)
        else changes.add(SkipReason.EXCLUSION_LIMIT)
    }
}

internal const val MAX_ICAL_BYTES = 5 * 1024 * 1024
internal const val MAX_ICAL_LINE = 64 * 1024
internal const val MAX_ICAL_EVENTS = 5_000
internal const val MAX_ICAL_LINES = 100_000
private val utc = ZoneId.of("UTC")
private val dateTime = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)

/** Reads one UTF-8 VCALENDAR. The caller owns the stream. No URI or attachment is opened. */
fun readICalendar(input: InputStream, zone: ZoneId = ZoneId.systemDefault()): ImportedCalendar {
    val stack = mutableListOf<String>()
    val calendar = Fields()
    val counts = CountLimits()
    val entries = mutableListOf<ParsedEntry>()
    var event = Fields()
    var complete = false
    for ((index, line) in contentLines(input).withIndex()) {
        require(index < MAX_ICAL_LINES && !complete)
        val parent = stack.lastOrNull()
        val property = try { property(line) } catch (failure: IllegalArgumentException) {
            // An unreadable field inside an otherwise bounded VEVENT is recoverable. Never
            // guess component boundaries or continue after a malformed document header.
            val name = line.trimStart().uppercase()
            if (name.startsWith("BEGIN") || name.startsWith("END")) throw failure
            when {
                parent == "VEVENT" -> event.malformed = true
                parent == "VALARM" && stack.getOrNull(stack.lastIndex - 1) == "VEVENT" ->
                    event.alarms.last().malformed = true
                else -> throw failure
            }
            continue
        }
        when (property.name) {
            "BEGIN" -> {
                val type = property.value.uppercase()
                require(stack.size < 8 && type.matches(token))
                require((parent == null) == (type == "VCALENDAR"))
                when (type) {
                    "VEVENT" -> {
                        require(parent == "VCALENDAR" && entries.size < MAX_ICAL_EVENTS)
                        event = Fields()
                    }
                    "VALARM" -> if (parent == "VEVENT") {
                        require(event.alarms.size < 64)
                        event.alarms.add(Fields())
                    }
                }
                stack.add(type)
            }
            "END" -> {
                require(parent != null && parent.equals(property.value, ignoreCase = true))
                stack.removeAt(stack.lastIndex)
                when (parent) {
                    "VCALENDAR" -> complete = true
                    "VEVENT" -> entries.add(event.parse(entries.size + 1, zone, counts))
                }
            }
            else -> when (parent) {
                null -> throw IllegalArgumentException("Expected VCALENDAR")
                "VCALENDAR" -> calendar.add(property)
                "VEVENT" -> event.add(property)
                "VALARM" -> if (stack.getOrNull(stack.lastIndex - 1) == "VEVENT") event.alarms.last().add(property)
            }
        }
    }
    require(complete && stack.isEmpty() && calendar.invalid == null)
    require(calendar["VERSION"]?.value.let { it == null || it == "2.0" })
    require(calendar["CALSCALE"]?.value.let { it == null || it.equals("GREGORIAN", true) })
    val methodIssue = when (calendar["METHOD"]?.value?.uppercase()) {
        null, "PUBLISH", "REQUEST" -> null
        "CANCEL" -> SkipReason.CANCELLED
        else -> SkipReason.METHOD
    }
    if (methodIssue != SkipReason.CANCELLED) resolveSeries(entries)
    val events = mutableListOf<Event>()
    val skipped = mutableListOf<SkippedEntry>()
    val partials = mutableMapOf<Int, PartialImport>()
    for (entry in entries) {
        if (entry.consumed) continue
        val rejected = entry.rejection
        if (rejected != null) {
            skipped += if (methodIssue == SkipReason.CANCELLED) rejected.copy(reason = methodIssue) else rejected
            continue
        }
        val eventData = checkNotNull(entry.event)
        val standalone = eventData.repeat == Repeat.NONE
        val excluded = standalone && eventData.firstDay in entry.exclusions
        val value = if (standalone || entry.exclusions.isEmpty()) eventData
            else eventData.copy(excludedDates = entry.exclusions.sorted())
        val reason = when {
            methodIssue == SkipReason.CANCELLED || excluded -> SkipReason.CANCELLED
            methodIssue != null -> methodIssue
            else -> entry.changes.firstOrNull()
        }
        if (reason == null) events.add(value)
        else {
            skipped += SkippedEntry(entry.position, value.title.preview(), value.firstDay, reason)
            if (reason != SkipReason.CANCELLED) partials[entry.position] = PartialImport(value, entry.changes + reason)
        }
    }
    val name = (calendar["NAME"] ?: calendar["X-WR-CALNAME"])?.text()?.trim()?.takeIf { it.isNotEmpty() }
    return ImportedCalendar(name, calendar.color(), events, skipped, partials)
}

// Match the original occurrence in the master's zone, even if an override moved to a different
// date or was listed before the master. Never import a cancellation as an event of its own.
private fun resolveSeries(entries: List<ParsedEntry>) {
    for ((uid, group) in entries.groupBy { it.uid }) {
        val master = if (uid == null) null else group.singleOrNull { it.instance == null }
        if (master == null) {
            val duplicate = uid != null && group.count { it.instance == null } > 1
            for (item in group) {
                if (duplicate) item.changes.add(SkipReason.DUPLICATE_ID)
                else if (item.instance != null) item.changes.add(SkipReason.DETACHED)
            }
            continue
        }
        if (group.size == 1) continue
        val series = master.event
        val seen = mutableMapOf<LocalDate, ParsedEntry>()
        for (item in group) {
            val id = item.instance ?: continue
            if (master.cancelled) {
                item.consumed = true
                continue
            }
            if (series == null) {
                item.changes.add(SkipReason.DETACHED)
                continue
            }
            val day = master.changes.optional { id.excludedDay(ZoneId.of(series.zoneId)) }
            if (day == null || "RANGE" in id.params) {
                master.changes.add(SkipReason.SERIES_EXCEPTION)
                item.changes.add(SkipReason.DETACHED)
            }
            if (day != null) {
                master.exclude(day)
                val prior = seen.put(day, item)
                if (prior != null) {
                    prior.changes.add(SkipReason.DUPLICATE_ID)
                    item.changes.add(SkipReason.DUPLICATE_ID)
                }
                if (item.cancelled) {
                    item.consumed = true
                    continue
                }
            }
            val changed = item.event ?: continue
            val fields = item.explicit
            val end = if ("DTEND" !in fields && "DURATION" !in fields && changed.allDay == series.allDay) {
                val source = ZoneId.of(series.zoneId)
                val target = ZoneId.of(changed.zoneId)
                val span = Duration.between(series.start.atZone(source), series.end.atZone(source))
                val candidate = changed.start.atZone(target).plus(span).toLocalDateTime()
                if (candidate > changed.start && candidate.year <= 9999) candidate else changed.end
            } else changed.end
            item.event = changed.copy(
                title = if ("SUMMARY" in fields) changed.title else series.title,
                location = if ("LOCATION" in fields) changed.location else series.location,
                notes = if ("DESCRIPTION" in fields) changed.notes else series.notes,
                categories = if ("CATEGORIES" in fields) changed.categories else series.categories,
                url = if ("URL" in fields) changed.url else series.url,
                reminders = if ("VALARM" in fields || changed.allDay != series.allDay) changed.reminders else series.reminders,
                color = changed.color ?: series.color,
                end = end,
            )
        }
    }
}

private fun Property.excludedDay(zone: ZoneId): LocalDate = parseField(SkipReason.SERIES_EXCEPTION) {
    val day = if (value.length == 8) date(value) else try {
        time(zone).value.withZoneSameInstant(zone).toLocalDate()
    } catch (_: Rejected) { throw Rejected(SkipReason.SERIES_EXCEPTION) }
    require(day.year in 1..9999)
    day
}

private fun String.preview() = take(256).replace('\n', ' ').replace('\t', ' ').trim()

// Unfold before decoding. Some exporters even split a multi-byte UTF-8 code point across lines.
private fun contentLines(input: InputStream): Sequence<String> = sequence {
    val source = input.buffered()
    val line = ByteArray(MAX_ICAL_LINE)
    var length = 0
    var total = 0
    var newLine = true
    fun read(): Int {
        val byte = source.read()
        if (byte >= 0) require(++total <= MAX_ICAL_BYTES)
        return byte
    }
    fun decode() = line.decodeToString(0, length, throwOnInvalidSequence = true)
    while (true) {
        val byte = read()
        if (byte == -1) break
        if (newLine) {
            newLine = false
            if (byte == 32 || byte == 9) {
                require(length != 0)
                continue
            }
            if (length > 0) yield(decode())
            length = 0
        }
        if (byte == 13 || byte == 10) {
            if (byte == 13) require(read() == 10)
            newLine = true
        } else {
            require(length < MAX_ICAL_LINE && (byte == 9 || byte >= 32))
            line[length++] = byte.toByte()
        }
    }
    if (length > 0) yield(decode())
}

private val token = Regex("[A-Za-z0-9-]+")
private data class Property(val name: String, val params: Map<String, String>, val value: String) {
    fun readable() = (params["ENCODING"] ?: "8BIT").equals("8BIT", true) &&
        (params["CHARSET"] ?: "UTF-8").equals("UTF-8", true)

    fun text() = buildString {
        var escaped = false
        for (char in value) {
            if (escaped) {
                append(when (char) {
                    'N', 'n' -> '\n'
                    ',', ';', '\\', ':' -> char
                    else -> { append('\\'); char }
                })
                escaped = false
            } else if (char == '\\') escaped = true else append(char)
        }
        if (escaped) append('\\')
    }
}

private fun property(line: String): Property {
    val params = mutableMapOf<String, String>()
    var name: String? = null
    var first = 0
    var quoted = false
    for ((index, char) in line.withIndex()) {
        if (char == '"') quoted = !quoted
        if (quoted || (char != ';' && char != ':')) continue
        val part = line.substring(first, index)
        if (name == null) {
            name = part.removePrefix("\uFEFF").uppercase()
            require(name.matches(token))
        } else {
            val key = part.substringBefore('=').uppercase()
            require('=' in part && key.matches(token) && params.size < 64)
            require(params.put(key, part.substringAfter('=').removeSurrounding("\"")) == null)
        }
        if (char == ':') return Property(name, params, line.substring(index + 1))
        first = index + 1
    }
    throw IllegalArgumentException("Malformed iCalendar property")
}

private class Fields {
    private val fields = mutableMapOf<String, Property>()
    private val categories = linkedSetOf<String>()
    private val exclusions = mutableListOf<Property>()
    var invalid: SkipReason? = null
        private set
    var malformed = false
    val alarms = mutableListOf<Fields>()
    operator fun get(name: String) = fields[name]

    fun add(property: Property) {
        require(fields.size < 256)
        if (property.name == "EXDATE") exclusions.add(property)
        if (property.name == "CATEGORIES") {
            // Split on unescaped commas before unescaping the individual TEXT values.
            var from = 0
            var escaped = false
            for (i in 0..property.value.length) {
                val c = property.value.getOrNull(i)
                if (c == null || c == ',' && !escaped) {
                    val label = property.copy(value = property.value.substring(from, i)).text().trim()
                    if (label.isNotEmpty()) categories.add(label)
                    from = i + 1
                }
                escaped = !escaped && c == '\\'
            }
        }
        if (fields.putIfAbsent(property.name, property) != null &&
            property.name in singleValues) invalid = SkipReason.REPEATED_FIELD
        if (property.name in textFields && !property.readable()) invalid = SkipReason.TEXT_ENCODING
    }

    fun rejected(position: Int, reason: SkipReason): SkippedEntry {
        val start = this["DTSTART"] ?: this["RECURRENCE-ID"]
        val day = start?.value?.take(8)?.let {
            try { date(it) } catch (_: IllegalArgumentException) { null } catch (_: DateTimeException) { null }
        }
        val title = this["SUMMARY"]?.takeIf(Property::readable)?.text().orEmpty().preview()
        return SkippedEntry(position, title, day, reason)
    }

    fun parse(position: Int, zone: ZoneId, counts: CountLimits): ParsedEntry {
        val changes = linkedSetOf<SkipReason>()
        val id = this["RECURRENCE-ID"]
        val uid = this["UID"]?.takeIf(Property::readable)?.text()?.takeIf { it.isNotBlank() }
        val explicit = if (id == null) emptySet() else fields.keys.toMutableSet().apply {
            if (alarms.isNotEmpty()) add("VALARM")
        }
        val value = try { toEvent(zone, counts, changes) } catch (failure: Rejected) {
            return ParsedEntry(position, uid, id, explicit, null, rejected(position, failure.reason), changes, mutableSetOf())
        }
        val parsed = ParsedEntry(position, uid, id, explicit, value, null, changes, mutableSetOf())
        if (exclusions.isNotEmpty()) {
            val source = ZoneId.of(value.zoneId)
            var remaining = RepeatRule.MAX_COUNT
            dates@ for (field in exclusions) for (date in field.value.splitToSequence(',')) {
                if (remaining-- == 0) {
                    changes.add(SkipReason.EXCLUSION_LIMIT)
                    break@dates
                }
                val day = changes.optional { field.copy(value = date).excludedDay(source) }
                if (day != null) parsed.exclude(day)
            }
        }
        return parsed
    }

    private fun toEvent(zone: ZoneId, counts: CountLimits, changes: MutableSet<SkipReason>): Event {
        when (this["STATUS"]?.value?.uppercase()) {
            null, "TENTATIVE", "CONFIRMED" -> Unit
            "CANCELLED" -> throw Rejected(SkipReason.CANCELLED)
            else -> changes.add(SkipReason.STATUS)
        }
        invalid?.let { changes.add(it) }
        if (malformed) changes.add(SkipReason.MALFORMED)
        if (alarms.any { it.malformed }) changes.add(SkipReason.REMINDER)
        val property = this["DTSTART"] ?: this["RECURRENCE-ID"] ?: throw Rejected(SkipReason.MISSING_START)
        val start = parseField(SkipReason.START) { property.eventTime(zone, changes) }
        val end = this["DTEND"]
        val duration = this["DURATION"]
        val rule = this["RRULE"]
        val localEnd = changes.optional {
            parseField(if (duration != null) SkipReason.DURATION else SkipReason.END) {
                require(end == null || duration == null)
                val finish = when {
                    end != null -> end.eventTime(zone, changes).also { require(it.allDay == start.allDay) }.value
                    duration != null -> start.plus(duration.value, rule != null)
                    else -> return@parseField null
                }
                val local = finish.withZoneSameInstant(start.value.zone).toLocalDateTime()
                require(local > start.local && local.atZone(start.value.zone).isEqual(finish))
                require(local.year in 1..9999)
                if (rule != null) require(Duration.between(start.value, finish).seconds in 1..Int.MAX_VALUE.toLong())
                local
            }
        } ?: parseField(SkipReason.END) {
            // Start-only timed events use the smallest editable interval. If a supplied end
            // is unusable, the same fallback requires explicit approval in the review.
            val value = if (start.allDay) start.local.plusDays(1)
                else start.local.plusMinutes(1).atZone(start.value.zone).toLocalDateTime()
            require(value.year in 1..9999)
            value
        }
        // Keep every valid local alarm. Email and audio alarms remain outside this model.
        val reminders = alarms.filter { !it.malformed && it["ACTION"]?.value.equals("DISPLAY", true) }
            .mapNotNull { changes.optional { parseField(SkipReason.REMINDER) { it.reminder(start.allDay) } } }
            .distinct().sorted()
        if (reminders.size > MAX_REMINDERS) changes.add(SkipReason.REMINDER_LIMIT)
        fun text(key: String) = this[key]?.takeIf(Property::readable)?.text().orEmpty()
        val event = Event(
            calendarId = -1L, title = text("SUMMARY"),
            start = start.local, end = localEnd, allDay = start.allDay, zoneId = start.value.zone.id,
            location = text("LOCATION"), notes = text("DESCRIPTION"),
            color = color(), reminders = reminders.take(MAX_REMINDERS),
            url = this["URL"]?.value?.trim().orEmpty(), categories = categories.toList(),
        )
        if (this["RDATE"] != null) changes.add(SkipReason.EXTRA_DATES)
        if (this["EXRULE"] != null) {
            changes.add(SkipReason.EXCLUSION_RULE)
            return event
        }
        if (rule == null) return event
        if (this["RECURRENCE-ID"] != null) {
            changes.add(SkipReason.REPEAT)
            return event
        }
        return changes.optional {
            val recurring = parseField(SkipReason.REPEAT) { event.withRecurrence(rule.value, start.floating) }
            parseField(SkipReason.REPEAT_LIMIT) { counts.accept(recurring) }
            recurring
        } ?: event
    }

    private fun reminder(allDay: Boolean): Int {
        require(invalid == null)
        require(this["REPEAT"] == null && this["DURATION"] == null)
        val trigger = requireNotNull(this["TRIGGER"])
        require((trigger.params["RELATED"] ?: "START").equals("START", true))
        require((trigger.params["VALUE"] ?: "DURATION").equals("DURATION", true))
        require(!trigger.value.startsWith("-+"))
        val span = span(trigger.value.removePrefix("-"))
        val seconds = span.days * 86400L + span.seconds
        require(seconds % 60L == 0L && seconds / 60L <= Int.MAX_VALUE)
        val minutes = (seconds / 60L).toInt()
        // Positive triggers on a DATE denote a time after local midnight on the event day.
        if (trigger.value.startsWith('-')) return minutes
        require(minutes == 0 || (allDay && minutes < 1440))
        return -minutes
    }

    fun color(): Int? = this["X-LUNA-ARGB"]?.value?.takeIf { it.length == 8 }?.toUIntOrNull(16)?.toInt()
        ?: colorFields.firstNotNullOfOrNull { key -> this[key]?.value?.let(::parseColor) }
}

private val singleValues = setOf("VERSION", "CALSCALE", "METHOD", "UID", "STATUS", "DTSTART", "DTEND", "DURATION",
    "RRULE", "ACTION", "TRIGGER", "RECURRENCE-ID")
private val textFields = setOf("NAME", "X-WR-CALNAME", "SUMMARY", "LOCATION", "DESCRIPTION", "UID")
private val colorFields = listOf("COLOR", "X-APPLE-CALENDAR-COLOR", "X-WR-CALCOLOR", "X-WR-CALENDAR-COLOR",
    "X-APPLE-EVENT-COLOR", "X-EVENT-COLOR", "X-COLOR")

private data class Start(val value: ZonedDateTime, val allDay: Boolean, val floating: Boolean) {
    val local: LocalDateTime get() = value.toLocalDateTime()
}

private fun Property.eventTime(default: ZoneId, changes: MutableSet<SkipReason>): Start = try {
    time(default)
} catch (failure: Rejected) {
    if (failure.reason != SkipReason.TIME_ZONE) throw failure
    changes.add(SkipReason.TIME_ZONE)
    copy(params = params - "TZID").time(default)
}

private fun Property.time(default: ZoneId): Start {
    val zone = params["TZID"]
    val type = params["VALUE"]?.uppercase()
    val text = value.uppercase()
    if (text.length == 8) {
        require((type == null || type == "DATE") && zone == null)
        return Start(date(text).atStartOfDay(utc), allDay = true, floating = false)
    }
    require(type == null || type == "DATE-TIME")
    val universal = text.endsWith('Z')
    require(!universal || zone == null)
    val source = when {
        universal -> utc
        zone != null -> parseField(SkipReason.TIME_ZONE) { ZoneId.of(zone.removePrefix("/")) }
        else -> default
    }
    val local = LocalDateTime.parse(text.removeSuffix("Z"), dateTime)
    require(local.year > 0 && source.rules.getValidOffsets(local).isNotEmpty())
    return Start(local.atZone(source), allDay = false, floating = !universal && zone == null)
}

private fun date(text: String): LocalDate {
    require(text.length == 8)
    return LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE).also { require(it.year > 0) }
}

private data class Span(val days: Long, val seconds: Long)
// Some exporters combine weeks with days and time, for example P2W6DT12H.
private val durationPattern = Regex(
    """[+]?P(?:(\d{1,8})W)?(?:(\d{1,8})D)?(?:T(?:(\d{1,8})H)?(?:(\d{1,8})M)?(?:(\d{1,8})S)?)?"""
)

private fun span(text: String): Span {
    val match = requireNotNull(durationPattern.matchEntire(text.uppercase()))
    require(text.last().uppercaseChar() !in "PT")
    fun part(i: Int) = match.groups[i]?.value?.toLong() ?: 0L
    return Span(part(1) * 7 + part(2), part(3) * 3600 + part(4) * 60 + part(5))
}

private fun Start.plus(text: String, recurring: Boolean): ZonedDateTime {
    val duration = span(text)
    if (allDay) require(!text.contains('T', ignoreCase = true))
    // A recurring day-based duration can vary across DST, unlike Event's fixed elapsed duration.
    if (recurring && duration.days > 0) require(value.zone.rules.isFixedOffset)
    return value.plusDays(duration.days).plusSeconds(duration.seconds)
}

internal class CountLimits {
    private var remaining = 250_000

    fun accept(event: Event) {
        val count = event.repeatRule.count ?: return
        require(count <= remaining)
        remaining -= count
    }
}

private fun parseColor(value: String): Int? {
    val text = value.trim().lowercase()
    val digits = namedColors[text.replace("grey", "gray")] ?: text.removePrefix("#")
    if (digits.any { it.digitToIntOrNull(16) == null }) return null
    val rgb = when (digits.length) {
        3 -> digits.map { "$it$it" }.joinToString("")
        6, 8 -> digits.take(6) // Apple calendar colors use #RRGGBBAA.
        else -> return null
    }
    return rgb.toInt(16) or 0xff000000.toInt()
}

// RFC 7986 COLOR uses CSS3 names, including gray/grey aliases.
private val namedColors = """
    aliceblue:f0f8ff antiquewhite:faebd7 aqua:00ffff aquamarine:7fffd4 azure:f0ffff beige:f5f5dc
    bisque:ffe4c4 black:000000 blanchedalmond:ffebcd blue:0000ff blueviolet:8a2be2 brown:a52a2a
    burlywood:deb887 cadetblue:5f9ea0 chartreuse:7fff00 chocolate:d2691e coral:ff7f50 cornflowerblue:6495ed
    cornsilk:fff8dc crimson:dc143c cyan:00ffff darkblue:00008b darkcyan:008b8b darkgoldenrod:b8860b
    darkgray:a9a9a9 darkgreen:006400 darkkhaki:bdb76b darkmagenta:8b008b darkolivegreen:556b2f
    darkorange:ff8c00 darkorchid:9932cc darkred:8b0000 darksalmon:e9967a darkseagreen:8fbc8f
    darkslateblue:483d8b darkslategray:2f4f4f darkturquoise:00ced1 darkviolet:9400d3 deeppink:ff1493
    deepskyblue:00bfff dimgray:696969 dodgerblue:1e90ff firebrick:b22222 floralwhite:fffaf0
    forestgreen:228b22 fuchsia:ff00ff gainsboro:dcdcdc ghostwhite:f8f8ff gold:ffd700 goldenrod:daa520
    gray:808080 green:008000 greenyellow:adff2f honeydew:f0fff0 hotpink:ff69b4 indianred:cd5c5c
    indigo:4b0082 ivory:fffff0 khaki:f0e68c lavender:e6e6fa lavenderblush:fff0f5 lawngreen:7cfc00
    lemonchiffon:fffacd lightblue:add8e6 lightcoral:f08080 lightcyan:e0ffff lightgoldenrodyellow:fafad2
    lightgray:d3d3d3 lightgreen:90ee90 lightpink:ffb6c1 lightsalmon:ffa07a lightseagreen:20b2aa
    lightskyblue:87cefa lightslategray:778899 lightsteelblue:b0c4de lightyellow:ffffe0 lime:00ff00
    limegreen:32cd32 linen:faf0e6 magenta:ff00ff maroon:800000 mediumaquamarine:66cdaa mediumblue:0000cd
    mediumorchid:ba55d3 mediumpurple:9370db mediumseagreen:3cb371 mediumslateblue:7b68ee
    mediumspringgreen:00fa9a mediumturquoise:48d1cc mediumvioletred:c71585 midnightblue:191970
    mintcream:f5fffa mistyrose:ffe4e1 moccasin:ffe4b5 navajowhite:ffdead navy:000080 oldlace:fdf5e6
    olive:808000 olivedrab:6b8e23 orange:ffa500 orangered:ff4500 orchid:da70d6 palegoldenrod:eee8aa
    palegreen:98fb98 paleturquoise:afeeee palevioletred:db7093 papayawhip:ffefd5 peachpuff:ffdab9
    peru:cd853f pink:ffc0cb plum:dda0dd powderblue:b0e0e6 purple:800080 red:ff0000 rosybrown:bc8f8f
    royalblue:4169e1 saddlebrown:8b4513 salmon:fa8072 sandybrown:f4a460 seagreen:2e8b57 seashell:fff5ee
    sienna:a0522d silver:c0c0c0 skyblue:87ceeb slateblue:6a5acd slategray:708090 snow:fffafa
    springgreen:00ff7f steelblue:4682b4 tan:d2b48c teal:008080 thistle:d8bfd8 tomato:ff6347
    turquoise:40e0d0 violet:ee82ee wheat:f5deb3 white:ffffff whitesmoke:f5f5f5 yellow:ffff00 yellowgreen:9acd32
""".trim().split(Regex("\\s+")).associate { it.substringBefore(':') to it.substringAfter(':') }
