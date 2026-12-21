package com.lunacalendar.app.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.provider.CalendarContract.Events
import androidx.core.database.sqlite.transaction
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.json.JSONArray

// Android's Calendar Provider has no general fields for these properties.
// Only provider-backed events can enter this database. Encrypted events carry all details in the vault.
internal class EventDetails(context: Context) :
    SQLiteOpenHelper(context, context.noBackupFilesDir.resolve("details.db").absolutePath, null, 2) {
    private val store = AttachmentStore(context)
    private val resolver = context.contentResolver
    private val files = ListSerializer(Attachment.serializer())
    private var counts: Map<Long, Map<String, Int>>? = null
    private var countedCalendars: Set<Long>? = null
    @Volatile private var staleCounts = false
    private var pending = true

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE details (
            calendar INTEGER NOT NULL, event INTEGER NOT NULL, url TEXT NOT NULL, tags TEXT NOT NULL,
            files TEXT NOT NULL, moving_to INTEGER, PRIMARY KEY (calendar, event))""")
        db.execSQL("CREATE INDEX by_event ON details(event)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unsupported database version")

    // The provider and the app database cannot share a transaction. Stage only a destination
    // ID before the provider batch. The original file references remain intact on rollback.
    @Synchronized
    fun move(source: Long, destination: Long, ids: Set<Long>, commit: () -> Unit) {
        recoverMove()
        writableDatabase.transaction {
            for (chunk in ids.chunked(350)) {
                val selected = "event IN (${chunk.joinToString(",")})"
                rawQuery("SELECT 1 FROM details WHERE calendar=? AND $selected LIMIT 1",
                    arrayOf(destination.toString())).use { check(!it.moveToFirst()) }
                execSQL("UPDATE details SET moving_to=? WHERE calendar=? AND $selected", arrayOf(destination, source))
            }
        }
        pending = true
        commit()
        writableDatabase.execSQL("UPDATE details SET calendar=moving_to,moving_to=NULL WHERE moving_to IS NOT NULL")
        counts = null
        pending = false
    }

    // On a lost provider connection or process restart, only adopt rows that actually moved.
    private fun recoverMove() {
        if (!pending) return
        val staged = readableDatabase.rawQuery("SELECT event,moving_to FROM details WHERE moving_to IS NOT NULL", null)
            .use { rows -> buildMap { while (rows.moveToNext()) put(rows.getLong(0), rows.getLong(1)) } }
        if (staged.isNotEmpty()) {
            val moved = mutableListOf<Long>()
            for (chunk in staged.keys.chunked(350)) {
                checkNotNull(resolver.query(Events.CONTENT_URI, arrayOf(Events._ID, Events.CALENDAR_ID),
                    "${Events._ID} IN (${chunk.joinToString(",")})", null, null)).use { rows ->
                    while (rows.moveToNext()) {
                        val id = rows.long(Events._ID)
                        if (rows.long(Events.CALENDAR_ID) == staged[id]) moved.add(id)
                    }
                }
            }
            writableDatabase.transaction {
                for (chunk in moved.chunked(350)) execSQL("UPDATE details SET calendar=moving_to " +
                    "WHERE moving_to IS NOT NULL AND event IN (${chunk.joinToString(",")})")
                execSQL("UPDATE details SET moving_to=NULL WHERE moving_to IS NOT NULL")
            }
            counts = null
        }
        pending = false
    }

    private fun tags(text: String): List<String> = JSONArray(text).let { List(it.length(), it::getString) }

    @Synchronized
    fun categorySnapshot(calendar: Long, ids: Set<Long>): Map<Long, List<String>> {
        recoverMove()
        // Events created by another app may not have a details row. Conversely, the provider
        // may already have removed events that used to have one.
        return buildMap {
            ids.forEach { put(it, emptyList()) }
            readableDatabase.rawQuery("SELECT event,tags FROM details WHERE calendar=?",
                arrayOf(calendar.toString())).use { rows ->
                while (rows.moveToNext()) {
                    val id = rows.getLong(0)
                    if (id in ids) put(id, tags(rows.getString(1)))
                }
            }
        }
    }

    @Synchronized
    fun editCategories(
        calendar: Long, expected: Map<Long, List<String>>, changes: Map<Long, List<String>>,
        liveIds: () -> Set<Long>,
    ) {
        recoverMove()
        writableDatabase.transaction {
            val ids = liveIds()
            check(categorySnapshot(calendar, ids) == expected)
            for ((id, labels) in changes) {
                if (labels == expected[id]) continue
                val values = ContentValues().apply { put("tags", JSONArray(labels).toString()) }
                if (update("details", values, "calendar=? AND event=?",
                        arrayOf(calendar.toString(), id.toString())) == 0) {
                    values.put("calendar", calendar)
                    values.put("event", id)
                    values.put("url", "")
                    values.put("files", "[]")
                    insertOrThrow("details", null, values)
                }
            }
            // The provider is a separate database. Abort if membership or access changed
            // while the category changes were being written.
            check(liveIds() == ids)
        }
        counts = null
    }

    @Synchronized
    fun attachmentIds(): Set<String> = buildSet {
        readableDatabase.rawQuery("SELECT files FROM details", null).use { rows ->
            while (rows.moveToNext()) {
                Json.decodeFromString(files, rows.getString(0)).mapTo(this, Attachment::id)
            }
        }
    }

    // Called on the main thread. Never contend with an in-progress provider transaction.
    fun invalidateCategoryCounts() {
        staleCounts = true
    }

    @Synchronized
    fun categoryCounts(active: Set<Long>? = null): Map<Long, Map<String, Int>> {
        recoverMove()
        if (!staleCounts && countedCalendars == active) counts?.let { return it }
        staleCounts = false
        counts = null
        // Only calendars with at least one label need controls. Count the same live
        // rows as the editor, including untagged events created outside the app.
        val tagged = readableDatabase.rawQuery("SELECT DISTINCT calendar FROM details WHERE tags != '[]'", null)
            .use { rows -> buildList { while (rows.moveToNext()) add(rows.getLong(0)) } }
        val result = tagged.filter { active == null || it in active }.associateWith { calendar ->
            categorySnapshot(calendar, resolver.storedEventIds(calendar)).values.asSequence()
                .flatMap { it.ifEmpty { listOf("") } }.groupingBy { it }.eachCount()
        }
        countedCalendars = active
        return result.filterValues { row -> row.keys.any(String::isNotEmpty) }.also { counts = it }
    }

    private data class Fields(val url: String, val categories: List<String>, val attachments: List<Attachment>)

    @Synchronized
    fun enrich(events: List<Event>): List<Event> {
        if (events.isEmpty()) return events
        recoverMove()
        val values = mutableMapOf<Pair<Long, Long>, Fields>()
        for (ids in events.map { it.id }.distinct().chunked(400)) {
            val query = "SELECT calendar,event,url,tags,files FROM details WHERE event IN (${ids.joinToString { "?" }})"
            readableDatabase.rawQuery(query, ids.map { it.toString() }.toTypedArray()).use { rows ->
                while (rows.moveToNext()) {
                    values[rows.getLong(0) to rows.getLong(1)] = Fields(rows.getString(2), tags(rows.getString(3)),
                        Json.decodeFromString(files, rows.getString(4)))
                }
            }
        }
        return events.map { event ->
            val fields = values[event.calendarId to event.id] ?: return@map event
            event.copy(url = fields.url, categories = fields.categories, attachments = fields.attachments)
        }
    }

    @Synchronized
    fun save(events: List<Event>) {
        recoverMove()
        writableDatabase.transaction {
            for (event in events) {
                require(event.calendarId > 0 && event.id > 0)
                saveDetails(event, event.id)
            }
        }
        counts = null
    }

    private fun SQLiteDatabase.saveDetails(event: Event, id: Long) {
        val values = ContentValues().apply {
            put("calendar", event.calendarId)
            put("event", id)
            put("url", event.url)
            put("tags", JSONArray(event.categories).toString())
            put("files", Json.encodeToString(files, event.attachments))
        }
        check(insertWithOnConflict("details", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
    }

    private fun SQLiteDatabase.assignInsertedId(calendar: Long, id: Long, placeholder: Long = 0) {
        require(id > 0)
        val values = ContentValues().apply { put("event", id) }
        val args = arrayOf(calendar.toString(), placeholder.toString())
        check(update("details", values, "calendar=? AND event=?", args) == 1)
    }

    // Preflight all local writes before publishing sensitive events in System.
    // Temporary nonpositive IDs exist only inside this transaction.
    @Synchronized
    fun insertConverted(events: List<Event>, insert: () -> List<Long>): List<Event> {
        recoverMove()
        val saved = writableDatabase.transaction {
            events.forEachIndexed { index, event -> saveDetails(event, -index.toLong()) }
            val ids = insert()
            check(ids.size == events.size)
            events.mapIndexed { index, event ->
                assignInsertedId(event.calendarId, ids[index], -index.toLong())
                event.copy(id = ids[index])
            }
        }
        counts = null
        return saved
    }

    // The conversion coordinator owns attachment cleanup after both stores commit.
    @Synchronized
    fun removeConverted(calendar: Long, events: Collection<Long>?, commit: () -> Unit) {
        recoverMove()
        writableDatabase.transaction {
            val args = arrayOf(calendar.toString())
            if (events == null) delete("details", "calendar=?", args)
            else for (chunk in events.chunked(350)) {
                delete("details", "calendar=? AND event IN (${chunk.joinToString(",")})", args)
            }
            commit()
        }
        counts = null
    }

    // Stage both sets of app-only fields before any provider writes. Zero cannot be a
    // provider ID and is visible only inside this transaction. A failed batch rolls it back.
    @Synchronized
    fun replaceSeries(original: Event, replacements: List<Event>, commit: () -> Long?): List<Event> {
        recoverMove()
        val saved = writableDatabase.transaction {
            if (replacements.isEmpty()) {
                delete("details", "calendar=? AND event=?", arrayOf(original.calendarId.toString(), original.id.toString()))
            } else {
                replacements.forEach { saveDetails(it, it.id) }
            }
            val inserted = commit()
            if (replacements.size == 2) {
                val id = checkNotNull(inserted)
                check(id != original.id)
                assignInsertedId(original.calendarId, id)
                listOf(replacements[0], replacements[1].copy(id = id))
            } else replacements
        }
        counts = null
        return saved
    }

    @Synchronized
    fun remove(calendar: Long, event: Long? = null) {
        recoverMove()
        val condition = if (event == null) "calendar=?" else "calendar=? AND event=?"
        val args = listOfNotNull(calendar.toString(), event?.toString()).toTypedArray()
        val removed = readableDatabase.query("details", arrayOf("files"), condition, args, null, null, null).use { rows ->
            buildList { while (rows.moveToNext()) addAll(Json.decodeFromString(files, rows.getString(0))) }
        }
        writableDatabase.delete("details", condition, args)
        removed.forEach(store::remove)
        counts = null
    }
}
