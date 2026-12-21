package com.lunacalendar.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.RepeatRule
import com.lunacalendar.core.dayBit
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private val periods = listOf(Repeat.DAILY, Repeat.WEEKLY, Repeat.MONTHLY, Repeat.YEARLY)
private val ordinals = listOf("Day", "First", "Second", "Third", "Fourth", "Fifth")
private enum class Ending(val label: String) { NEVER("Never"), DATE("On date"), COUNT("After") }

private fun DayOfWeek.name(style: TextStyle) = getDisplayName(style, Locale.getDefault())
private fun Repeat.unit(n: Int?) = when (this) {
    Repeat.DAILY -> "day"
    Repeat.WEEKLY -> "week"
    Repeat.MONTHLY -> "month"
    Repeat.YEARLY -> "year"
    else -> error("Invalid frequency")
} + if (n == 1) "" else "s"

private fun LocalDate.monthPattern(ordinal: Int): String {
    if (ordinal == 0) return "Day $dayOfMonth"
    val prefix = if (ordinal == -1) "Last" else ordinals[ordinal]
    return prefix + " " + dayOfWeek.name(TextStyle.FULL)
}

internal fun Event.repeatLabel(): String {
    if (repeat == Repeat.NONE || repeat == Repeat.CUSTOM) return repeat.label()
    val n = repeatRule.interval
    val frequency = if (n == 1) repeat.label() else "Every $n " + repeat.unit(n)
    val pattern = when {
        repeatRule.weekdays != 0 -> DayOfWeek.entries.filter { it.dayBit and repeatRule.weekdays != 0 }
            .joinToString(", ") { it.name(TextStyle.SHORT) }
        repeatRule.monthOrdinal != 0 -> firstDay.monthPattern(repeatRule.monthOrdinal)
        else -> return frequency
    }
    return "$frequency · $pattern"
}

// Both the provider and the local scheduler need DTSTART to be the first matching occurrence.
internal fun LocalDate.firstMatchingDay(rule: RepeatRule): LocalDate {
    if (rule.weekdays != 0) return (0L..6).map(::plusDays).first { rule.weekdays and it.dayOfWeek.dayBit != 0 }
    if (rule.monthOrdinal == 0) return this
    val nth = TemporalAdjusters.dayOfWeekInMonth(rule.monthOrdinal, dayOfWeek)
    var month = withDayOfMonth(1)
    while (true) {
        val date = month.with(nth)
        if (date.month == month.month && date >= this) return date
        month = month.plusMonths(1)
    }
}

@Composable
internal fun CustomRepeat(event: Event, dismiss: () -> Unit, apply: (Event) -> Unit) {
    val rule = event.repeatRule
    var frequency by remember { mutableStateOf(event.repeat.takeIf { it in periods } ?: Repeat.WEEKLY) }
    var interval by remember { mutableStateOf(rule.interval.toString()) }
    var weekdays by remember { mutableIntStateOf(if (rule.weekdays == 0) event.firstDay.dayOfWeek.dayBit else rule.weekdays) }
    var ordinal by remember { mutableIntStateOf(rule.monthOrdinal) }
    var ending by remember { mutableStateOf(when {
        rule.count != null -> Ending.COUNT
        event.repeatUntil != null -> Ending.DATE
        else -> Ending.NEVER
    }) }
    var count by remember { mutableStateOf((rule.count ?: 10).toString()) }
    var until by remember { mutableStateOf(event.repeatUntil ?: event.firstDay.plusMonths(1)) }
    val n = interval.toIntOrNull()
    val times = count.toIntOrNull()
    val weekly = frequency == Repeat.WEEKLY
    val valid = n != null && n in 1..RepeatRule.MAX_INTERVAL && (!weekly || weekdays != 0) &&
        (ending != Ending.COUNT || times != null && times in 1..RepeatRule.MAX_COUNT)
    val candidate = if (valid) {
        val next = RepeatRule(
            interval = requireNotNull(n), weekdays = if (weekly) weekdays else 0,
            weekStart = if (weekly) rule.weekStart else 1,
            monthOrdinal = if (frequency == Repeat.MONTHLY) ordinal else 0,
            count = times.takeIf { ending == Ending.COUNT },
        )
        val day = event.firstDay.firstMatchingDay(next)
        event.moveStart(day.atTime(event.start.toLocalTime())).copy(repeat = frequency, repeatRule = next,
            repeatUntil = until.takeIf { ending == Ending.DATE })
    } else null
    val issue = candidate?.scheduleIssue()
    AlertDialog(onDismissRequest = dismiss, title = { Text("Custom repeat") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    NumberField("Every", interval, RepeatRule.MAX_INTERVAL, Modifier.weight(1f)) { interval = it }
                    Options(frequency, periods, { it.unit(n) }, Modifier.weight(1f)) { frequency = it }
                }
                if (weekly) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (day in DayOfWeek.entries) {
                            FilterChip(selected = weekdays and day.dayBit != 0, onClick = { weekdays = weekdays xor day.dayBit },
                                label = { Text(day.name(TextStyle.SHORT)) })
                        }
                    }
                }
                if (frequency == Repeat.MONTHLY) {
                    Options(ordinal, listOf(0, 1, 2, 3, 4, 5, -1), event.firstDay::monthPattern) { ordinal = it }
                }
                if (candidate != null && candidate.firstDay != event.firstDay) {
                    Text("Starts " + candidate.firstDay.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)))
                }
                HorizontalDivider()
                Text("Ends", style = MaterialTheme.typography.titleSmall)
                InlineChoices(Ending.entries, ending, { it.label }) { ending = it }
                when (ending) {
                    Ending.NEVER -> Unit
                    Ending.DATE -> ScheduleDate("Until", until, true, onDate = { until = it }) {}
                    Ending.COUNT -> NumberField("Occurrences", count, RepeatRule.MAX_COUNT) { count = it }
                }
                if (issue != null) Text(issue, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton({ candidate?.let(apply) }, enabled = candidate != null && issue == null) { Text("Apply") }
        },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } })
}
