package com.lunacalendar.app.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.lunacalendar.core.*

internal sealed interface CalendarDocument {
    data class Calendar(val data: ImportedCalendar) : CalendarDocument
    data object Encrypted : CalendarDocument
    data class Plain(val backup: CalendarBackup) : CalendarDocument
}

internal fun ContentResolver.readCalendarDocument(uri: Uri): CalendarDocument {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val calendar = checkNotNull(openInputStream(uri)).buffered().use {
        it.mark(8)
        if (isCalendarBackup(it)) return CalendarDocument.Encrypted
        it.reset()
        if (isPlainCalendarBackup(it)) {
            it.reset()
            return CalendarDocument.Plain(readPlainCalendarBackup(it))
        }
        it.reset()
        readICalendar(it)
    }
    val name = calendar.name ?: runCatching {
        query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { rows ->
            if (rows.moveToFirst()) rows.getString(0)?.substringBeforeLast('.') else null
        }
    }.getOrNull()
    val label = name?.filterNot { it.isISOControl() }?.trim()?.take(120).orEmpty()
    return CalendarDocument.Calendar(calendar.copy(name = label.ifBlank { "Imported calendar" }))
}
