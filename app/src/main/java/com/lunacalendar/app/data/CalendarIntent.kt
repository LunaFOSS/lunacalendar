package com.lunacalendar.app.data

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import com.lunacalendar.core.Event
import com.lunacalendar.core.newEvent
import java.time.*

internal const val OPEN_HOLIDAY = "com.lunacalendar.app.OPEN_HOLIDAY"
internal const val OPEN_PRIVATE = "com.lunacalendar.app.OPEN_PRIVATE"
internal const val OPEN_ENCRYPTED = "com.lunacalendar.app.OPEN_ENCRYPTED"

internal sealed interface CalendarRequest {
    data object Unlock : CalendarRequest
    data class Date(val date: LocalDate) : CalendarRequest
    data class Open(val id: Long, val begin: Long? = null, val isPrivate: Boolean = false) : CalendarRequest
    data class Insert(val draft: Event) : CalendarRequest
    data class Import(val uri: Uri, val checkProviderType: Boolean = false) : CalendarRequest
}

internal fun isCalendarType(type: String?): Boolean = when (type?.substringBefore(';')?.trim()?.lowercase()) {
    "text/calendar", "text/ics", "text/x-vcalendar", "application/ics", "application/icalendar", "application/x-ics" -> true
    else -> false
}

internal fun parseCalendarRequest(intent: Intent, zone: ZoneId = ZoneId.systemDefault()): CalendarRequest? {
    try {
        val action = intent.action
        if (action == OPEN_ENCRYPTED) return CalendarRequest.Unlock
        val data = intent.data
        if (action == OPEN_HOLIDAY) {
            // A holiday stays on the same date even if the device zone changed since posting.
            if (data?.scheme != "lunacalendar" || data.authority != "holiday") return null
            val day = LocalDate.parse(data.pathSegments.singleOrNull() ?: return null)
            return day.takeIf { it.year in 1900..2100 }?.let(CalendarRequest::Date)
        }
        if (action == OPEN_PRIVATE) {
            if (data?.scheme != "lunacalendar" || data.authority != "private-event") return null
            val id = data.pathSegments.singleOrNull()?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val begin = intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, Long.MIN_VALUE)
            return CalendarRequest.Open(id, begin.takeUnless { it == Long.MIN_VALUE }, isPrivate = true)
        }
        if (data != null && data.scheme != ContentResolver.SCHEME_CONTENT) return null
        if (data != null && data.authority != CalendarContract.AUTHORITY) {
            if (action != Intent.ACTION_VIEW || data.authority.isNullOrBlank()) return null
            if (isCalendarType(intent.type) || data.lastPathSegment?.endsWith(".ics", ignoreCase = true) == true) {
                return CalendarRequest.Import(data)
            }
            // Android can resolve the type through a document provider without
            // copying it into the intent. Verify opaque document IDs off the UI thread.
            return if (intent.type == null) CalendarRequest.Import(data, checkProviderType = true) else null
        }
        val path = data?.pathSegments.orEmpty()
        if (action == Intent.ACTION_VIEW || action == Intent.ACTION_EDIT) {
            val id = path.getOrNull(1)?.toLongOrNull() ?: return null
            return when (path.firstOrNull()) {
                "time" -> Instant.ofEpochMilli(id).atZone(zone).toLocalDate().takeIf { it.year in 1900..2100 }
                    ?.let(CalendarRequest::Date)
                "events" -> id.takeIf { it > 0 }?.let {
                    val begin = intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, Long.MIN_VALUE)
                    CalendarRequest.Open(it, begin.takeUnless { value -> value == Long.MIN_VALUE })
                }
                else -> null
            }
        }
        if (action != Intent.ACTION_INSERT && action != Intent.ACTION_INSERT_OR_EDIT) return null
        if (data != null && path != listOf("events")) return null
        val allDay = intent.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false)
        val source = if (allDay) ZoneOffset.UTC else zone
        fun time(name: String): LocalDateTime? {
            if (!intent.hasExtra(name)) return null
            val value = LocalDateTime.ofInstant(Instant.ofEpochMilli(intent.getLongExtra(name, 0)), source)
            if (value.year !in 1900..2100) return null
            return if (allDay) value.toLocalDate().atStartOfDay() else value
        }
        val now = LocalDateTime.now(zone)
        val start = time(CalendarContract.EXTRA_EVENT_BEGIN_TIME)
            ?: if (allDay) now.toLocalDate().atStartOfDay() else newEvent(now.toLocalDate(), now, -1L).start
        val end = time(CalendarContract.EXTRA_EVENT_END_TIME)?.takeIf { it > start }
            ?: if (allDay) start.plusDays(1) else start.plusHours(1)
        return CalendarRequest.Insert(Event(
            calendarId = -1, title = intent.getStringExtra(Events.TITLE).orEmpty(),
            start = start, end = end, allDay = allDay, zoneId = zone.id,
            notes = intent.getStringExtra(Events.DESCRIPTION).orEmpty(),
            location = intent.getStringExtra(Events.EVENT_LOCATION).orEmpty(),
        ))
    } catch (_: RuntimeException) {
        return null
    }
}
