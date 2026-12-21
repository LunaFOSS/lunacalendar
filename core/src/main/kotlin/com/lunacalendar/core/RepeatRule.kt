package com.lunacalendar.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlinx.serialization.Serializable

// The first event anchors every rule. Zero means the start weekday (weekly) or day of month (monthly).
@Serializable
data class RepeatRule(
    val interval: Int = 1,
    val weekdays: Int = 0,
    val weekStart: Int = 1,
    val monthOrdinal: Int = 0,
    val count: Int? = null,
) {
    init {
        require(interval in 1..MAX_INTERVAL && weekdays in 0..127 && weekStart in 1..7)
        require(monthOrdinal in -1..5 && (count == null || count in 1..MAX_COUNT))
    }

    companion object {
        const val MAX_INTERVAL = 999
        const val MAX_COUNT = 10_000
    }
}

val DayOfWeek.dayBit: Int get() = 1 shl ordinal

fun Event.validRepeat(): Boolean {
    if (repeat == Repeat.NONE) return repeatUntil == null && repeatRule == RepeatRule() && excludedDates.isEmpty()
    if (repeat == Repeat.CUSTOM) return false
    if (excludedDates.size > RepeatRule.MAX_COUNT || excludedDates.any { it.year !in 1..9999 } ||
        excludedDates.toSet().size != excludedDates.size) return false
    if (repeatUntil != null && (repeatUntil < firstDay || repeatRule.count != null)) return false
    if (repeat != Repeat.WEEKLY && (repeatRule.weekdays != 0 || repeatRule.weekStart != 1)) return false
    if (repeatRule.weekdays != 0 && repeatRule.weekdays and firstDay.dayOfWeek.dayBit == 0) return false
    if (repeatRule.monthOrdinal != 0) {
        val ordinal = TemporalAdjusters.dayOfWeekInMonth(repeatRule.monthOrdinal, firstDay.dayOfWeek)
        if (repeat != Repeat.MONTHLY || firstDay.with(ordinal) != firstDay) return false
    }
    return true
}

private val dayCodes = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")
private val ordinalDay = Regex("(-1|[1-5])(MO|TU|WE|TH|FR|SA|SU)")
private val timeFormat = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)

/** Only accepts rules the editor can represent completely. Callers retain unsupported masters as read-only. */
fun Event.withRecurrence(text: String, floating: Boolean = false): Event {
    require(text.length in 1..512)
    val fields = mutableMapOf<String, String>()
    for (part in text.uppercase().split(';')) {
        require('=' in part && fields.put(part.substringBefore('='), part.substringAfter('=')) == null)
    }
    val frequency = Repeat.valueOf(requireNotNull(fields.remove("FREQ")))
    require(frequency != Repeat.CUSTOM && frequency != Repeat.NONE)
    val interval = fields.remove("INTERVAL")?.toInt() ?: 1
    val first = fields.remove("WKST")?.let { DayOfWeek.of(dayCodes.indexOf(it) + 1) } ?: DayOfWeek.MONDAY
    var days = 0
    var ordinal = 0
    if (frequency == Repeat.WEEKLY) {
        fields.remove("BYDAY")?.split(',')?.forEach {
            val bit = DayOfWeek.of(dayCodes.indexOf(it) + 1).dayBit
            require(days and bit == 0)
            days = days or bit
        }
    } else if (frequency == Repeat.MONTHLY && "BYDAY" in fields) {
        val match = requireNotNull(ordinalDay.matchEntire(requireNotNull(fields.remove("BYDAY"))))
        require(match.groupValues[2] == dayCodes[firstDay.dayOfWeek.ordinal])
        ordinal = match.groupValues[1].toInt()
    } else if (frequency == Repeat.MONTHLY || (frequency == Repeat.YEARLY && "BYMONTH" in fields)) {
        if (frequency == Repeat.YEARLY) require(fields.remove("BYMONTH")?.toInt() == firstDay.monthValue)
        fields.remove("BYMONTHDAY")?.let { require(it.toInt() == firstDay.dayOfMonth) }
    }
    val count = fields.remove("COUNT")?.toInt()
    val limit = fields.remove("UNTIL")
    require(fields.isEmpty() && (limit == null || count == null))
    val until = when {
        limit == null -> null
        allDay -> {
            require(limit.length == 8)
            LocalDate.parse(limit, DateTimeFormatter.BASIC_ISO_DATE)
        }
        else -> {
            require(limit.endsWith('Z') != floating)
            val zone = ZoneId.of(zoneId)
            val time = LocalDateTime.parse(limit.removeSuffix("Z"), timeFormat)
                .atZone(if (floating) zone else ZoneOffset.UTC)
            val day = time.withZoneSameInstant(zone).toLocalDate()
            // UNTIL is inclusive. Exclude the final day if its occurrence starts after that instant.
            if (day.atTime(start.toLocalTime()).atZone(zone).isAfter(time)) day.minusDays(1) else day
        }
    }
    val weekStart = if (frequency == Repeat.WEEKLY) first.value else 1
    val rule = RepeatRule(interval, days, weekStart, ordinal, count)
    return copy(repeat = frequency, repeatRule = rule, repeatUntil = until).also { require(it.validRepeat()) }
}

fun Event.recurrenceText(): String = buildString {
    require(repeat != Repeat.NONE && validRepeat())
    append("FREQ=").append(repeat.name)
    if (repeatRule.interval > 1) append(";INTERVAL=").append(repeatRule.interval)
    if (repeat == Repeat.WEEKLY) {
        if (repeatRule.weekdays != 0) {
            val days = DayOfWeek.entries.filter { repeatRule.weekdays and it.dayBit != 0 }
            append(";BYDAY=").append(days.joinToString(",") { dayCodes[it.ordinal] })
        }
        if (repeatRule.weekStart != 1 || repeatRule.interval > 1) {
            append(";WKST=").append(dayCodes[repeatRule.weekStart - 1])
        }
    }
    if (repeatRule.monthOrdinal != 0) {
        append(";BYDAY=").append(repeatRule.monthOrdinal).append(dayCodes[firstDay.dayOfWeek.ordinal])
    }
    repeatRule.count?.let { append(";COUNT=").append(it) }
    repeatUntil?.let { day ->
        append(";UNTIL=")
        if (allDay) append(day.format(DateTimeFormatter.BASIC_ISO_DATE))
        else {
            val end = day.plusDays(1).atStartOfDay(ZoneId.of(zoneId)).minusSeconds(1)
            append(end.withZoneSameInstant(ZoneOffset.UTC).format(timeFormat)).append('Z')
        }
    }
}
