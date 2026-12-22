package com.lunacalendar.app.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import com.lunacalendar.core.MAX_BACKUP_EVENTS
import com.lunacalendar.core.PRIVATE_CALENDAR_ID
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.occurrences
import com.lunacalendar.core.validCategoryLabels
import com.lunacalendar.core.validateForExchange
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.json.Json
import org.json.JSONArray

// App-only records are available independently of calendar permission and vault state.
// Expose negative calendar IDs, keeping SQLite's monotonically increasing positive keys.
class PrivateCalendars(context: Context) :
    SQLiteOpenHelper(context, context.noBackupFilesDir.resolve("private.db").absolutePath, null, 1) {
    private val attachments = AttachmentStore(context)
    // Event.zoneId defaults to the current device zone. Persist it even when it matches today.
    private val json = Json { encodeDefaults = true }

    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE calendars (
            id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, color INTEGER NOT NULL)""")
        db.execSQL("INSERT INTO calendars(id,name,color) VALUES (?,?,?)",
            arrayOf<Any>(-PRIVATE_CALENDAR_ID, "Personal", 0xff3974c1.toInt()))
        // IDs and categories can change in bulk without rewriting the rest of a series.
        // Limit a single row to the backup record size, below Android's cursor window.
        db.execSQL("""CREATE TABLE events (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            calendar INTEGER NOT NULL REFERENCES calendars(id) ON DELETE CASCADE,
            first_day INTEGER NOT NULL, last_day INTEGER NOT NULL, has_reminders INTEGER NOT NULL,
            tags TEXT NOT NULL, payload TEXT NOT NULL,
            CHECK (length(CAST(tags AS BLOB)) + length(CAST(payload AS BLOB)) <= 1048576))""")
        db.execSQL("CREATE INDEX by_calendar ON events(calendar)")
        db.execSQL("CREATE INDEX by_end ON events(last_day)")
        db.execSQL("""CREATE TABLE files (
            id TEXT PRIMARY KEY NOT NULL, event INTEGER NOT NULL REFERENCES events(id) ON DELETE CASCADE)""")
        db.execSQL("CREATE INDEX by_event ON files(event)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unsupported database version")

    private fun SQLiteDatabase.calendarKey(id: Long, expectedName: String? = null): Array<String> {
        require(id <= PRIVATE_CALENDAR_ID)
        val key = arrayOf((-id).toString())
        rawQuery("SELECT name FROM calendars WHERE id=?", key).use {
            require(it.moveToFirst())
            if (expectedName != null) check(it.getString(0) == expectedName)
        }
        return key
    }

    private fun tags(value: String): List<String> = JSONArray(value).let { List(it.length(), it::getString) }

    @Synchronized
    fun calendars(): List<DeviceCalendar> {
        val counts = mutableMapOf<Long, MutableMap<String, Int>>()
        val sizes = mutableMapOf<Long, Int>()
        val db = readableDatabase
        db.rawQuery("SELECT calendar,tags,COUNT(*) FROM events GROUP BY calendar,tags", null).use { rows ->
            while (rows.moveToNext()) {
                val id = -rows.getLong(0)
                val count = rows.getInt(2)
                sizes[id] = sizes.getOrDefault(id, 0) + count
                val calendar = counts.getOrPut(id) { mutableMapOf() }
                for (label in tags(rows.getString(1)).ifEmpty { listOf("") }) {
                    calendar[label] = calendar.getOrDefault(label, 0) + count
                }
            }
        }
        return db.rawQuery("SELECT id,name,color FROM calendars ORDER BY id", null).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val id = -rows.getLong(0)
                    add(DeviceCalendar(id, rows.getString(1), true, rows.getInt(2),
                        imported = id != PRIVATE_CALENDAR_ID, eventCount = sizes[id] ?: 0,
                        categoryCounts = counts[id]?.takeIf { it.keys.any(String::isNotEmpty) }.orEmpty()))
                }
            }
        }
    }

    private inline fun SQLiteDatabase.forEachEvent(where: String, args: Array<String>, read: (Event) -> Unit) {
        rawQuery("SELECT id,calendar,tags,payload FROM events WHERE $where ORDER BY id", args).use { rows ->
            while (rows.moveToNext()) {
                val event = json.decodeFromString(Event.serializer(), rows.getString(3))
                read(event.copy(id = rows.getLong(0), calendarId = -rows.getLong(1), categories = tags(rows.getString(2))))
            }
        }
    }

    @Synchronized
    fun event(id: Long): Event? {
        require(id > 0)
        readableDatabase.forEachEvent("id=?", arrayOf(id.toString())) { return it }
        return null
    }

    @Synchronized
    fun occurrences(from: LocalDate, until: LocalDate, zone: ZoneId): List<Event> {
        val window = DateWindow(from, until)
        // The index is in series-local days. Allow for zone changes before exact expansion.
        val bounds = arrayOf((until.toEpochDay() + 2).toString(), (from.toEpochDay() - 2).toString())
        val result = mutableListOf<Event>()
        readableDatabase.forEachEvent("first_day < ? AND last_day >= ?", bounds) {
            result.addAll(it.occurrences(window, zone))
        }
        return result.sortedBy(Event::start)
    }

    @Synchronized
    fun eventsWithReminders(): List<Event> = buildList {
        readableDatabase.forEachEvent("has_reminders=1", emptyArray()) { add(it) }
    }

    @Synchronized
    fun exportEvents(id: Long): List<Event> = buildList {
        val db = readableDatabase
        db.forEachEvent("calendar=?", db.calendarKey(id)) {
            if (size == MAX_BACKUP_EVENTS) {
                throw UnsupportedCalendarExportException("Calendar exceeds $MAX_BACKUP_EVENTS events")
            }
            add(it)
        }
    }

    @Synchronized
    internal fun attachmentIds(): Set<String> = buildSet {
        readableDatabase.rawQuery("SELECT id FROM files", null).use { rows ->
            while (rows.moveToNext()) add(rows.getString(0))
        }
    }

    private fun SQLiteDatabase.write(event: Event): Event {
        require(event.isPrivate && event.id >= 0 && event.importId == null)
        event.validateForExchange()
        val first = event.firstDay.toEpochDay()
        val last = event.lastDay.toEpochDay()
        val values = ContentValues().apply {
            put("calendar", -event.calendarId)
            put("first_day", first)
            put("last_day", if (event.repeat == Repeat.NONE) last
                else event.repeatUntil?.let { it.toEpochDay() + last - first } ?: Long.MAX_VALUE)
            put("has_reminders", event.reminders.isNotEmpty())
            put("tags", JSONArray(event.categories).toString())
            val payload = event.copy(id = 0, calendarId = PRIVATE_CALENDAR_ID, categories = emptyList())
            put("payload", json.encodeToString(Event.serializer(), payload))
        }
        val id = if (event.id == 0L) insertOrThrow("events", null, values) else {
            val key = arrayOf(event.id.toString())
            check(update("events", values, "id=?", key) == 1)
            delete("files", "event=?", key)
            event.id
        }
        for (file in event.attachments) {
            require(UUID.fromString(file.id).toString() == file.id && file.key.isNotEmpty())
            execSQL("INSERT INTO files(id,event) VALUES (?,?)", arrayOf<Any>(file.id, id))
        }
        return event.copy(id = id)
    }

    private fun checkOriginal(id: Long, original: Event?) {
        val current = checkNotNull(event(id))
        check(original == null || current == original)
    }

    @Synchronized
    fun save(event: Event, original: Event? = null): Event = writableDatabase.transaction {
        if (event.id == 0L) require(original == null) else checkOriginal(event.id, original)
        write(event)
    }

    @Synchronized
    fun delete(id: Long, original: Event? = null) {
        writableDatabase.transaction {
            checkOriginal(id, original)
            check(delete("events", "id=?", arrayOf(id.toString())) == 1)
        }
    }

    @Synchronized
    fun replaceSeries(original: Event, replacements: List<Event>): List<Event> = writableDatabase.transaction {
        require(original.repeat != Repeat.NONE && replacements.size <= 2)
        checkOriginal(original.id, original)
        if (replacements.isEmpty()) check(delete("events", "id=?", arrayOf(original.id.toString())) == 1)
        replacements.mapIndexed { index, event ->
            require(event.calendarId == original.calendarId && event.id == (if (index == 0) original.id else 0L))
            write(event)
        }
    }

    @Synchronized
    fun importCalendar(name: String, color: Int, events: List<Event>): Long = writableDatabase.transaction {
        require(name.isNotBlank() && events.size <= MAX_BACKUP_EVENTS)
        val values = ContentValues().apply { put("name", name); put("color", color) }
        val id = -insertOrThrow("calendars", null, values)
        for (event in events) {
            require(event.calendarId == -1L && event.id == 0L && event.importId == null)
            write(event.copy(calendarId = id))
        }
        id
    }

    @Synchronized
    internal fun insertConvertedEvents(
        events: List<Event>, expectedCalendar: DeviceCalendar? = null,
    ): List<Event> = writableDatabase.transaction {
        require(events.isNotEmpty())
        val id = events.first().calendarId
        require(expectedCalendar == null || expectedCalendar.id == id)
        calendarKey(id, expectedCalendar?.name)
        events.map { event ->
            require(event.id == 0L && event.calendarId == id)
            write(event)
        }
    }

    // A stale row vetoes the entire rollback, including any earlier chunks.
    // File cleanup belongs to the conversion coordinator after rollback succeeds.
    @Synchronized
    internal fun undoConvertedEvents(expected: List<Event>) {
        require(expected.isNotEmpty() && expected.all { it.calendarId == expected.first().calendarId })
        writableDatabase.transaction {
            for (chunk in expected.chunked(500)) {
                val byId = chunk.associateBy(Event::id)
                val clause = "id IN (" + chunk.joinToString(",") { "?" } + ")"
                val args = chunk.map { it.id.toString() }.toTypedArray()
                forEachEvent(clause, args) { check(byId[it.id] == it) }
                check(delete("events", clause, args) == chunk.size)
            }
        }
    }

    // Remove exactly the snapshot the user approved. The coordinator owns file
    // cleanup after both stores commit. Keep the built-in calendar in place.
    @Synchronized
    internal fun removeConvertedCalendar(id: Long, expected: List<Event>, removeSource: Boolean) {
        require(!removeSource || id < PRIVATE_CALENDAR_ID)
        writableDatabase.transaction {
            val key = calendarKey(id)
            check(exportEvents(id) == expected)
            if (removeSource) check(delete("calendars", "id=?", key) == 1)
            else check(delete("events", "calendar=?", key) == expected.size)
        }
    }

    @Synchronized
    fun renameCalendar(id: Long, name: String) {
        val label = name.trim()
        require(label.length in 1..120 && label.none(Char::isISOControl))
        val db = writableDatabase
        val values = ContentValues().apply { put("name", label) }
        check(db.update("calendars", values, "id=?", db.calendarKey(id)) == 1)
    }

    @Synchronized
    fun deleteImportedCalendar(id: Long) {
        require(id < PRIVATE_CALENDAR_ID)
        val files = writableDatabase.transaction {
            val key = calendarKey(id)
            val removed = buildList { forEachEvent("calendar=?", key) { addAll(it.attachments) } }
            check(delete("calendars", "id=?", key) == 1)
            removed
        }
        files.forEach(attachments::remove)
    }

    @Synchronized
    internal fun categorySnapshot(id: Long): Map<Long, List<String>> = buildMap {
        val db = readableDatabase
        db.rawQuery("SELECT id,tags FROM events WHERE calendar=?", db.calendarKey(id)).use { rows ->
            while (rows.moveToNext()) put(rows.getLong(0), tags(rows.getString(1)))
        }
    }

    @Synchronized
    internal fun editCategories(id: Long, expected: Map<Long, List<String>>, changes: Map<Long, List<String>>) {
        writableDatabase.transaction {
            check(categorySnapshot(id) == expected)
            for ((event, labels) in changes) {
                require(event in expected && labels.validCategoryLabels())
                val values = ContentValues().apply { put("tags", JSONArray(labels).toString()) }
                check(update("events", values, "id=? AND calendar=?",
                    arrayOf(event.toString(), (-id).toString())) == 1)
            }
        }
    }

    @Synchronized
    fun mergeEventCount(id: Long): Int {
        val db = readableDatabase
        return db.rawQuery("SELECT COUNT(*) FROM events WHERE calendar=?", db.calendarKey(id)).use {
            check(it.moveToFirst())
            it.getInt(0)
        }
    }

    @Synchronized
    fun mergeCalendars(
        sourceId: Long, destinationId: Long, removeSource: Boolean, expectedCount: Int? = null,
    ): Set<Long> = writableDatabase.transaction {
        require(sourceId != destinationId && (!removeSource || sourceId != PRIVATE_CALENDAR_ID))
        val source = calendarKey(sourceId)
        calendarKey(destinationId)
        val ids = rawQuery("SELECT id FROM events WHERE calendar=?", source).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.getLong(0)) }
        }
        if (ids.isEmpty() || (expectedCount != null && expectedCount != ids.size)) {
            throw UnsupportedCalendarMergeException("Calendar changed. Review the events again.")
        }
        val values = ContentValues().apply { put("calendar", -destinationId) }
        check(update("events", values, "calendar=?", source) == ids.size)
        if (removeSource) check(delete("calendars", "id=?", source) == 1)
        ids
    }
}
