package com.lunacalendar.app.widget

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.os.Parcel
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.descendants
import com.lunacalendar.app.R
import com.lunacalendar.app.model.Accent
import com.lunacalendar.app.model.CustomTheme
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.model.MarkerStyle
import com.lunacalendar.app.model.ThemeMode
import com.lunacalendar.core.EventStorage
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class WidgetViewsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val today = LocalDate.of(2026, 12, 15)
    private val preferences = Preferences(accent = Accent.INDIGO, firstDay = DayOfWeek.SUNDAY)
    private val encrypted = WidgetEntry(today.atTime(9, 30), today.atTime(10, 15), false, "Dentist",
        "West 23rd St", 0xff3277c8.toInt(), token = "opaque")
    private val lunch = WidgetEntry(today.atTime(12, 0), today.atTime(13, 0), false, "Team lunch",
        "Café", encrypted.color, storage = EventStorage.SYSTEM, eventId = 2)
    private val local = WidgetEntry(today.atTime(16, 0), today.atTime(17, 30), false, "Studio class",
        "North Hall", 0xff167f71.toInt(), storage = EventStorage.PRIVATE, eventId = 2)
    private val days = sortedMapOf(
        today.minusDays(11) to listOf(encrypted),
        today.minusDays(7) to listOf(lunch),
        today.minusDays(5) to listOf(local),
        today.minusDays(4) to listOf(lunch.copy(color = 0xffb84e82.toInt())),
        today to listOf(encrypted, lunch, local),
        today.plusDays(4) to listOf(encrypted.copy(start = today.plusDays(4).atTime(11, 0),
            end = today.plusDays(4).atTime(12, 0), title = "Coffee", location = "Park Ave", token = "other")),
        today.plusDays(7) to listOf(lunch),
        today.plusDays(8) to listOf(lunch.copy(start = today.plusDays(8).atStartOfDay(),
            end = today.plusDays(11).atStartOfDay(), title = "Winter break", location = "", allDay = true,
            color = 0xff6652b8.toInt(), eventId = 4)),
    )
    private val page = WidgetPage(7, WidgetKind.MONTH, WidgetConfig(privateCalendars = null, privacy = WidgetPrivacy.FULL),
        preferences, today, today, days, vaultExists = true)

    // Simulate the binder round-trip and host inflation, including reapply after a reveal.
    private fun render(model: WidgetPage, width: Int, height: Int, existing: ViewGroup? = null): ViewGroup {
        val parcel = Parcel.obtain()
        val remote = try {
            widgetViews(context, model, width, height).writeToParcel(parcel, 0)
            assertTrue("Oversize widget", parcel.dataSize() < 256 * 1024)
            parcel.setDataPosition(0)
            RemoteViews.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
        val view = if (existing == null) {
            val host = AppWidgetHostView(context)
            (remote.apply(context, host) as ViewGroup).also { host.addView(it) }
        } else existing.also { remote.reapply(context, it) }
        fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(
            (dp * context.resources.displayMetrics.density).roundToInt(), View.MeasureSpec.EXACTLY)
        view.measure(exact(width), exact(height))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun ViewGroup.titles() = descendants.filterIsInstance<TextView>()
        .filter { it.id == R.id.widget_event_title }.map { it.text.toString() }.toList()

    @Test fun shortLandscapeFitsMarkersBesideTheDates() {
        val view = render(page, 490, 178)
        val grid = view.findViewById<ViewGroup>(R.id.widget_grid)
        val today = grid.descendants.single { it.id == R.id.widget_day && it.contentDescription.contains("Today") }
        assertEquals(5, grid.childCount)
        assertEquals(View.VISIBLE, today.findViewById<View>(R.id.widget_day_lock).visibility)
        assertEquals(View.VISIBLE, today.findViewById<View>(R.id.widget_day_person).visibility)
    }

    @Test fun customColorsReachBothWidgetsWhenReapplied() {
        val custom = CustomTheme(0xff1b2731.toInt(), 0xff293943.toInt(), 0xffa3dad3.toInt(), 0xfff3f7f9.toInt())
        for (kind in WidgetKind.entries) {
            val normal = page.copy(kind = kind)
            val widget = render(normal, 360, 400)
            val updated = normal.copy(preferences = preferences.copy(theme = ThemeMode.CUSTOM, customTheme = custom))
            render(updated, 360, 400, existing = widget)
            val title = widget.descendants.filterIsInstance<TextView>().first { it.id == R.id.widget_event_title }
            assertEquals(custom.text, title.currentTextColor)
        }
    }

    @Test fun monthGridAndAgendaDistinguishAllThreeStorageTypes() {
        val month = render(page, 360, 400)
        val grid = month.findViewById<ViewGroup>(R.id.widget_grid)
        assertEquals(5, grid.childCount)
        val cells = grid.descendants.filter { it.id == R.id.widget_day }.toList()
        assertEquals(35, cells.size)
        assertTrue(cells.all { it.hasOnClickListeners() && it.width > 0 })
        val selected = cells.single { it.contentDescription.contains("Today") }
        assertTrue(selected.contentDescription.contains("Encrypted"))
        assertTrue(selected.contentDescription.contains("Private"))
        assertTrue(selected.contentDescription.contains("System"))
        assertEquals(View.GONE, selected.findViewById<View>(R.id.widget_day_lock).visibility)
        assertEquals(View.GONE, selected.findViewById<View>(R.id.widget_day_person).visibility)
        for (id in listOf(R.id.widget_dot_1, R.id.widget_dot_2, R.id.widget_dot_3))
            assertEquals(View.VISIBLE, selected.findViewById<View>(id).visibility)
        assertEquals(listOf(encrypted.title, lunch.title), month.titles())
        val agenda = render(page.copy(kind = WidgetKind.AGENDA), 360, 318)
        assertEquals(listOf("Dentist", "Team lunch", "Studio class", "Coffee", "Winter break"), agenda.titles())
        val rows = agenda.descendants.filter { it.id == R.id.widget_entry }.toList()
        assertTrue(rows.all { it.findViewById<View>(R.id.widget_row_source).visibility == View.GONE })
        assertTrue(rows[0].contentDescription.contains("Encrypted"))
        assertTrue(rows[1].contentDescription.contains("System"))
        assertTrue(rows[2].contentDescription.contains("Private"))
        assertNotNull(agenda.findViewById<ListView>(R.id.widget_agenda).onItemClickListener)
    }

    private fun sample(markers: EventMarkers, kind: WidgetKind): WidgetPage {
        val holiday = WidgetEntry(today.atStartOfDay(), today.plusDays(1).atStartOfDay(), true,
            "Winter holiday", color = lunch.color, storage = null)
        return page.copy(kind = kind, preferences = preferences.copy(eventMarkers = markers),
            days = mapOf(today to listOf(lunch, local.copy(color = lunch.color), encrypted, holiday)))
    }

    private fun View.drawn(id: Int): Bitmap {
        val image = findViewById<View>(id)
        assertEquals(View.VISIBLE, image.visibility)
        return Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888).also {
            image.draw(Canvas(it))
        }
    }

    @Test @Config(qualifiers = "en-rUS-w390dp-h844dp-xxxhdpi")
    fun compactDateMarkersUseEqualSlotsAndCenterThePaintedShapes() {
        val model = sample(EventMarkers(), WidgetKind.MONTH)
        val entries = model.days.getValue(today)
        val days = (1..4).associate { count -> today.plusDays(count - 1L) to entries.take(count) }
        val widget = render(model.copy(days = days), 360, 320)
        val density = context.resources.displayMetrics.density
        val ids = listOf(R.id.widget_dot_1, R.id.widget_dot_2, R.id.widget_dot_3, R.id.widget_dot_4)
        val dimensions = mutableListOf<Int>()
        val centers = mutableListOf<Float>()
        for ((day, events) in days) {
            val cell = widget.descendants.filterIsInstance<ViewGroup>().single {
                it.id == R.id.widget_day && it.findViewById<TextView>(R.id.widget_number).text.toString() == day.dayOfMonth.toString()
            }
            fun bounds(view: View) = Rect(0, 0, view.width, view.height).also { cell.offsetDescendantRectToMyCoords(view, it) }
            val number = bounds(cell.findViewById(R.id.widget_number))
            val slots = ids.map { cell.findViewById<View>(it) }.filter { it.visibility == View.VISIBLE }
            assertEquals(events.size, slots.size)
            val painted = slots.map { slot ->
                val frame = bounds(slot)
                assertEquals((8 * density).roundToInt(), frame.width())
                // Measure artwork as well as layout. A centered ImageView can hold an off-center path.
                val bitmap = cell.drawn(slot.id)
                val ink = Rect()
                for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                    if (android.graphics.Color.alpha(bitmap.getPixel(x, y)) >= 32) ink.union(x, y, x + 1, y + 1)
                }
                assertFalse("Missing marker on $day", ink.isEmpty)
                ink.offset(frame.left, frame.top)
                assertEquals(frame.exactCenterX(), ink.exactCenterX(), 1f)
                assertEquals(frame.exactCenterY(), ink.exactCenterY(), 1.5f)
                centers += ink.exactCenterY()
                dimensions += listOf(ink.width(), ink.height())
                ink
            }
            val middle = (painted.first().left + painted.last().right) / 2f
            assertEquals("Marker row under $day", number.exactCenterX(), middle, .5f * density + .5f)
        }
        assertTrue("Painted dimensions $dimensions", dimensions.max() - dimensions.min() <= 1.5f * density)
        assertTrue("Uneven vertical centers $centers", centers.max() - centers.min() <= .5f * density)
    }

    @Test fun compactAndHiddenKeepTitlesAlignedAndShapesDoNotRelyOnColor() {
        val month = render(sample(EventMarkers(), WidgetKind.MONTH), 360, 540)
        fun bars() = month.descendants.filter { it.id == R.id.widget_entry }.map { it.drawn(R.id.widget_color) }.toList()
        fun markers() = month.descendants.single { it.id == R.id.widget_day && it.contentDescription.contains("Today") }
        val dots = listOf(R.id.widget_dot_1, R.id.widget_dot_2, R.id.widget_dot_3, R.id.widget_dot_4)
        for (shapes in listOf(bars(), dots.map { markers().drawn(it) })) {
            assertEquals(4, shapes.size)
            shapes.forEachIndexed { i, shape -> assertTrue(shapes.take(i).none { it.sameAs(shape) }) }
        }
        val hidden = sample(EventMarkers(MarkerStyle.HIDDEN), WidgetKind.MONTH)
        render(hidden, 360, 540, existing = month)
        val plain = bars()
        assertEquals(4, plain.size)
        assertTrue(plain.all { it.sameAs(plain.first()) })
        assertTrue(markers().contentDescription.contains("Encrypted"))
        assertTrue(markers().contentDescription.contains("Holiday"))
        assertEquals(View.GONE, markers().findViewById<View>(R.id.widget_dot_4).visibility)
        assertEquals(1, month.descendants.filter { it.id == R.id.widget_event_title }.map { it.width }.distinct().count())
    }

    @Test fun mixedOverridesAndFullIconsReapplyAcrossWidgetKinds() {
        val mixed = EventMarkers(defaultStyle = MarkerStyle.BACKGROUNDS, privateStyle = MarkerStyle.HIDDEN,
            encryptedStyle = MarkerStyle.FULL_ICONS, holidayStyle = MarkerStyle.CORNERS)
        for (kind in WidgetKind.entries) {
            val size = if (kind == WidgetKind.MONTH) 540 else 260
            val root = render(sample(mixed, kind), 360, size)
            fun visible(id: Int) = root.descendants.filter { it.id == R.id.widget_entry }
                .map { it.findViewById<View>(id).visibility == View.VISIBLE }.toList()
            val all = listOf(false, true, true, true)
            val none = List(4) { false }
            assertEquals(listOf(false, false, true, false), visible(R.id.widget_row_source))
            assertEquals(listOf(false, false, false, true), visible(R.id.widget_corner))
            assertEquals(none, visible(R.id.widget_entry_background))
            if (kind == WidgetKind.MONTH) {
                val date = root.descendants.single { it.id == R.id.widget_day && it.contentDescription.contains("Today") }
                assertEquals(View.VISIBLE, date.findViewById<View>(R.id.widget_day_lock).visibility)
                assertEquals(View.GONE, date.findViewById<View>(R.id.widget_day_person).visibility)
            }
            for (style in listOf(MarkerStyle.BACKGROUNDS, MarkerStyle.CORNERS, MarkerStyle.FULL_ICONS)) {
                render(sample(EventMarkers(style), kind), 360, size, existing = root)
                assertEquals(if (style == MarkerStyle.BACKGROUNDS) all else none, visible(R.id.widget_entry_background))
                if (style == MarkerStyle.BACKGROUNDS) {
                    for (row in root.descendants.filter { it.id == R.id.widget_entry }.drop(1)) {
                        // A tinted opaque fill would hide text in dark and light themes.
                        val field = row.drawn(R.id.widget_entry_background)
                        val center = field.getPixel(field.width / 2, field.height / 2)
                        assertTrue("Opaque marker background", android.graphics.Color.alpha(center) < 100)
                    }
                }
                assertEquals(if (style == MarkerStyle.CORNERS) all else none, visible(R.id.widget_corner))
                val icons = listOf(false, true, true, false)
                assertEquals(if (style == MarkerStyle.FULL_ICONS) icons else none, visible(R.id.widget_row_source))
            }
        }
    }

    @Test fun eachWidgetCanOverrideMarkersAndReturnToTheLatestAppSettings() {
        val custom = EventMarkers(defaultStyle = MarkerStyle.BACKGROUNDS, privateStyle = MarkerStyle.FULL_ICONS,
            encryptedStyle = MarkerStyle.CORNERS)
        for (kind in WidgetKind.entries) {
            val height = if (kind == WidgetKind.MONTH) 540 else 260
            val initial = sample(EventMarkers(), kind)
            val root = render(initial, 360, height)
            val titles = root.titles()
            fun visible(id: Int) = root.descendants.filter { it.id == R.id.widget_entry }
                .mapIndexedNotNull { index, row -> index.takeIf { row.findViewById<View>(id).visibility == View.VISIBLE } }
                .toList()
            fun checkDate(person: Boolean, lock: Boolean) {
                if (kind != WidgetKind.MONTH) return
                val cell = root.descendants.single { it.id == R.id.widget_day && it.contentDescription.contains("Today") }
                assertEquals(person, cell.findViewById<View>(R.id.widget_day_person).visibility == View.VISIBLE)
                assertEquals(lock, cell.findViewById<View>(R.id.widget_day_lock).visibility == View.VISIBLE)
            }
            checkDate(person = false, lock = false)
            val independent = initial.copy(config = initial.config.copy(eventMarkers = custom))
            val changed = independent.copy(preferences = preferences.copy(eventMarkers = EventMarkers(MarkerStyle.FULL_ICONS)))
            for (model in listOf(independent, changed)) {
                render(model, 360, height, existing = root)
                checkDate(person = true, lock = false)
                assertEquals(listOf(1), visible(R.id.widget_row_source))
                assertEquals(listOf(2), visible(R.id.widget_corner))
                assertEquals(listOf(3), visible(R.id.widget_entry_background))
                assertEquals(titles, root.titles())
            }
            render(changed.copy(config = initial.config), 360, height, existing = root)
            checkDate(person = true, lock = true)
            assertEquals(listOf(1, 2), visible(R.id.widget_row_source))
            assertTrue(visible(R.id.widget_corner).isEmpty())
            assertTrue(visible(R.id.widget_entry_background).isEmpty())
            assertEquals(titles, root.titles())
        }
    }

    @Test fun hiddenMarkersDoNotRevealOrDropEncryptedDateOnlyIndicators() {
        val marker = WidgetEntry(today.atStartOfDay(), today.plusDays(1).atStartOfDay(), true, "Encrypted event")
        val config = WidgetConfig(privacy = WidgetPrivacy.INDICATORS)
        val hidden = EventMarkers(encryptedStyle = MarkerStyle.HIDDEN)
        val model = page.copy(config = config, days = mapOf(today to listOf(marker)))
        for (settings in listOf(model.copy(preferences = preferences.copy(eventMarkers = hidden)),
            model.copy(config = config.copy(eventMarkers = hidden)))) {
            val widget = render(settings, 360, 354)
            val day = widget.descendants.single { it.id == R.id.widget_day && it.contentDescription.contains("Today") }
            assertEquals(View.GONE, day.findViewById<View>(R.id.widget_day_lock).visibility)
            assertEquals(View.VISIBLE, day.findViewById<View>(R.id.widget_dot_1).visibility)
            assertEquals(View.GONE, day.findViewById<View>(R.id.widget_dot_2).visibility)
            assertTrue(day.contentDescription.contains("Encrypted"))
            assertFalse(day.contentDescription.contains("1 event"))
            assertEquals(listOf("Encrypted event"), widget.titles())
        }
    }

    @Test fun builtInHolidaysDoNotUseSystemOrVaultLabels() {
        val date = today.withDayOfMonth(25)
        val holiday = WidgetEntry(date.atStartOfDay(), date.plusDays(1).atStartOfDay(), true,
            "Christmas Day", color = 0xff147e6b.toInt(), storage = null)
        val dinner = lunch.copy(start = date.atTime(18, 0), end = date.atTime(20, 0),
            title = "Dinner", location = "")
        val model = page.copy(today = date, date = date, days = mapOf(date to listOf(holiday, dinner)))
        val month = render(model, 360, 420)
        val selected = month.descendants.single { it.id == R.id.widget_day && it.contentDescription.contains("Today") }
        assertTrue(selected.contentDescription.contains("Holiday"))
        assertTrue(selected.contentDescription.contains("System"))
        val agenda = render(model.copy(kind = WidgetKind.AGENDA), 300, 210)
        assertEquals(listOf("Christmas Day", "Dinner"), agenda.titles())
        val row = agenda.descendants.first { it.id == R.id.widget_entry }
        assertEquals("Holiday", row.findViewById<TextView>(R.id.widget_start).text.toString())
        assertEquals(View.GONE, row.findViewById<View>(R.id.widget_row_source).visibility)
        assertTrue(row.contentDescription.contains("Holiday"))
        assertFalse(row.contentDescription.contains("System"))
    }

    @Test fun monthWidgetHighlightsTodayOnlyInItsOwnMonth() {
        val last = LocalDate.of(2026, 12, 31)
        val december = page.copy(today = last, date = last, days = emptyMap())
        val view = render(december, 360, 400)
        fun highlights() = view.descendants.count { it.id == R.id.widget_highlight && it.visibility == View.VISIBLE }
        assertEquals(1, highlights())
        render(december.copy(date = last.plusDays(1)), 360, 400, existing = view)
        // The final days of December are visible in January's first week.
        assertTrue(view.descendants.any { it.id == R.id.widget_day && it.contentDescription.contains("December 31") })
        assertEquals(0, highlights())
        render(december, 360, 400, existing = view)
        assertEquals(1, highlights())
    }

    @Test fun agendaScrollbarStaysHiddenWhenHomeReturnsAndAppearsDuringScroll() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            val entries = List(20) { lunch.copy(eventId = it + 1L) }
            val widget = render(page.copy(kind = WidgetKind.AGENDA, days = mapOf(today to entries)), 320, 260)
            val list = widget.findViewById<ListView>(R.id.widget_agenda)
            controller.get().setContentView(widget.parent as View, ViewGroup.LayoutParams(320, 260))
            val main = shadowOf(Looper.getMainLooper())
            fun advance(frames: Int) = repeat(frames) { main.idleFor(Duration.ofMillis(16)) }

            // The rightmost few pixels of these short rows contain only the scrollbar.
            fun hasThumb(): Boolean {
                val image = widget.drawn(R.id.widget_agenda)
                return (0 until image.height).any { y ->
                    (image.width - 4 until image.width).any { x -> image.getPixel(x, y) ushr 24 > 0 }
                }
            }
            advance(75)
            assertTrue(list.canScrollVertically(1))
            repeat(2) {
                controller.windowFocusChanged(false)
                advance(8)
                assertFalse(list.hasWindowFocus())
                list.dispatchWindowVisibilityChanged(View.INVISIBLE)
                list.dispatchWindowVisibilityChanged(View.VISIBLE)
                controller.windowFocusChanged(true)
                repeat(16) { frame ->
                    advance(5)
                    assertTrue(list.hasWindowFocus())
                    assertFalse("Returning home, sample $frame", hasThumb())
                }
                val position = list.firstVisiblePosition
                list.scrollListBy(list.height / 2)
                assertTrue(list.firstVisiblePosition > position)
                assertTrue("Scrolling the agenda", hasThumb())
                // The framework finishes fading as it draws.
                repeat(12) { advance(5); hasThumb() }
                assertFalse("After scrolling", hasThumb())
            }
        }
    }

    @Test fun narrowAgendaScrollsThroughAllHolidaysWithinTwoWeeks() {
        val start = LocalDate.of(2026, 12, 13)
        val events = listOf(21 to "First", 21 to "Second", 24 to "Christmas Eve (Government Holiday)",
            24 to "Christmas Eve", 24 to "Workshop", 24 to "Washington’s Birthday", 25 to "Christmas Day",
            27 to "Outside range").mapIndexed { index, (date, name) ->
            val midnight = start.withDayOfMonth(date).atStartOfDay()
            lunch.copy(start = midnight, end = midnight.plusDays(1), allDay = true, eventId = index + 1L,
                title = name, location = "")
        }
        val window = WidgetKind.AGENDA.window(start, preferences)
        val model = page.copy(today = start, date = start, kind = WidgetKind.AGENDA, days = window.groupEntries(events))
        val widget = render(model, 230, 360)
        val list = widget.findViewById<ListView>(R.id.widget_agenda)
        assertTrue(list.canScrollVertically(1))
        assertEquals(10, list.count)
        list.scrollListBy(list.height / 2)
        assertTrue("Washington’s Birthday" in widget.titles())
        assertTrue("Christmas Day" in widget.titles())
        assertFalse("Outside range" in widget.titles())
    }

    @Test fun titleWrapIsIndependentOfMonthGridAndEndsWithAnEllipsis() {
        val long = lunch.copy(title = "Christmas Eve (Government Holiday) and more", location = "")
        for (kind in WidgetKind.entries) {
            val model = page.copy(kind = kind, days = mapOf(today to listOf(long)))
            val widget = render(model, 224, 410)
            assertEquals(1, widget.findViewById<TextView>(R.id.widget_event_title).lineCount)
            val enabled = model.copy(config = model.config.copy(wrapTitles = true),
                preferences = preferences.copy(wrapMonthTitles = false))
            render(enabled, 224, 410, existing = widget)
            val wrapped = widget.findViewById<TextView>(R.id.widget_event_title)
            assertEquals(2, wrapped.lineCount)
            assertEquals(0, wrapped.layout.getEllipsisCount(0))
            assertTrue(wrapped.layout.getEllipsisCount(1) > 0)
            render(model, 224, 410, existing = widget)
            val single = widget.findViewById<TextView>(R.id.widget_event_title)
            assertEquals(1, single.lineCount)
            assertTrue(single.layout.getEllipsisCount(0) > 0)
        }
    }

    @Test fun denseAgendaStaysWithinBinderSizeAndReachesTheLastEvent() {
        val items = List(AGENDA_PAGE_SIZE + 3) { i ->
            lunch.copy(title = "Event $i " + "x".repeat(140), location = "z".repeat(140), eventId = i + 1L)
        }
        val model = page.copy(kind = WidgetKind.AGENDA, days = mapOf(today to items))
        val widget = render(model, 236, 260)
        assertEquals(AGENDA_PAGE_SIZE, widget.findViewById<ListView>(R.id.widget_agenda).count)
        assertEquals("1 / 2", widget.findViewById<TextView>(R.id.widget_page).text.toString())
        val end = render(model.copy(agendaPage = 1), 236, 260, existing = widget)
        assertEquals("2 / 2", end.findViewById<TextView>(R.id.widget_page).text.toString())
        assertEquals(items.last().title.take(140), end.titles().last())
    }

    @Test fun replacingARevealedWidgetRemovesEveryEncryptedRowAndDescription() {
        val config = WidgetConfig(revealMinutes = 5)
        val original = page.copy(kind = WidgetKind.AGENDA, config = config, revealed = true)
        val view = render(original, 300, 234)
        assertEquals("Hide encrypted details", view.findViewById<View>(R.id.widget_private).contentDescription)
        val hidden = original.copy(days = mapOf(today to listOf(lunch)), revealed = false)
        render(hidden, 300, 234, existing = view)
        assertEquals(listOf("Team lunch"), view.titles())
        assertEquals("Reveal encrypted events", view.findViewById<View>(R.id.widget_private).contentDescription)
        for (child in view.descendants) {
            val value = child.contentDescription.toString() + (child as? TextView)?.text
            assertFalse(value.contains(encrypted.title))
            assertFalse(value.contains(encrypted.location))
        }
    }

    @Test @Config(sdk = [26])
    fun legacyAgendaChecksTheAdapterAndRevealOnEveryRead() {
        val reveal = page.copy(kind = WidgetKind.AGENDA, revealed = true)
        val adapter = LegacyAgenda(100)
        widgetViews(context, reveal, 230, 210, adapter)
        assertEquals(7, adapter.available(adapter.token, 100) { true }.size)
        assertTrue(adapter.available("other", 100) { true }.isEmpty())
        assertTrue(adapter.available(adapter.token, 100) { false }.isEmpty())
        assertTrue(adapter.available(adapter.token, null) { true }.isEmpty())
        assertTrue(adapter.available(adapter.token, 200) { true }.isEmpty())
        val uri = adapter.intent(context, page.id).data.toString()
        assertFalse(uri.contains(encrypted.title))
        assertFalse(uri.contains(encrypted.token!!))
    }

    @Test @Config(sdk = [26])
    fun minimumSizesAndSixWeekGridWorkOnAndroidEight() {
        val august = LocalDate.of(2026, 8, 1)
        val visit = encrypted.copy(start = august.atTime(9, 30), end = august.atTime(10, 15), location = "")
        val compact = page.copy(preferences = preferences.copy(theme = ThemeMode.DARK, weekNumbers = true),
            date = august, today = august.plusDays(1), days = mapOf(august to listOf(visit), august.plusDays(1) to listOf(lunch)),
            config = WidgetConfig(privacy = WidgetPrivacy.TITLES, revealMinutes = 1))
        val month = render(compact, 212, 244)
        val grid = month.findViewById<ViewGroup>(R.id.widget_grid)
        assertEquals(6, grid.childCount)
        assertEquals(6, grid.descendants.count { it.id == R.id.widget_week_number })
        assertTrue(grid.children.all { it.height > 0 })
        val agenda = render(compact.copy(kind = WidgetKind.AGENDA, date = today, today = today,
            days = mapOf(today to listOf(encrypted.copy(location = "")))), 192, 118)
        assertEquals(listOf(encrypted.title), agenda.titles())
        assertEquals(0, agenda.findViewById<TextView>(R.id.widget_title).layout.getEllipsisCount(0))
    }

    @Test fun indicatorRowsDiscloseNeitherCountsNorTimes() {
        val marker = WidgetEntry(today.atStartOfDay(), today.plusDays(1).atStartOfDay(), true, "Encrypted event")
        val indicators = page.copy(config = WidgetConfig(privacy = WidgetPrivacy.INDICATORS),
            days = mapOf(today to listOf(marker)))
        val view = render(indicators, 290, 350)
        val cell = view.descendants.single { it.id == R.id.widget_day && it.contentDescription.contains("Today") }
        assertTrue(cell.contentDescription.contains("Encrypted"))
        assertFalse(cell.contentDescription.contains("1 event"))
        assertEquals(View.GONE, cell.findViewById<View>(R.id.widget_dot_1).visibility)
        val agenda = render(indicators.copy(kind = WidgetKind.AGENDA), 290, 160)
        assertTrue(agenda.findViewById<TextView>(R.id.widget_start).text.isEmpty())
        assertEquals(View.GONE, agenda.findViewById<View>(R.id.widget_end).visibility)
    }
}
