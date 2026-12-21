package com.lunacalendar.app.widget

import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.core.EventStorage
import java.time.LocalDate
import java.time.LocalDateTime

internal const val DEFAULT_AGENDA_DAYS = 14
internal const val AGENDA_MONTH = 31

internal enum class WidgetKind { MONTH, AGENDA }
internal enum class WidgetPrivacy(val label: String) {
    HIDDEN("Hidden"), INDICATORS("Indicators"), BUSY("Busy"), TITLES("Titles"), FULL("Full")
}

// null means all enabled calendars, empty means none. Personal vault events use ID zero.
internal data class WidgetConfig(
    val system: Set<Long>? = null,
    val privateCalendars: Set<Long>? = emptySet(),
    val encryptedCalendars: Set<Long>? = null,
    val privacy: WidgetPrivacy = WidgetPrivacy.HIDDEN,
    val revealMinutes: Int = 0,
    val agendaDays: Int = DEFAULT_AGENDA_DAYS,
    val wrapTitles: Boolean = false,
    // A prior selection of all local calendars must never publish account data.
    val accountCalendars: Set<Long> = emptySet(),
    val holidayCalendars: Set<String>? = null,
    // Null follows the app, even when its marker preferences change later.
    val eventMarkers: EventMarkers? = null,
)

internal data class WidgetEntry(
    val start: LocalDateTime,
    val end: LocalDateTime,
    val allDay: Boolean,
    val title: String,
    val location: String = "",
    val color: Int? = null,
    // Built-in holidays have no stored event. Their links open the day.
    val storage: EventStorage? = EventStorage.ENCRYPTED,
    val eventId: Long? = null,
    val token: String? = null,
) {
    val encrypted get() = storage == EventStorage.ENCRYPTED
    val holiday get() = storage == null
    init {
        when {
            holiday -> require(allDay && eventId == null && token == null)
            encrypted -> require(eventId == null)
            else -> require(eventId != null && token == null)
        }
    }
    val indicator get() = encrypted && token == null
    val firstDay: LocalDate get() = start.toLocalDate()
    val lastDay: LocalDate get() = maxOf(firstDay, end.minusNanos(1).toLocalDate())
}

internal data class WidgetPage(
    val id: Int,
    val kind: WidgetKind,
    val config: WidgetConfig,
    val preferences: Preferences,
    val today: LocalDate,
    val date: LocalDate,
    val days: Map<LocalDate, List<WidgetEntry>>,
    val revealed: Boolean = false,
    val needsUnlock: Boolean = false,
    val needsAccess: Boolean = false,
    val vaultExists: Boolean = false,
    val agendaPage: Int = 0,
) {
    val agenda by lazy { agendaSlice() }
}
