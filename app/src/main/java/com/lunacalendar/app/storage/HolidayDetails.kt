package com.lunacalendar.app.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import com.lunacalendar.app.model.HolidayId
import com.lunacalendar.app.model.holidayId
import com.lunacalendar.app.model.holidayReminderIssue
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import java.time.LocalDate
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

// Personal holiday details belong to one date, independently of the visible
// calendars. No reminder override means inherit. An empty list means silent.
internal data class HolidayDetailsRecord(
    val location: String = "",
    val url: String = "",
    val notes: String = "",
    val attachments: List<Attachment> = emptyList(),
    val reminders: List<Int>? = null,
)

private fun Event.record() = HolidayDetailsRecord(location, url, notes, attachments,
    reminders.takeIf { holidayDefaults != null })

private val files = ListSerializer(Attachment.serializer())

internal class HolidayDetails(context: Context) :
    SQLiteOpenHelper(context, context.noBackupFilesDir.resolve("holiday-details.db").absolutePath, null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE details (
            day INTEGER NOT NULL, country TEXT NOT NULL, title TEXT NOT NULL,
            location TEXT NOT NULL, url TEXT NOT NULL, notes TEXT NOT NULL,
            files TEXT NOT NULL, reminders TEXT,
            PRIMARY KEY(day,country,title))""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unsupported database version")

    fun hasReminders(countries: Set<String>, since: LocalDate): Boolean {
        if (countries.isEmpty()) return false
        return readableDatabase.rawQuery(
            "SELECT DISTINCT country FROM details WHERE day >= ? AND reminders IS NOT NULL AND reminders != '[]'",
            arrayOf(since.toEpochDay().toString())
        ).use { rows ->
            while (rows.moveToNext()) if (rows.getString(0) in countries) return@use true
            false
        }
    }

    fun countries(): Set<String> = buildSet {
        readableDatabase.rawQuery("SELECT DISTINCT country FROM details ORDER BY country", null).use { rows ->
            while (rows.moveToNext()) add(rows.getString(0))
        }
    }

    fun export(countries: Set<String>): Map<HolidayId, HolidayDetailsRecord> {
        require(countries.isNotEmpty())
        val marks = countries.joinToString(",") { "?" }
        return readableDatabase.records("country IN ($marks) ORDER BY country,day,title", countries.toTypedArray(), false)
    }

    fun attachmentIds(): Set<String> = buildSet {
        readableDatabase.rawQuery("SELECT files FROM details WHERE files != '[]'", null).use { rows ->
            while (rows.moveToNext()) Json.decodeFromString(files, rows.getString(0)).forEach { add(it.id) }
        }
    }

    fun read(window: DateWindow, remindersOnly: Boolean): Map<HolidayId, HolidayDetailsRecord> {
        val start = window.from.toEpochDay().toString()
        val end = window.until.toEpochDay().toString()
        return readableDatabase.records("day >= ? AND day < ?", arrayOf(start, end), remindersOnly)
    }

    private fun SQLiteDatabase.records(where: String, args: Array<String>, remindersOnly: Boolean) = buildMap {
        val fields = if (remindersOnly) "" else ",location,url,notes,files"
        val onlyOverrides = if (remindersOnly) " AND reminders IS NOT NULL" else ""
        rawQuery("SELECT country,day,title,reminders$fields FROM details WHERE $where$onlyOverrides", args).use { rows ->
            while (rows.moveToNext()) {
                val id = HolidayId(rows.getString(0), LocalDate.ofEpochDay(rows.getLong(1)), rows.getString(2))
                val times = if (rows.isNull(3)) null else Json.decodeFromString<List<Int>>(rows.getString(3))
                put(id, if (remindersOnly) HolidayDetailsRecord(reminders = times)
                    else HolidayDetailsRecord(rows.getString(4), rows.getString(5), rows.getString(6),
                        Json.decodeFromString(files, rows.getString(7)), times))
            }
        }
    }

    fun save(original: Event, draft: Event) {
        val id = original.holidayId
        require(draft.holidayId == id && original.holidayKey == draft.holidayKey && draft.allDay)
        require(holidayReminderIssue(draft.reminders, emptyMap(), emptySet()) == null)
        writableDatabase.transaction {
            check(lookup(id) == original.record()) { "Holiday details changed" }
            write(id, draft.record())
        }
    }

    data class Change(val id: HolidayId, val before: HolidayDetailsRecord, val after: HolidayDetailsRecord)

    // Conflicts are checked at commit time. A restore that omits files must not remove local attachments.
    fun restore(events: List<Event>, replace: Boolean, store: (Attachment) -> Attachment): List<Change> =
        writableDatabase.transaction {
            events.mapNotNull { event ->
                val id = event.holidayId
                val before = lookup(id)
                if (!replace && before != HolidayDetailsRecord()) return@mapNotNull null
                val incoming = event.record()
                if (incoming == HolidayDetailsRecord()) return@mapNotNull null
                val record = incoming.copy(attachments = incoming.attachments.map(store).ifEmpty { before.attachments })
                write(id, record)
                Change(id, before, record)
            }
        }

    fun undo(changes: List<Change>) = writableDatabase.transaction {
        for ((id, before, after) in changes) {
            check(lookup(id) == after)
            write(id, before)
        }
    }

    private fun HolidayId.args() = arrayOf(day.toEpochDay().toString(), country, title)

    private fun SQLiteDatabase.lookup(id: HolidayId) =
        records("day=? AND country=? AND title=?", id.args(), false)[id] ?: HolidayDetailsRecord()

    private fun SQLiteDatabase.write(id: HolidayId, record: HolidayDetailsRecord) {
        require(holidayReminderIssue(record.reminders.orEmpty(), emptyMap(), emptySet()) == null)
        val attachments = Json.encodeToString(files, record.attachments)
        require(listOf(record.location, record.url, record.notes, attachments).sumOf { it.toByteArray().size.toLong() } <= 1_048_576)
        if (record == HolidayDetailsRecord()) delete("details", "day=? AND country=? AND title=?", id.args())
        else replaceOrThrow("details", null, ContentValues().apply {
            put("country", id.country)
            put("day", id.day.toEpochDay())
            put("title", id.title)
            put("location", record.location)
            put("url", record.url)
            put("notes", record.notes)
            put("files", attachments)
            put("reminders", record.reminders?.let { Json.encodeToString(it) })
        })
    }
}
