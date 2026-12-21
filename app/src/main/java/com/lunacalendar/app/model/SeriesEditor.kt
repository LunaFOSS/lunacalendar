package com.lunacalendar.app.model

import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.atSeriesDate
import com.lunacalendar.core.displayDate
import com.lunacalendar.core.occurrences
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

// Incoming intents and old reminders can point to removed or moved occurrences.
// Compare the exact start to avoid selecting a different overlapping instance.
private fun Event.occurrenceAt(begin: Long): Event? {
    val zone = if (allDay) ZoneOffset.UTC else ZoneId.of(zoneId)
    val instant = Instant.ofEpochMilli(begin)
    val day = instant.atZone(zone).toLocalDate()
    if (day.year !in 1..9999 || day < firstDay) return null
    return occurrences(DateWindow(day, day.plusDays(1)), zone).firstOrNull {
        it.start.atZone(zone).toInstant() == instant
    }
}

// Calendar cells are in the viewer's zone. Always resolve the selected instance back
// to the series zone before editing it. Widget links carry just the displayed day.
internal fun Event.editorFor(instance: Event? = null, widgetDay: LocalDate? = null, begin: Long? = null): Editor {
    if (!editable || repeat == Repeat.NONE || repeat == Repeat.CUSTOM) return Editor(this)
    val zone = ZoneId.of(zoneId)
    val selected = instance ?: begin?.let { occurrenceAt(it) } ?: widgetDay?.let { day ->
        occurrences(DateWindow(day, day.plusDays(1)), ZoneId.systemDefault()).firstOrNull()
    }
    val date = selected?.displayDate(zone) ?: if (firstDay !in excludedDates) firstDay else {
        occurrences(DateWindow(firstDay, LocalDate.of(10000, 1, 1)), zone).firstOrNull()?.firstDay
            ?: return Editor(copy(editable = false))
    }
    return Editor(atSeriesDate(date), series = this)
}
