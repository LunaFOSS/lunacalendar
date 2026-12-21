package com.lunacalendar.app.storage

import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.core.database.sqlite.transaction
import com.lunacalendar.core.Event
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*

// Expose provider joins and SQL selections. Tests supply the expanded instance rows.
internal class CalendarFixture : ContentProvider() {
    lateinit var db: SQLiteDatabase
    lateinit var lastBatch: List<Uri>
    val batches = mutableListOf<Int>()
    var failAfterBatch: Int? = null
    var failInsertReply = false
    var denyReminders = false
    var denyAccountQueries = false
    var beforeCalendarDelete: (() -> Unit)? = null
    var beforeBatch: (() -> Unit)? = null

    override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<android.content.ContentProviderResult> {
        beforeBatch?.invoke()
        return db.transaction { super@CalendarFixture.applyBatch(operations) }.also {
            lastBatch = operations.map { it.uri }
            batches.add(operations.size)
            if (batches.size == failAfterBatch) error("Lost provider reply")
        }
    }

    override fun onCreate(): Boolean {
        db = SQLiteDatabase.create(null)
        db.execSQL("""CREATE TABLE calendars (_id INTEGER PRIMARY KEY, account_name, account_type,
            name, calendar_displayName, calendar_color, calendar_access_level INTEGER, ownerAccount,
            calendar_timezone, visible, sync_events INTEGER DEFAULT 1, allowedReminders, maxReminders,
            allowedAvailability, cal_sync10 TEXT, deleted INTEGER DEFAULT 0)""")
        db.execSQL("""CREATE TABLE events (_id INTEGER PRIMARY KEY, calendar_id INTEGER, title, dtstart,
            dtend, allDay, eventTimezone, eventEndTimezone, duration, rrule, exrule, rdate, exdate,
            original_id, original_sync_id, originalInstanceTime, eventStatus, eventLocation, description,
            eventColor INTEGER, eventColor_index TEXT, availability INTEGER, accessLevel INTEGER,
            hasExtendedProperties INTEGER, customAppPackage TEXT, customAppUri TEXT, deleted INTEGER DEFAULT 0)""")
        db.execSQL("CREATE TABLE attendees (_id INTEGER PRIMARY KEY, event_id INTEGER)")
        db.execSQL("CREATE TABLE reminders (_id INTEGER PRIMARY KEY, event_id INTEGER, minutes, method)")
        db.execSQL("CREATE TABLE instances (event_id INTEGER, begin INTEGER, end INTEGER)")
        db.execSQL("""CREATE TRIGGER delete_calendar AFTER DELETE ON calendars BEGIN
            DELETE FROM events WHERE calendar_id=OLD._id;
        END""")
        db.execSQL("""CREATE TRIGGER delete_event AFTER DELETE ON events BEGIN
            DELETE FROM reminders WHERE event_id=OLD._id;
            DELETE FROM attendees WHERE event_id=OLD._id;
            DELETE FROM instances WHERE event_id=OLD._id;
        END""")
        db.execSQL("""CREATE VIEW event_rows AS SELECT e.*, c.account_type, c.calendar_access_level,
            EXISTS(SELECT * FROM reminders WHERE event_id=e._id) AS hasAlarm
            FROM events e JOIN calendars c ON c._id=e.calendar_id""")
        return true
    }

    fun accountCalendar(
        name: String = "Work", type: String = "com.example", access: Int = Calendars.CAL_ACCESS_OWNER,
    ): Long = db.insertOrThrow("calendars", null, ContentValues().apply {
        put(Calendars.CALENDAR_DISPLAY_NAME, name)
        put(Calendars.ACCOUNT_TYPE, type)
        put(Calendars.CALENDAR_ACCESS_LEVEL, access)
        put(Calendars.CALENDAR_COLOR, 0xff3974c1.toInt())
        put(Calendars.VISIBLE, 1)
    })

    fun accountEvent(calendarId: Long, event: Event): Long {
        val values = event.providerValues(null).apply { put(Events.CALENDAR_ID, calendarId) }
        val id = db.insertOrThrow("events", null, values)
        val zone = if (event.allDay) ZoneOffset.UTC else ZoneId.of(event.zoneId)
        instance(id, event.start.atZone(zone).toInstant().toEpochMilli(), event.end.atZone(zone).toInstant().toEpochMilli())
        for (offset in event.reminders) {
            db.execSQL("INSERT INTO reminders (event_id, minutes, method) VALUES (?, ?, ?)",
                arrayOf<Any>(id, offset, CalendarContract.Reminders.METHOD_ALERT))
        }
        return id
    }

    fun instance(id: Long, start: Long, end: Long) {
        db.execSQL("INSERT INTO instances VALUES (?, ?, ?)", arrayOf(id, start, end))
    }

    override fun getType(uri: Uri): String? = null
    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?,
    ): Cursor {
        if (denyAccountQueries && selection?.contains("${Calendars.ACCOUNT_TYPE} <> ?") == true)
            throw SecurityException("Account calendars unavailable")
        if (denyReminders && uri.pathSegments.first() == "reminders") throw SecurityException("No reminders")
        val table = when (uri.pathSegments.first()) {
            "events" -> "event_rows"
            "instances" -> {
                val (start, end) = uri.pathSegments.takeLast(2).map(String::toLong)
                "event_rows JOIN instances ON _id=event_id AND begin <= $end AND end >= $start"
            }
            else -> uri.pathSegments.first()
        }
        return db.query(table, projection, selection, selectionArgs, null, null, sortOrder)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        if (uri.path == Calendars.CONTENT_URI.path) {
            assertEquals("true", uri.getQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER))
            assertEquals(CalendarContract.ACCOUNT_TYPE_LOCAL, uri.getQueryParameter(Calendars.ACCOUNT_TYPE))
            assertEquals(uri.getQueryParameter(Calendars.ACCOUNT_NAME), values?.get(Calendars.ACCOUNT_NAME))
        }
        val id = db.insertOrThrow(uri.pathSegments.first(), null, values)
        if (failInsertReply && uri.path == Calendars.CONTENT_URI.path) error("Lost insert reply")
        return ContentUris.withAppendedId(uri, id)
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) =
        db.update(uri.pathSegments.first(), values, selection, args)

    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int {
        if (uri.path == Calendars.CONTENT_URI.path) {
            assertEquals("true", uri.getQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER))
            assertEquals(CalendarContract.ACCOUNT_TYPE_LOCAL, uri.getQueryParameter(Calendars.ACCOUNT_TYPE))
            beforeCalendarDelete?.invoke()
        }
        return db.delete(uri.pathSegments.first(), selection, args)
    }
}
