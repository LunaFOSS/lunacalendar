package com.lunacalendar.app.model

import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.core.*
import com.lunacalendar.core.vault.VaultCalendar
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.WeekFields
import java.util.Locale

enum class MonthAgenda(val label: String) {
    DAY("Selected day"), WEEK("Rest of week"), MONTH("Rest of month")
}
enum class ThemeMode { SYSTEM, LIGHT, DARK, CUSTOM }
enum class Accent { SYSTEM, TEAL, INDIGO, VIOLET, ROSE, AMBER, GRAPHITE }

// Unset colors follow the background and the regular accent selection.
data class CustomTheme(
    val background: Int = 0xff26292e.toInt(),
    val cards: Int? = null,
    val accent: Int? = null,
    val text: Int? = null,
) {
    init { require(listOfNotNull(background, cards, accent, text).all { it ushr 24 == 255 }) }
}

enum class CalendarView(val label: String) { MONTH("Month"), FULL_MONTH("Full month"), WEEK("Week"), DAY("Day"), AGENDA("Agenda") }
enum class Prompt { CREATE, UNLOCK, CHANGE, SAVE_CREDENTIAL, PERMISSION, DATE }

data class Preferences(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val interfaceSize: Int = 100,
    val accent: Accent = Accent.SYSTEM,
    val weekNumbers: Boolean = false,
    val monthAgenda: MonthAgenda = MonthAgenda.DAY,
    val wrapMonthTitles: Boolean = true,
    val eventMarkers: EventMarkers = EventMarkers(),
    val showAccountCalendars: Boolean = true,
    val holidays: List<HolidayCalendar> = emptyList(),
    val customTheme: CustomTheme = CustomTheme(),
    val blockScreenshots: Boolean = false,
    val firstDay: DayOfWeek = WeekFields.of(Locale.getDefault()).firstDayOfWeek,
    val view: CalendarView = CalendarView.MONTH,
    val hiddenCalendars: Set<Long> = emptySet(),
    val calendarRules: Map<Long, CalendarRule> = emptyMap(),
    val extraReminders: Map<String, List<Int>> = emptyMap(),
)
data class Editor(
    val original: Event, val draft: Event = original, val busy: Boolean = false, val error: String? = null,
    val series: Event? = null,
    val isAccount: Boolean = false,
)

data class CalendarState(
    val today: LocalDate = LocalDate.now(),
    val date: LocalDate = today,
    val preferences: Preferences = Preferences(),
    // Account calendars are display sources only. Keep them out of writable
    // destinations, backups, and schedules, even for "All system calendars".
    val calendars: List<DeviceCalendar> = emptyList(),
    val accountCalendars: List<DeviceCalendar> = emptyList(),
    val accountsUnavailable: Boolean = false,
    val holidayCountries: Set<String> = emptySet(),
    val privateCalendars: List<DeviceCalendar> = emptyList(),
    val encryptedCalendars: List<VaultCalendar> = emptyList(),
    val encryptedCategoryCounts: Map<Long, Map<String, Int>> = emptyMap(),
    val calendarAccess: Boolean = false,
    val vaultExists: Boolean = false,
    val deviceSecure: Boolean = false,
    val passwordSaved: Boolean = false,
    val credentialRequest: Long? = null,
    val unlocked: Boolean = false,
    val schedule: Map<LocalDate, List<Event>> = emptyMap(),
    val filters: CalendarFilters = CalendarFilters(),
    val query: String? = null,
    val settings: Boolean = false,
    val transfer: Transfer? = null,
    val exportOptions: ExportOptions = ExportOptions(),
    val importing: ImportedCalendar? = null,
    val importOptions: CalendarImportOptions? = null,
    val requestImportNotifications: Boolean = false,
    val calendarBusy: Boolean = false,
    val prompt: Prompt? = null,
    val editor: Editor? = null,
    val storageChange: StorageChange? = null,
    val mergeSelection: MergeSelection? = null,
    val working: Boolean = false,
    val loading: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    // Paging changes the agenda's date without selecting that day in every month.
    val monthSelection: LocalDate = date,
) {
    val monthView get() = preferences.view == CalendarView.MONTH || preferences.view == CalendarView.FULL_MONTH
    val selectedDay get() = date.takeIf { !monthView || it == monthSelection || it == today }
    val visibleToday get() = today.takeIf { !monthView || YearMonth.from(it) == YearMonth.from(date) }

    // The grid still loads full weeks. The list below it starts at the selected date.
    val agendaWindow: DateWindow get() {
        if (query != null || preferences.view != CalendarView.MONTH) return window
        return DateWindow(date, when (preferences.monthAgenda) {
            MonthAgenda.DAY -> date.plusDays(1)
            MonthAgenda.WEEK -> date.weekStart(preferences.firstDay).plusWeeks(1)
            MonthAgenda.MONTH -> date.withDayOfMonth(1).plusMonths(1)
        })
    }

    val window: DateWindow get() {
        if (query != null) return DateWindow(date.withDayOfYear(1), date.withDayOfYear(1).plusYears(1))
        return when (preferences.view) {
            CalendarView.MONTH, CalendarView.FULL_MONTH -> date.monthGrid(preferences.firstDay)
            CalendarView.WEEK -> date.weekStart(preferences.firstDay).let { DateWindow(it, it.plusDays(7)) }
            CalendarView.DAY -> DateWindow(date, date.plusDays(1))
            CalendarView.AGENDA -> DateWindow(date, date.plusDays(30))
        }
    }

    val displayCalendars: List<DeviceCalendar> get() =
        if (calendarAccess && preferences.showAccountCalendars && accountCalendars.isNotEmpty())
            calendars + accountCalendars else calendars

    val systemTarget: Long get() = calendars.firstOrNull { it.writable && it.id !in preferences.hiddenCalendars }?.id
        ?: calendars.firstOrNull { it.writable }?.id ?: -1L
}

fun CalendarState.steppedDate(delta: Long): LocalDate =
    if (query != null) date.plusYears(delta) else when (preferences.view) {
        CalendarView.MONTH, CalendarView.FULL_MONTH -> {
            val next = date.plusMonths(delta)
            // Restore the actual selection when returning through a shorter month.
            if (delta != 0L && YearMonth.from(next) == YearMonth.from(monthSelection)) monthSelection else next
        }
        CalendarView.WEEK -> date.plusWeeks(delta)
        CalendarView.DAY -> date.plusDays(delta)
        CalendarView.AGENDA -> date.plusDays(delta * 30)
    }

// Load both neighbors with the current page, so dragging never needs to wait for a provider query.
val CalendarState.loadedWindow: DateWindow get() {
    if (query != null) return window
    return DateWindow(copy(date = steppedDate(-1)).window.from, copy(date = steppedDate(1)).window.until)
}

val Event.reminderKey get() = "$calendarId:$id"

fun Preferences.includes(event: Event): Boolean =
    event.encrypted || event.inCategories(calendarRules[event.calendarId]?.hiddenCategories.orEmpty())

fun Preferences.withRule(id: Long, rule: CalendarRule): Preferences =
    copy(calendarRules = if (rule == CalendarRule()) calendarRules - id else calendarRules + (id to rule))

fun Preferences.withoutCalendar(id: Long) = copy(
    calendarRules = calendarRules - id,
    hiddenCalendars = hiddenCalendars - id,
    extraReminders = extraReminders.filterKeys { !it.startsWith("$id:") },
)
