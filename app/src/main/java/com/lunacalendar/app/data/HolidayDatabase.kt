package com.lunacalendar.app.data

import android.content.res.AssetManager
import android.util.LruCache
import com.lunacalendar.app.model.*
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import java.io.DataInputStream
import java.time.LocalDate
import java.util.zip.GZIPInputStream

// The index is loaded only when choosing or displaying holidays. Each block is
// an independent gzip member, so even a large country only loads the chosen region.
internal class HolidayDatabase(private val assets: AssetManager) {
    private data class Block(val region: HolidayRegion, val offset: Int, val length: Int)
    private data class Day(val date: LocalDate, val categories: List<String>, val title: String)

    private val blocks by lazy {
        val countries = mutableMapOf<String, String>()
        assets.open("holidays/index.tsv").bufferedReader().use { reader ->
            val header = reader.readLine().split('\t')
            check(header[0].toInt() == HOLIDAY_FIRST_YEAR && header[1].toInt() == HOLIDAY_LAST_YEAR)
            reader.lineSequence().associate { line ->
                val (key, subdivision, spans, offset, length) = line.split('\t')
                val country = countries.getOrPut(key.substringBefore('-')) {
                    holidayCountryName(key.substringBefore('-'))
                }
                val years = spans.split(',').associate { span ->
                    val (category, first, last) = span.split(':')
                    category to (first.toInt()..last.toInt())
                }
                val region = HolidayRegion(key, country, subdivision.ifEmpty { null }, years.keys, years)
                key to Block(region, offset.toInt(), length.toInt())
            }
        }
    }

    fun regions() = blocks.values.map { it.region }

    private val cache = object : LruCache<String, List<Day>>(32_000) {
        override fun sizeOf(key: String, value: List<Day>) = value.size

        override fun create(key: String): List<Day>? {
            val block = blocks[key] ?: return null
            val bytes = ByteArray(block.length)
            DataInputStream(assets.open("holidays/dates.hdb", AssetManager.ACCESS_RANDOM)).use { input ->
                check(input.skipBytes(block.offset) == block.offset)
                input.readFully(bytes)
            }
            return GZIPInputStream(bytes.inputStream()).bufferedReader().useLines { lines ->
                lines.map { row ->
                    val (date, categories, name) = row.split('\t', limit = 3)
                    Day(LocalDate.parse(date), categories.split(','), name)
                }.toList()
            }
        }
    }

    fun choices(key: String, categories: Set<String>): List<HolidayChoiceDates> =
        cache.get(key).orEmpty().asSequence().flatMap { day ->
            day.categories.filter { it in categories }.map { tag -> (day.title to tag) to day.date }
        }.groupBy({ it.first }, { it.second })
            .map { (entry, dates) -> HolidayChoiceDates(entry.first, dates, entry.second) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })

    fun events(calendars: List<HolidayCalendar>, window: DateWindow, only: Set<HolidayId>? = null): List<Event> = buildList {
        if (window.from.year > HOLIDAY_LAST_YEAR || window.until.year < HOLIDAY_FIRST_YEAR) return@buildList
        for (calendar in calendars) {
            if (!calendar.visible || calendar.categories.isEmpty()) continue
            val days = cache.get(calendar.key) ?: continue
            val country = calendar.key.substringBefore('-')
            // Find the first date in range, including every entry sharing the same day.
            val start = days.binarySearch { if (it.date < window.from) -1 else 1 }.inv()
            for (i in start until days.size) {
                val day = days[i]
                if (day.date >= window.until) break
                if (only != null && HolidayId(country, day.date, day.title) !in only) continue
                if (day.title in calendar.hiddenTitles || holidayDateKey(day.date, day.title) in calendar.hiddenDates) continue
                val tags = day.categories.filter { category ->
                    val title = holidayTitleKey(category, day.title)
                    category in calendar.categories && title !in calendar.hiddenTitles &&
                        holidayDateKey(day.date, title) !in calendar.hiddenDates
                }
                if (tags.isEmpty()) continue
                add(Event(calendarId = -1L, holidayKey = calendar.key, title = day.title,
                    start = day.date.atStartOfDay(), end = day.date.plusDays(1).atStartOfDay(),
                    allDay = true, editable = false, color = calendar.color,
                    reminders = calendar.remindersFor(tags), categories = tags.map(::holidayCategoryLabel)))
            }
        }
    }
}
