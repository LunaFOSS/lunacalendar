package com.lunacalendar.app.widget

import android.app.PendingIntent
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.lunacalendar.app.R
import com.lunacalendar.app.model.MarkerKind
import com.lunacalendar.app.model.MarkerStyle
import com.lunacalendar.app.model.dotKind
import com.lunacalendar.app.model.visibleDots
import com.lunacalendar.app.ui.dateSymbol
import com.lunacalendar.app.ui.label
import com.lunacalendar.app.ui.lunaColors
import com.lunacalendar.app.ui.markerInk
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.monthGrid
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import kotlin.math.roundToInt

internal fun widgetViews(context: Context, page: WidgetPage, width: Int, height: Int,
    legacy: LegacyAgenda? = null): RemoteViews = WidgetLayout(context, page, width, height).render(legacy)

private const val HEADER = 54 // Header plus the widget's top and bottom insets, in dp.
private const val FOOTER = 34
private const val LABEL = 26
private const val EVENT = 46

private val WidgetEntry.markerKind: MarkerKind get() = when (storage) {
    EventStorage.SYSTEM -> MarkerKind.SYSTEM
    EventStorage.PRIVATE -> MarkerKind.PRIVATE
    EventStorage.ENCRYPTED -> MarkerKind.ENCRYPTED
    null -> MarkerKind.HOLIDAY
}

private class WidgetLayout(
    private val context: Context, private val page: WidgetPage, private val width: Int, private val height: Int,
) {
    private val actions = WidgetActions(context, page.id)
    private val preferences = page.preferences
    private val configuration = context.resources.configuration
    private val locale = configuration.locales[0]
    private val colors = lunaColors(context, preferences,
        configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
    private val primary = colors.primary.toArgb()
    private val text = colors.onSurface.toArgb()
    private val secondary = colors.onSurfaceVariant.toArgb()
    private val month = page.kind == WidgetKind.MONTH
    private val dots = intArrayOf(R.id.widget_dot_1, R.id.widget_dot_2, R.id.widget_dot_3, R.id.widget_dot_4)
    private val markers = page.config.eventMarkers ?: preferences.eventMarkers
    private val clock = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", locale)
    private val shortDate = DateTimeFormatter.ofPattern("MMM d", locale)
    private val dateLabel = DateTimeFormatter.ofPattern(if (width >= 300) "EEEE, MMM d" else "EEE, MMM d", locale)
    private val fullDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)

    private fun layout(resource: Int) = RemoteViews(context.packageName, resource)
    private fun RemoteViews.show(id: Int, yes: Boolean) = setViewVisibility(id, if (yes) View.VISIBLE else View.GONE)
    private fun RemoteViews.tint(id: Int, color: Int) = setInt(id, "setColorFilter", color)
    private fun RemoteViews.image(id: Int, drawable: Int, color: Int) {
        setImageViewResource(id, drawable)
        tint(id, color)
    }
    private fun WidgetEntry.markerColor(): Int =
        Color(color ?: primary).markerInk(colors.surface, colors.onSurface).toArgb()

    private fun RemoteViews.label(id: Int, title: String, color: Int) {
        setTextViewText(id, title)
        setTextColor(id, color)
    }

    fun render(legacy: LegacyAgenda?) = layout(R.layout.widget_calendar).apply {
        tint(R.id.widget_surface, colors.surface.toArgb())
        setOnClickPendingIntent(android.R.id.background, actions.open(page.date))
        header()
        // Full updates can be reapplied to the host's previous view tree. Remove all old rows,
        // including any temporary details, before adding the new ones.
        removeAllViews(R.id.widget_grid)
        removeAllViews(R.id.widget_weekdays)
        removeAllViews(R.id.widget_list)
        show(R.id.widget_weekdays, month)
        show(R.id.widget_grid, month)
        setInt(R.id.widget_divider, "setBackgroundColor", colors.outlineVariant.toArgb())
        if (month) {
            val weeks = grid()
            val room = minOf(height - HEADER - 1 - 20 - weeks * 36, height * 2 / 5)
            val list = monthEvents(room)
            show(R.id.widget_divider, list.isNotEmpty())
            list.forEach { addView(R.id.widget_list, it) }
        } else {
            agenda(legacy)
        }
    }

    private fun RemoteViews.header() {
        val away = page.date != page.today
        val reveal = page.vaultExists && page.config.revealMinutes > 0 && page.config.encryptedCalendars?.isEmpty() != true
        val lock = page.revealed || reveal || page.needsUnlock
        val arrows = width >= 192 || !lock
        val buttonSize = if (Build.VERSION.SDK_INT >= 31 && width >= 330) 40 else 34
        val add = width >= buttonSize * (if (lock) 5 else 4) + 112
        val today = away && width >= buttonSize * (if (lock) 6 else 5) + 112
        fun button(id: Int, description: String, action: PendingIntent, color: Int = text) {
            if (Build.VERSION.SDK_INT >= 31) setViewLayoutWidth(id, buttonSize.toFloat(), TypedValue.COMPLEX_UNIT_DIP)
            tint(id, color)
            setContentDescription(id, description)
            setOnClickPendingIntent(id, action)
        }
        val unit = if (month) "month" else "day"
        show(R.id.widget_previous, arrows)
        show(R.id.widget_next, arrows)
        if (arrows) {
            button(R.id.widget_previous, "Previous $unit", actions.previous())
            button(R.id.widget_next, "Next $unit", actions.next())
        }
        button(R.id.widget_configure, "Widget settings", actions.configure())
        show(R.id.widget_add, add)
        if (add) button(R.id.widget_add, "New event", actions.add(page.date), primary)
        show(R.id.widget_today, today)
        if (today) button(R.id.widget_today, "Today", actions.today(), primary)
        show(R.id.widget_private, lock)
        if (lock) {
            setImageViewResource(R.id.widget_private, if (page.revealed) R.drawable.widget_unlocked else R.drawable.widget_lock)
            when {
                page.revealed -> button(R.id.widget_private, "Hide encrypted details", actions.hide(), primary)
                reveal -> button(R.id.widget_private, "Reveal encrypted events", actions.reveal(), primary)
                else -> button(R.id.widget_private, "Unlock to refresh", actions.unlock(), primary)
            }
        }
        val count = (if (arrows) 3 else 1) + listOf(lock, today, add).count { it }
        val space = (width - 24 - buttonSize * count) / configuration.fontScale
        val pattern = when {
            month && space >= 143 -> "MMMM yyyy"
            month && space >= 70 -> "MMM yyyy"
            month && space >= 49 -> "MMM ''yy"
            month -> "MMM"
            space >= 147 -> "EEEE, MMM d"
            space >= 102 -> "EEE, MMM d"
            space >= 46 -> "MMM d"
            else -> "M/d"
        }
        val title = page.date.format(DateTimeFormatter.ofPattern(pattern, locale))
        val back = away && !today
        label(R.id.widget_title, title, if (back) primary else text)
        val size = if (space < 46) 12f else if (space < 92) 14f else 17f
        val inset = if (space < 46) 0 else (6 * context.resources.displayMetrics.density).toInt()
        setViewPadding(R.id.widget_title, inset, 0, 0, 0)
        setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, size)
        setContentDescription(R.id.widget_title, if (back) "$title, go to today" else "$title, open calendar")
        setOnClickPendingIntent(R.id.widget_title, if (back) actions.today() else actions.open(page.date))
    }

    private fun RemoteViews.grid(): Int {
        val first = preferences.firstDay
        val allWeeks = page.date.monthGrid(first).days().toList().chunked(7)
        val available = height - HEADER - 20
        // Some landscape launchers supply less than the declared minimum resize height.
        val weeks = if (available < allWeeks.size * 15) allWeeks.filter { page.date in it } else allWeeks
        val short = available < weeks.size * 29 // 20dp date and 9dp marker row.
        val field = WeekFields.of(first, 4).weekOfWeekBasedYear()
        val cellWidth = (width - 16 - if (preferences.weekNumbers) 24 else 0) / 7
        fun weekNumber(day: LocalDate?) = layout(R.layout.widget_week_number).apply {
            val number = day?.get(field)
            label(R.id.widget_week_number, number?.toString() ?: "Wk", colors.onPrimaryContainer.toArgb())
            setInt(R.id.widget_week_number, "setBackgroundColor", colors.primaryContainer.toArgb())
            setContentDescription(R.id.widget_week_number, if (number == null) "Week number" else "Week $number")
        }
        if (preferences.weekNumbers) addView(R.id.widget_weekdays, weekNumber(null))
        repeat(7) { index ->
            val day = first.plus(index.toLong())
            val style = if (cellWidth < 34) TextStyle.NARROW else TextStyle.SHORT
            addView(R.id.widget_weekdays, layout(R.layout.widget_weekday).apply {
                label(R.id.widget_weekday, day.getDisplayName(style, locale), secondary)
                setContentDescription(R.id.widget_weekday, day.getDisplayName(TextStyle.FULL, locale))
            })
        }
        for (week in weeks) {
            val row = layout(R.layout.widget_week)
            if (preferences.weekNumbers) row.addView(R.id.widget_week, weekNumber(week.first()))
            week.forEach { row.addView(R.id.widget_week, day(it, cellWidth, short)) }
            addView(R.id.widget_grid, row)
        }
        return weeks.size
    }

    private fun day(date: LocalDate, cellWidth: Int, short: Boolean) =
        layout(if (short) R.layout.widget_day_short else R.layout.widget_day).apply {
            if (short && cellWidth > 40) {
                val inset = ((cellWidth - 40) * context.resources.displayMetrics.density / 2).toInt()
                setViewPadding(R.id.widget_day, inset, 0, inset, 0)
            }
            val today = date == page.today && date.month == page.date.month
            val entries = page.days[date].orEmpty()
            val encrypted = entries.any { it.encrypted }
            val hasPrivate = entries.any { it.storage == EventStorage.PRIVATE }
            val numberColor = when {
                today -> colors.onPrimary.toArgb()
                date.month == page.date.month -> text
                else -> colors.onSurfaceVariant.copy(alpha = .63f).toArgb()
            }
            if (today) {
                show(R.id.widget_highlight, true)
                tint(R.id.widget_highlight, primary)
            }
            label(R.id.widget_number, date.dayOfMonth.toString(), numberColor)
            dayMarkers(entries, cellWidth, short)
            val description = buildList {
                add(date.format(fullDate))
                if (today) add("Today")
                if (entries.any { it.storage == EventStorage.SYSTEM }) add("System")
                if (entries.any { it.holiday }) add("Holiday")
                if (hasPrivate) add("Private")
                if (encrypted) add("Encrypted")
                if (entries.isNotEmpty() && entries.none { it.indicator }) {
                    add(if (entries.size == 1) "1 event" else "${entries.size} events")
                }
            }
            setContentDescription(R.id.widget_day, description.joinToString(", "))
            val single = entries.singleOrNull()
            val open = when {
                single != null && (encrypted || hasPrivate) -> actions.open(single, date)
                // A mixed date can be opened without unlocking the vault.
                encrypted && entries.all { it.encrypted } -> actions.encryptedDay(date)
                else -> actions.open(date)
            }
            setOnClickPendingIntent(R.id.widget_day, open)
        }

    private fun RemoteViews.dayMarkers(entries: List<WidgetEntry>, cellWidth: Int, short: Boolean) {
        if (entries.isEmpty()) return
        // In landscape the icons sit either side of the date. In a normal cell
        // only Full icons has a separate person/lock in addition to event dots.
        val person = entries.firstOrNull { it.storage == EventStorage.PRIVATE }
        val locked = entries.firstOrNull { it.encrypted }
        fun separate(event: WidgetEntry?, id: Int): Int {
            if (event == null) return 0
            val style = markers.style(event.markerKind)
            if (style == MarkerStyle.HIDDEN) return 0
            if (style == MarkerStyle.FULL_ICONS) {
                image(id, if (event.encrypted) R.drawable.widget_lock else R.drawable.widget_person, text)
            } else if (short || event.indicator) image(id, event.markerKind.dateSymbol, event.markerColor())
            else return 0
            show(id, true)
            return if (short) 10 else 8
        }
        val reserved = separate(person, R.id.widget_day_person) + separate(locked, R.id.widget_day_lock)
        if (short && reserved > 0) return
        // A date-only projection represents any number of encrypted events. If
        // its lock is hidden, keep just one neutral dot and never publish a count.
        val dates = if (markers.style(MarkerKind.ENCRYPTED) == MarkerStyle.HIDDEN) entries
            else entries.filterNot { it.indicator }
        val max = when {
            short -> 1
            dates.any { markers.dotKind(it.markerKind) != MarkerKind.SYSTEM } -> dots.size
            else -> 3
        }
        val limit = ((cellWidth - reserved) / 8).coerceIn(0, max)
        dates.visibleDots(limit) { markers.dotKind(it.markerKind) }.forEachIndexed { index, event ->
            show(dots[index], true)
            image(dots[index], markers.dotKind(event.markerKind).dateSymbol, event.markerColor())
        }
    }

    private fun heading(title: String, onClick: PendingIntent, color: Int = primary) = layout(R.layout.widget_label).apply {
        label(R.id.widget_label, title, color)
        setOnClickPendingIntent(R.id.widget_label, onClick)
    }

    @Suppress("DEPRECATION")
    private fun RemoteViews.agenda(legacy: LegacyAgenda?) {
        val slice = page.agenda
        val events = slice.entries
        val room = height - HEADER - 1 - if (slice.count > 1) FOOTER else 0
        val scroll = events.size > 1 || events.isNotEmpty() && (page.needsAccess || page.needsUnlock || room < EVENT)
        // Keep an empty collection laid out on recent hosts. A GONE ListView can retain
        // old, previously revealed child views even after its adapter is emptied.
        show(R.id.widget_agenda, scroll || Build.VERSION.SDK_INT >= 31)
        show(R.id.widget_pages, slice.count > 1)
        // Keep the list usable on short launchers. The header also offers both controls.
        var space = if (events.isEmpty()) room else room - EVENT
        if (page.needsAccess && space >= LABEL) {
            addView(R.id.widget_list, heading("Allow calendar access", actions.configure()))
            space -= LABEL
        }
        if (page.needsUnlock && space >= LABEL) addView(R.id.widget_list, heading("Unlock to refresh", actions.unlock()))
        // A single event fits at minimum height. Keep it directly clickable and avoid
        // connecting a collection service for one item on older versions of Android.
        if (!scroll) {
            if (Build.VERSION.SDK_INT >= 31) {
                setRemoteAdapter(R.id.widget_agenda, RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(2).build())
            }
            if (events.isEmpty()) {
                if (!page.needsAccess && !page.needsUnlock) {
                    addView(R.id.widget_list, heading("No events", actions.open(page.date), secondary))
                }
            } else {
                val (day, event) = events.single()
                val compact = day != page.date && room < LABEL + EVENT
                if (day != page.date && !compact) addView(R.id.widget_list, heading(day.format(dateLabel), actions.open(day)))
                addView(R.id.widget_list, entry(day, event, compact))
            }
        } else {
            val rows = buildList {
                var previous = page.date
                for ((day, event) in events) {
                    if (day != previous) add(layout(R.layout.widget_label).apply {
                        label(R.id.widget_label, day.format(dateLabel), primary)
                        setOnClickFillInIntent(R.id.widget_label, actions.row(day))
                    })
                    add(entry(day, event, compactDate = false, collection = true))
                    previous = day
                }
            }
            setPendingIntentTemplate(R.id.widget_agenda, actions.rowTemplate())
            if (Build.VERSION.SDK_INT >= 31) {
                val items = RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(2)
                rows.forEachIndexed { index, item -> items.addItem(index.toLong(), item) }
                setRemoteAdapter(R.id.widget_agenda, items.build())
            } else {
                val adapter = checkNotNull(legacy)
                if (adapter.rows.isEmpty()) adapter.rows = rows
                setRemoteAdapter(R.id.widget_agenda, adapter.intent(context, page.id))
            }
        }
        if (slice.count > 1) {
            label(R.id.widget_page, "${slice.index + 1} / ${slice.count}", secondary)
            fun pageButton(id: Int, enabled: Boolean, title: String, command: WidgetCommand) {
                setViewVisibility(id, if (enabled) View.VISIBLE else View.INVISIBLE)
                tint(id, primary)
                setContentDescription(id, title)
                setOnClickPendingIntent(id, actions.command(command))
            }
            pageButton(R.id.widget_previous_page, slice.index > 0, "Previous events", WidgetCommand.PREVIOUS_PAGE)
            pageButton(R.id.widget_next_page, slice.index < slice.count - 1, "More events", WidgetCommand.NEXT_PAGE)
        }
    }

    private fun monthEvents(room: Int): List<RemoteViews> = buildList {
        var left = room
        if (page.needsAccess && left >= LABEL) {
            add(heading("Allow calendar access", actions.configure()))
            left -= LABEL
        }
        if (page.needsUnlock && left >= LABEL) {
            add(heading("Unlock to refresh", actions.unlock()))
            left -= LABEL
        }
        for ((date, entries) in page.days) {
            if (date < page.date || date.month != page.date.month) continue
            if (left < EVENT) break
            // Show an ongoing event once even though it marks every occupied day on the grid.
            val items = entries.filter { it.firstDay == date || date == page.date }
            if (items.isEmpty()) continue
            val compactDate = left < LABEL + EVENT
            if (!compactDate) {
                add(heading(date.format(dateLabel), actions.open(date)))
                left -= LABEL
            }
            for (item in items) {
                if (left < EVENT || size >= 24) return@buildList
                add(entry(date, item, compactDate))
                left -= EVENT
            }
        }
    }

    private fun entry(
        day: LocalDate, event: WidgetEntry, compactDate: Boolean, collection: Boolean = false,
    ) = layout(R.layout.widget_entry).apply {
        val start = when {
            event.indicator -> ""
            event.holiday -> "Holiday"
            event.allDay -> "All day"
            day > event.firstDay -> event.firstDay.format(shortDate)
            else -> event.start.format(clock)
        }
        val end = when {
            event.indicator -> ""
            event.lastDay > day -> event.lastDay.format(shortDate)
            event.allDay -> ""
            else -> event.end.format(clock)
        }
        val title = event.title.ifBlank { "Untitled" }.take(140)
        val detail = event.location.take(140)
        label(R.id.widget_start, if (compactDate) day.format(shortDate) else start, text)
        val second = if (compactDate) start else end
        label(R.id.widget_end, second, secondary)
        show(R.id.widget_end, second.isNotEmpty())
        label(R.id.widget_event_title, title, text)
        setInt(R.id.widget_event_title, "setMaxLines", if (page.config.wrapTitles) 2 else 1)
        label(R.id.widget_location, detail, secondary)
        show(R.id.widget_location, detail.isNotEmpty())
        rowMarker(event)
        val source = if (event.encrypted && title == "Encrypted event") "" else event.storage?.label.orEmpty()
        val description = listOf(day.format(fullDate), start, end, source, title, detail)
        setContentDescription(R.id.widget_entry, description.filter { it.isNotBlank() }.joinToString(", "))
        if (collection) setOnClickFillInIntent(R.id.widget_entry, actions.row(day, event))
        else setOnClickPendingIntent(R.id.widget_entry, actions.open(event, day))
    }

    private fun RemoteViews.rowMarker(event: WidgetEntry) {
        val kind = event.markerKind
        val style = markers.style(kind)
        val background = style == MarkerStyle.BACKGROUNDS
        val corner = style == MarkerStyle.CORNERS
        val full = style == MarkerStyle.FULL_ICONS && !event.holiday
        // Collection rows are recycled across storage types and preference changes.
        show(R.id.widget_entry_background, background)
        show(R.id.widget_color, !background)
        show(R.id.widget_corner, corner)
        show(R.id.widget_row_source, full)
        if (background) {
            val drawable = when (kind) {
                MarkerKind.ENCRYPTED -> R.drawable.widget_encrypted_background
                MarkerKind.PRIVATE -> R.drawable.widget_private_background
                else -> R.drawable.widget_holiday_background
            }
            image(R.id.widget_entry_background, drawable, event.markerColor())
        } else {
            val bar = if (style != MarkerStyle.COMPACT) R.drawable.widget_bar else when (kind) {
                MarkerKind.ENCRYPTED -> R.drawable.widget_bar_encrypted
                MarkerKind.PRIVATE -> R.drawable.widget_bar_private
                MarkerKind.HOLIDAY -> R.drawable.widget_bar_holiday
                else -> R.drawable.widget_bar
            }
            image(R.id.widget_color, bar, if (style == MarkerStyle.COMPACT) event.markerColor() else event.color ?: primary)
        }
        if (full) {
            val icon = if (event.encrypted) R.drawable.widget_lock else R.drawable.widget_person
            image(R.id.widget_row_source, icon, text)
        }
        if (corner) image(R.id.widget_corner, if (kind == MarkerKind.PRIVATE) R.drawable.widget_dot else kind.dateSymbol, text)
        val density = context.resources.displayMetrics.density
        val trailing = when {
            corner -> 14
            background -> 9
            else -> 0
        }
        val end = (trailing * density).roundToInt()
        val inset = if (background) (5 * density).roundToInt() else 0
        val rtl = configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        setViewPadding(R.id.widget_entry_text, if (rtl) end else 0, inset, if (rtl) 0 else end, inset)
    }
}
