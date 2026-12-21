package com.lunacalendar.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.core.MAX_REMINDERS

// A shared lead is stored in both lists, so a draft always receives a single, concrete
// set of reminders. The calendar page shows each shared lead only once.
internal enum class ReminderGroup(val label: String) {
    ALL("All"), TIMED("Timed"), ALL_DAY("All-day");

    fun offsets(rule: CalendarRule): List<Int> = when (this) {
        ALL -> rule.timedReminders.filter { it in rule.allDayReminders }
        TIMED -> rule.timedReminders - rule.allDayReminders.toSet()
        ALL_DAY -> rule.allDayReminders - rule.timedReminders.toSet()
    }

    fun replace(rule: CalendarRule, times: List<Int>): CalendarRule {
        fun merge(first: List<Int>, second: List<Int>) = (first + second).distinct().sorted()
        return when (this) {
            ALL -> rule.copy(
                timedReminders = merge(TIMED.offsets(rule), times),
                allDayReminders = merge(ALL_DAY.offsets(rule), times),
            )
            TIMED -> rule.copy(timedReminders = merge(ALL.offsets(rule), times))
            ALL_DAY -> rule.copy(allDayReminders = merge(ALL.offsets(rule), times))
        }
    }

    fun issue(rule: CalendarRule, times: List<Int>): String? {
        if (this != ALL && times.intersect(ALL.offsets(rule).toSet()).isNotEmpty()) return "Already set for all events"
        val next = replace(rule, times)
        return when {
            next.timedReminders.size > MAX_REMINDERS -> "Timed notification limit reached"
            next.allDayReminders.size > MAX_REMINDERS -> "All-day notification limit reached"
            else -> null
        }
    }
}

internal data class DefaultEdit(val group: ReminderGroup, val minutes: Int?)

@Composable
internal fun DefaultNotifications(
    rule: CalendarRule, busy: Boolean, edit: (DefaultEdit) -> Unit, update: (CalendarRule) -> Unit,
) {
    Section("Default notifications") {
        for (group in ReminderGroup.entries) {
            val times = group.offsets(rule)
            val canAdd = !busy && when (group) {
                ReminderGroup.ALL -> maxOf(rule.timedReminders.size, rule.allDayReminders.size) < MAX_REMINDERS
                ReminderGroup.TIMED -> rule.timedReminders.size < MAX_REMINDERS
                ReminderGroup.ALL_DAY -> rule.allDayReminders.size < MAX_REMINDERS
            }
            if (group != ReminderGroup.ALL) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(canAdd, onClickLabel = "Add notification") { edit(DefaultEdit(group, null)) }
                .padding(start = 16.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(group.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Icon(Icons.Outlined.Add, "Add notification · ${group.label}", Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = if (canAdd) 1f else .38f))
            }
            if (times.isNotEmpty()) Box(Modifier.padding(start = 16.dp, end = 4.dp)) {
                ReminderRows(times, group == ReminderGroup.ALL_DAY, !busy,
                    onSelect = { edit(DefaultEdit(group, it)) },
                    onRemove = { update(group.replace(rule, times - it)) }, showAdd = false)
            }
        }
    }
}
