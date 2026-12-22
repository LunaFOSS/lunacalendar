package com.lunacalendar.app.storage

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.OperationApplicationException
import android.database.Cursor
import android.database.DatabaseUtils
import android.net.Uri
import android.os.Parcel
import android.provider.CalendarContract
import android.provider.CalendarContract.ACCOUNT_TYPE_LOCAL
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import com.lunacalendar.app.model.reminderKey
import com.lunacalendar.core.Event
import com.lunacalendar.core.MAX_BACKUP_EVENTS
import com.lunacalendar.core.MAX_REMINDERS
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.validCategoryLabels
import com.lunacalendar.core.validateForExchange
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

// Android all-day events use UTC midnight. Other wall times need the app's local time zone.
internal fun Event.needsLocalReminders(limit: Int): Boolean =
    reminders.size > limit || (allDay && reminders.any { it % 1440 != 0 })

data class DeviceCalendar(
    val id: Long,
    val name: String,
    val writable: Boolean,
    val color: Int,
    val maxReminders: Int = MAX_REMINDERS,
    internal val managed: Boolean = false,
    val imported: Boolean = false,
    val categoryCounts: Map<String, Int> = emptyMap(),
    val eventCount: Int? = null,
    val isAccount: Boolean = false,
) {
    val isPrivate get() = id <= com.lunacalendar.core.PRIVATE_CALENDAR_ID
}

class UnsupportedCalendarExportException(message: String) : IllegalArgumentException(message)
class UnsupportedCalendarMergeException(message: String) : IllegalArgumentException(message)
internal class ProviderConversionUncertainException(cause: Exception) :
    IllegalStateException("Could not verify the move. Check both calendars.", cause)

class SystemCalendars(context: Context) {
    private val resolver = context.contentResolver
    private val account = context.packageName
    private val details = EventDetails(context)

    internal fun attachmentIds(): Set<String> = details.attachmentIds()

    internal fun invalidateCategoryCounts() = details.invalidateCategoryCounts()

    @Synchronized
    fun calendars(): List<DeviceCalendar> = query(
        Calendars.CONTENT_URI,
        arrayOf(
            Calendars._ID, Calendars.ACCOUNT_NAME, Calendars.CALENDAR_DISPLAY_NAME, Calendars.NAME,
            Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CALENDAR_COLOR,
            Calendars.MAX_REMINDERS, Calendars.ALLOWED_REMINDERS,
            Calendars.OWNER_ACCOUNT, Calendars.CAL_SYNC10,
        ),
        "$activeCalendar AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
        arrayOf(ACCOUNT_TYPE_LOCAL, Calendars.CAL_ACCESS_READ.toString()),
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val methods = rows.text(Calendars.ALLOWED_REMINDERS)
                val alerts = methods.isEmpty() || Reminders.METHOD_ALERT.toString() in methods.split(',')
                val limit = rows.text(Calendars.MAX_REMINDERS).toIntOrNull() ?: MAX_REMINDERS
                val managed = rows.text(Calendars.ACCOUNT_NAME) == account && rows.text(Calendars.OWNER_ACCOUNT) == account
                val imported = managed && rows.long(Calendars.CALENDAR_ACCESS_LEVEL) == Calendars.CAL_ACCESS_OWNER.toLong() &&
                    importToken.matches(rows.text(Calendars.CAL_SYNC10))
                val calendar = DeviceCalendar(
                    id = rows.long(Calendars._ID),
                    name = rows.text(Calendars.CALENDAR_DISPLAY_NAME).ifBlank { rows.text(Calendars.NAME) },
                    writable = rows.long(Calendars.CALENDAR_ACCESS_LEVEL) >= Calendars.CAL_ACCESS_CONTRIBUTOR,
                    color = rows.long(Calendars.CALENDAR_COLOR).toInt(),
                    maxReminders = if (alerts) limit.coerceIn(0, MAX_REMINDERS) else 0,
                    managed = managed,
                    imported = imported,
                )
                add(calendar)
            }
        }
    }.let { calendars ->
        val categories = details.categoryCounts(calendars.mapTo(mutableSetOf()) { it.id })
        calendars.map { calendar ->
            categories[calendar.id]?.let { calendar.copy(categoryCounts = it) } ?: calendar
        }.sortedBy {
            when {
                it.imported -> 2
                it.managed -> 0
                else -> 1
            }
        }
    }

    // A backup can be opened before the first schedule read after granting calendar access.
    @Synchronized
    internal fun calendarsWithDefault(): List<DeviceCalendar> {
        val current = calendars()
        if (current.any { it.writable && !it.imported }) return current
        ensureCalendar()
        return calendars()
    }

    // Keep account calendars on a separate read path. Even an account marked
    // writable by Android must never become a save, export or merge target.
    internal fun accountCalendars(): List<DeviceCalendar> = query(
        Calendars.CONTENT_URI,
        arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.NAME, Calendars.CALENDAR_COLOR),
        "${Calendars.ACCOUNT_TYPE} <> ? AND ${Calendars.DELETED} = 0 AND ${Calendars.SYNC_EVENTS} = 1 " +
            "AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
        arrayOf(ACCOUNT_TYPE_LOCAL, Calendars.CAL_ACCESS_READ.toString()),
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val id = rows.long(Calendars._ID)
                if (id <= 0L) continue
                val name = rows.text(Calendars.CALENDAR_DISPLAY_NAME).ifBlank { rows.text(Calendars.NAME) }
                add(DeviceCalendar(id, name.ifBlank { "Account calendar" }, writable = false,
                    color = rows.long(Calendars.CALENDAR_COLOR).toInt(), isAccount = true))
            }
        }
    }

    @Synchronized
    fun ensureCalendar(): Long {
        var disabled: Long? = null
        query(
            Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.SYNC_EVENTS),
            "${Calendars.ACCOUNT_TYPE} = ? AND ${Calendars.ACCOUNT_NAME} = ? AND ${Calendars.DELETED} = 0 " +
                "AND ${Calendars.OWNER_ACCOUNT} = ? AND ${Calendars.CAL_SYNC10} IS NULL " +
                "AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
            arrayOf(ACCOUNT_TYPE_LOCAL, account, account, Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
        ).use { rows ->
            while (rows.moveToNext()) {
                val id = rows.long(Calendars._ID)
                if (rows.long(Calendars.SYNC_EVENTS) == 1L) return id
                disabled = id
            }
        }
        // Android requires sync-adapter parameters even for accountless LOCAL calendars.
        val uri = managedUri(Calendars.CONTENT_URI)
        disabled?.let { id ->
            val owned = ContentProviderOperation.newAssertQuery(uri)
                .withSelection("${Calendars._ID}=? AND ${Calendars.CAL_SYNC10} IS NULL", arrayOf(id.toString()))
                .withValue(Calendars.ACCOUNT_NAME, account)
                .withValue(Calendars.OWNER_ACCOUNT, account)
                .withValue(Calendars.ACCOUNT_TYPE, ACCOUNT_TYPE_LOCAL)
                .withExpectedCount(1).build()
            val enable = ContentProviderOperation.newUpdate(uri)
                .withSelection("${Calendars._ID}=?", arrayOf(id.toString()))
                .withValue(Calendars.SYNC_EVENTS, 1)
                .withExpectedCount(1).build()
            resolver.applyBatch(CalendarContract.AUTHORITY, arrayListOf(owned, enable))
            return id
        }
        val values = calendarValues("Luna Calendar", 0xff3974c1.toInt())
        return ContentUris.parseId(checkNotNull(resolver.insert(uri, values)))
    }

    private fun calendarValues(name: String, color: Int, token: String? = null) =
        ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, account)
            put(Calendars.ACCOUNT_TYPE, ACCOUNT_TYPE_LOCAL)
            put(Calendars.NAME, token ?: name)
            put(Calendars.CALENDAR_DISPLAY_NAME, name)
            put(Calendars.CALENDAR_COLOR, color)
            put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER)
            put(Calendars.OWNER_ACCOUNT, account)
            put(Calendars.CALENDAR_TIME_ZONE, ZoneId.systemDefault().id)
            if (token != null) put(Calendars.CAL_SYNC10, token)
            put(Calendars.VISIBLE, if (token == null) 1 else 0)
            // This enables instance expansion on the device.
            put(Calendars.SYNC_EVENTS, 1)
            put(Calendars.ALLOWED_REMINDERS, "${Reminders.METHOD_DEFAULT},${Reminders.METHOD_ALERT}")
            put(Calendars.MAX_REMINDERS, MAX_REMINDERS)
            put(Calendars.ALLOWED_AVAILABILITY, "${Events.AVAILABILITY_BUSY},${Events.AVAILABILITY_FREE}")
        }

    @Synchronized
    fun importCalendar(
        name: String,
        color: Int,
        events: List<Event>,
        onLocalReminders: (Map<String, List<Int>>) -> Unit = {},
    ): Long = importCalendar(name, color, events, false, onLocalReminders)

    @Synchronized
    internal fun importConvertedCalendar(
        name: String,
        color: Int,
        events: List<Event>,
        onLocalReminders: (Map<String, List<Int>>) -> Unit = {},
    ): Long = importCalendar(name, color, events, true, onLocalReminders)

    private fun importCalendar(
        name: String,
        color: Int,
        events: List<Event>,
        converting: Boolean,
        onLocalReminders: (Map<String, List<Int>>) -> Unit,
    ): Long {
        require(name.isNotBlank() && events.size <= MAX_BACKUP_EVENTS)
        val drafts = events.map { event ->
            require(event.id == 0L && event.calendarId == -1L && event.importId == null && event.editable)
            event.copy(reminders = event.reminders.toList()).also {
                it.checkReminders(MAX_REMINDERS, minimum = if (it.allDay) -1439 else 0)
            }
        }
        val token = "luna-import-${UUID.randomUUID()}"
        val uri = managedUri(Calendars.CONTENT_URI)
        var inserted: Long? = null
        try {
            val id = ContentUris.parseId(checkNotNull(resolver.insert(uri, calendarValues(name, color, token))))
            check(id > 0)
            inserted = id
            val calendar = DeviceCalendar(id, name, true, color, managed = true, imported = true)
            val expected = if (converting) mutableListOf<Event>() else null
            val local = insertEvents(calendar, token, drafts, expected)
            // The original can only be removed after all assigned IDs, provider
            // fields and app-only details are readable in the new calendar.
            if (expected != null) {
                val stored = exportEvents(id).associateBy(Event::id)
                check(expected.size == drafts.size && expected.all { stored[it.id] == it })
            }
            onLocalReminders(local)
            return id
        } catch (failure: Exception) {
            try {
                // A failed provider reply can still leave the new row behind.
                val id = inserted ?: query(uri, arrayOf(Calendars._ID), ownedImport, importArgs(token)).use { rows ->
                    if (rows.count == 1 && rows.moveToFirst()) rows.long(Calendars._ID) else null
                }
                if (id != null) removeImport(id, token)
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
                if (converting) throw ProviderConversionUncertainException(failure)
            }
            throw failure
        }
    }

    private fun insertEvents(
        calendar: DeviceCalendar, token: String, events: List<Event>, expected: MutableList<Event>?,
    ): Map<String, List<Int>> {
        val id = calendar.id
        val uri = managedUri(Calendars.CONTENT_URI)
        val owned = ContentProviderOperation.newAssertQuery(uri)
            .withSelection("${Calendars._ID} = ? AND $ownedImport AND ${Calendars.SYNC_EVENTS} = 1",
                arrayOf(id.toString(), *importArgs(token)))
            .withValue(Calendars._ID, id)
            .withExpectedCount(1).build()
        val reveal = ContentProviderOperation.newUpdate(uri)
            .withSelection("${Calendars._ID}=?", arrayOf(id.toString()))
            .withValue(Calendars.VISIBLE, 1)
            .withExpectedCount(1).build()
        val local = mutableMapOf<String, List<Int>>()
        calendar.writeBatches(events, owned, reveal) { batch, inserts ->
            val result = resolver.applyBatch(CalendarContract.AUTHORITY, batch)
            details.save(inserts.map { (index, event) ->
                val saved = event.copy(calendarId = id, id = ContentUris.parseId(checkNotNull(result[index].uri)))
                val appAlarms = saved.needsLocalReminders(MAX_REMINDERS)
                if (appAlarms) local[saved.reminderKey] = saved.reminders
                expected?.add(saved.asStored(appAlarms))
                saved
            })
        }
        return local
    }

    private fun DeviceCalendar.writeBatches(
        events: List<Event>, guard: ContentProviderOperation, finish: ContentProviderOperation? = null,
        commit: (ArrayList<ContentProviderOperation>, Map<Int, Event>) -> Unit,
    ) {
        val batch = arrayListOf(guard)
        val inserts = linkedMapOf<Int, Event>()
        val parcel = Parcel.obtain()
        fun append(event: Event) {
            val first = batch.size
            // A mixed set is scheduled together locally so no native alarm can fire a second time.
            val row = if (event.needsLocalReminders(MAX_REMINDERS)) event.copy(reminders = emptyList()) else event
            appendWrite(batch, row, null)
            for (index in first until batch.size) batch[index].writeToParcel(parcel, 0)
        }
        try {
            for (event in events) {
                val first = batch.size
                append(event)
                if (batch.size >= MAX_BATCH_OPS || parcel.dataSize() > MAX_BATCH_BYTES) {
                    // Each reminder refers to the event's index within this batch.
                    require(first > 1)
                    batch.subList(first, batch.size).clear()
                    commit(batch, inserts)
                    inserts.clear()
                    batch.clear()
                    batch.add(guard)
                    parcel.setDataSize(0)
                    parcel.setDataPosition(0)
                    append(event)
                    require(parcel.dataSize() <= MAX_BATCH_BYTES)
                    inserts[1] = event
                } else inserts[first] = event
            }
            if (finish != null) batch.add(finish)
            commit(batch, inserts)
        } finally {
            parcel.recycle()
        }
    }

    @Synchronized
    fun renameCalendar(id: Long, name: String) {
        val label = name.trim()
        require(id > 0 && label.length in 1..120 && label.none(Char::isISOControl))
        val calendar = calendars().first { it.id == id && it.writable }
        // Keep the provider's internal name, import token and calendar ID intact.
        val rename = ContentProviderOperation.newUpdate(calendar.writeUri(Calendars.CONTENT_URI))
            .withSelection("${Calendars._ID}=?", arrayOf(id.toString()))
            .withValue(Calendars.CALENDAR_DISPLAY_NAME, label)
            .withExpectedCount(1).build()
        resolver.applyBatch(CalendarContract.AUTHORITY, arrayListOf(calendar.assertWritable(), rename))
    }

    // Read IDs directly, not expanded instances or editable event projections. Hidden events,
    // exceptions and rules the editor cannot represent must all be included exactly once.
    private fun categoryEventIds(id: Long): Set<Long> {
        require(id > 0)
        query(Calendars.CONTENT_URI, arrayOf(Calendars._ID),
            "${Calendars._ID} = ? AND $activeCalendar AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
            arrayOf(id.toString(), ACCOUNT_TYPE_LOCAL, Calendars.CAL_ACCESS_CONTRIBUTOR.toString())).use {
            check(it.moveToFirst() && it.long(Calendars._ID) == id)
        }
        return resolver.storedEventIds(id)
    }

    @Synchronized
    internal fun categorySnapshot(id: Long): Map<Long, List<String>> =
        details.categorySnapshot(id, categoryEventIds(id))

    @Synchronized
    internal fun editCategories(
        id: Long, expected: Map<Long, List<String>>, changes: Map<Long, List<String>>,
    ) {
        require(id > 0 && changes.keys.all { it > 0 && it in expected })
        val updates = changes.mapValues { (_, tags) -> tags.toList().also { require(it.validCategoryLabels()) } }
        details.editCategories(id, expected, updates) { categoryEventIds(id) }
    }

    @Synchronized
    fun deleteImportedCalendar(id: Long) {
        require(id > 0)
        val token = query(Calendars.CONTENT_URI, arrayOf(Calendars.CAL_SYNC10),
            "${Calendars._ID} = ? AND $ownedCalendar", arrayOf(id.toString(), ACCOUNT_TYPE_LOCAL, account, account)
        ).use { rows ->
            check(rows.moveToFirst())
            rows.text(Calendars.CAL_SYNC10)
        }
        check(importToken.matches(token))
        removeImport(id, token)
    }

    private fun importArgs(token: String) = arrayOf(ACCOUNT_TYPE_LOCAL, account, account, token)

    private fun removeImport(id: Long, token: String) {
        check(resolver.delete(managedUri(Calendars.CONTENT_URI), "${Calendars._ID} = ? AND $ownedImport",
            arrayOf(id.toString(), *importArgs(token))) == 1)
        details.remove(id)
    }

    @Synchronized
    fun mergeEventCount(id: Long): Int {
        require(id > 0)
        return query(Events.CONTENT_URI, arrayOf(Events._ID), storedEventRows,
            arrayOf(id.toString(), ACCOUNT_TYPE_LOCAL)).use { it.count }
    }

    // Only local calendars participate. Change the parent of each provider row in place so
    // even series with exceptions retain their native reminders, attendees and stable IDs.
    @Synchronized
    fun mergeCalendars(
        sourceId: Long, destinationId: Long, removeSource: Boolean, expectedCount: Int? = null,
    ): Set<Long> {
        require(sourceId > 0 && destinationId > 0 && sourceId != destinationId)
        val available = calendars().filter { it.writable }
        val source = available.singleOrNull { it.id == sourceId }
        val target = available.singleOrNull { it.id == destinationId }
        if (source == null || target == null || (removeSource && !source.imported)) {
            throw UnsupportedCalendarMergeException("Calendar unavailable or read only")
        }
        val ids = resolver.storedEventIds(sourceId)
        if (ids.isEmpty()) throw UnsupportedCalendarMergeException("No events to move")
        if (expectedCount != null && expectedCount != ids.size) {
            throw UnsupportedCalendarMergeException("Calendar changed. Review the events again.")
        }
        if (reminders(ids).values.any { it.size > target.maxReminders }) {
            throw UnsupportedCalendarMergeException("The destination supports fewer reminders")
        }
        val batch = arrayListOf(source.assertWritable(), target.assertWritable())
        // Limit SQL statement size without splitting the transaction. IDs are positive
        // provider longs. Bind variables for every ID would exceed Binder limits on large imports.
        val events = source.writeUri(Events.CONTENT_URI)
        for (chunk in ids.chunked(350)) {
            val selected = "${Events._ID} IN (${chunk.joinToString(",")}) AND ${Events.DELETED} = 0"
            fun verify(calendar: Long) = ContentProviderOperation.newAssertQuery(Events.CONTENT_URI)
                .withSelection(selected, null)
                .withValue(Events.CALENDAR_ID, calendar)
                .withExpectedCount(chunk.size).build()
            batch.add(verify(sourceId))
            // Keep the selection stable as AOSP iterates a cursor and updates rows one by one.
            batch.add(ContentProviderOperation.newUpdate(events).withSelection(selected, null)
                .withValue(Events.CALENDAR_ID, destinationId).withExpectedCount(chunk.size).build())
            batch.add(verify(destinationId))
        }
        batch.add(ContentProviderOperation.newAssertQuery(Events.CONTENT_URI)
            .withSelection("${Events.CALENDAR_ID} = ? AND ${Events.DELETED} = 0", arrayOf(sourceId.toString()))
            .withValue(Events.CALENDAR_ID, sourceId).withExpectedCount(0).build())
        if (removeSource) batch.add(deleteOwnedImport(sourceId))
        details.move(sourceId, destinationId, ids) {
            try {
                resolver.applyBatch(CalendarContract.AUTHORITY, batch)
            } catch (failure: Exception) {
                // A lost reply after commit must not report a failed move or strand local files.
                val committed = runCatching {
                    resolver.storedEventIds(destinationId).containsAll(ids) &&
                        (!removeSource || query(Calendars.CONTENT_URI, arrayOf(Calendars._ID),
                            "${Calendars._ID}=?", arrayOf(sourceId.toString())).use { it.count == 0 })
                }.getOrDefault(false)
                if (!committed) throw failure
            }
        }
        return ids
    }

    private fun deleteOwnedImport(id: Long): ContentProviderOperation {
        val token = query(Calendars.CONTENT_URI, arrayOf(Calendars.CAL_SYNC10),
            "${Calendars._ID} = ? AND $ownedCalendar",
            arrayOf(id.toString(), ACCOUNT_TYPE_LOCAL, account, account)).use { rows ->
            check(rows.moveToFirst())
            rows.text(Calendars.CAL_SYNC10).also { check(importToken.matches(it)) }
        }
        return ContentProviderOperation.newDelete(managedUri(Calendars.CONTENT_URI))
            .withSelection("${Calendars._ID} = ? AND $ownedImport", arrayOf(id.toString(), *importArgs(token)))
            .withExpectedCount(1).build()
    }

    // An export may omit cancelled rows or leave provider-only fields behind. A move
    // removes the source, so require a complete, editable snapshot before copying.
    @Synchronized
    internal fun conversionEvents(id: Long): List<Event> {
        conversionSource(id)
        val records = exportEvents(id)
        if (records.size != mergeEventCount(id)) {
            throw UnsupportedCalendarExportException("Calendar contains cancelled or unavailable events")
        }
        checkConvertible(records)
        return records
    }

    @Synchronized
    internal fun conversionEvent(id: Long): Event {
        val record = event(id) ?: throw UnsupportedCalendarExportException("Event unavailable")
        conversionSource(record.calendarId)
        checkConvertible(listOf(record))
        return record
    }

    private fun conversionSource(id: Long) = calendars().singleOrNull { it.id == id && it.writable }
        ?: throw UnsupportedCalendarExportException("Calendar unavailable or read only")

    private fun checkConvertible(records: List<Event>) {
        try {
            records.forEach { it.validateForExchange() }
        } catch (_: IllegalArgumentException) {
            throw UnsupportedCalendarExportException("Some System event details cannot be moved")
        }
        for (chunk in records.chunked(350)) {
            val ids = chunk.joinToString(",") { it.id.toString() }
            val supported = query(Events.CONTENT_URI, arrayOf(Events._ID),
                "${Events._ID} IN ($ids) AND $convertibleRow", emptyArray()).use { it.count }
            if (supported != chunk.size) {
                throw UnsupportedCalendarExportException("Some System event details cannot be moved")
            }
            val guests = query(Attendees.CONTENT_URI, arrayOf(Attendees.EVENT_ID),
                "${Attendees.EVENT_ID} IN ($ids)", emptyArray()).use { it.moveToFirst() }
            if (guests) throw UnsupportedCalendarExportException("Events with attendees cannot be moved")
        }
    }

    @Synchronized
    internal fun removeConvertedCalendar(id: Long, expected: List<Event>, removeSource: Boolean) {
        val source = conversionSource(id)
        require(!removeSource || source.imported)
        check(conversionEvents(id).sortedBy(Event::id) == expected.sortedBy(Event::id))
        removeConverted(source, expected, whole = true, removeSource = removeSource)
    }

    @Synchronized
    internal fun removeConvertedEvent(expected: Event, remaining: Event? = null) {
        check(conversionEvent(expected.id) == expected)
        if (remaining != null) {
            // Removing a subset changes only the schedule of the surviving master.
            require(expected.repeat != Repeat.NONE && expected.copy(
                start = remaining.start, end = remaining.end, repeatUntil = remaining.repeatUntil,
                repeatRule = remaining.repeatRule, excludedDates = remaining.excludedDates,
            ) == remaining)
        }
        removeConverted(conversionSource(expected.calendarId), listOf(expected),
            whole = false, removeSource = false, remaining = remaining)
    }

    private fun Event.assertUnchanged(): ContentProviderOperation {
        val snapshot = ContentValues()
        query(Events.CONTENT_URI, masterColumns, eventSelection, args()).use { row ->
            check(row.moveToFirst() && row.readEvent() == providerFields().copy(reminders = emptyList()))
            DatabaseUtils.cursorRowToContentValues(row, snapshot)
        }
        return ContentProviderOperation.newAssertQuery(Events.CONTENT_URI)
            .withSelection(eventSelection, args()).withValues(snapshot).withExpectedCount(1).build()
    }

    private fun removeConverted(
        source: DeviceCalendar, records: List<Event>, whole: Boolean, removeSource: Boolean,
        remaining: Event? = null,
    ) {
        val single = if (whole) null else records.single()
        val selection = if (whole) "${Events.CALENDAR_ID} = ? AND ${Events.DELETED} = 0" else eventSelection
        val args = single?.args() ?: arrayOf(source.id.toString())
        val batch = arrayListOf(source.assertWritable())
        batch.add(single?.assertUnchanged() ?: ContentProviderOperation.newAssertQuery(Events.CONTENT_URI)
            .withSelection(selection, args).withValue(Events.CALENDAR_ID, source.id)
            .withExpectedCount(records.size).build())
        // Assert exact membership before deleting anything. A calendar may acquire a
        // new event, a recurrence exception or guests while files are being rekeyed.
        for (chunk in records.chunked(350)) {
            val ids = chunk.joinToString(",") { it.id.toString() }
            batch.add(ContentProviderOperation.newAssertQuery(Events.CONTENT_URI)
                .withSelection("${Events._ID} IN ($ids) AND $convertibleRow", null)
                .withValue(Events.CALENDAR_ID, source.id).withExpectedCount(chunk.size).build())
            batch.add(ContentProviderOperation.newAssertQuery(Attendees.CONTENT_URI)
                .withSelection("${Attendees.EVENT_ID} IN ($ids)", null)
                .withValue(Attendees.EVENT_ID, 0).withExpectedCount(0).build())
        }
        if (single != null) batch.add(ContentProviderOperation.newAssertQuery(Events.CONTENT_URI)
            .withSelection("${Events.ORIGINAL_ID} = ? AND ${Events.DELETED} = 0", arrayOf(single.id.toString()))
            .withValue(Events.ORIGINAL_ID, single.id).withExpectedCount(0).build())
        when {
            remaining != null -> source.appendWrite(batch, remaining, single)
            removeSource -> batch.add(deleteOwnedImport(source.id))
            else -> batch.add(ContentProviderOperation.newDelete(source.writeUri(Events.CONTENT_URI))
                .withSelection(selection, args).withExpectedCount(records.size).build())
        }
        fun commit() {
            try {
                resolver.applyBatch(CalendarContract.AUTHORITY, batch)
            } catch (failure: Exception) {
                // A provider can commit and lose its reply. Avoid rolling back the
                // only remaining copy if the final state cannot be established.
                if (failure is OperationApplicationException) throw failure
                val applied = try {
                    when {
                        remaining != null -> when (event(remaining.id)) {
                            remaining -> true
                            single -> false
                            else -> error("Series changed")
                        }
                        removeSource -> query(Calendars.CONTENT_URI, arrayOf(Calendars._ID),
                            "${Calendars._ID} = ?", arrayOf(source.id.toString())).use { it.count == 0 }
                        else -> query(Events.CONTENT_URI, arrayOf(Events._ID), selection, args).use { it.count == 0 }
                    }
                } catch (unknown: Exception) {
                    throw ProviderConversionUncertainException(unknown)
                }
                if (!applied) throw failure
            }
        }
        if (remaining != null) return commit()
        var committed = false
        try {
            details.removeConverted(source.id, single?.let { listOf(it.id) }) {
                commit()
                committed = true
            }
        } catch (failure: Exception) {
            if (committed) throw ProviderConversionUncertainException(failure)
            throw failure
        }
    }

    @Synchronized
    internal fun insertRestoredEvents(
        calendar: DeviceCalendar,
        events: List<Event>,
        onLocalReminders: (Map<String, List<Int>>) -> Unit,
    ): List<Event> {
        require(events.size in 1..MAX_BACKUP_EVENTS)
        require(calendar.id > 0 && calendar.managed && calendar.writable && !calendar.isAccount)
        val current = conversionSource(calendar.id)
        check(current.managed && current.name == calendar.name && current.imported == calendar.imported)
        val local = mutableMapOf<Int, List<Int>>()
        val rows = events.mapIndexed { index, event ->
            event.checkReminders(MAX_REMINDERS, minimum = if (event.allDay) -1439 else 0)
            if (event.needsLocalReminders(current.maxReminders)) {
                local[index] = event.reminders.toList()
                event.copy(reminders = emptyList())
            } else event
        }
        // Keep the provider snapshot for rollback. Local alarms use the assigned event IDs.
        val saved = appendEvents(current, rows, current.assertWritable(matchManagedName = calendar.name))
        try {
            onLocalReminders(local.mapKeys { (index, _) -> saved[index].reminderKey })
        } catch (failure: Exception) {
            try {
                undoConvertedEvents(saved)
            } catch (cleanup: ProviderConversionUncertainException) {
                cleanup.addSuppressed(failure)
                throw cleanup
            }
            throw failure
        }
        return saved
    }

    @Synchronized
    internal fun insertConvertedEvents(events: List<Event>): List<Event> {
        val id = events.first().calendarId
        require(id > 0)
        val calendar = conversionSource(id)
        return appendEvents(calendar, events, calendar.assertWritable())
    }

    // Appending to an existing calendar must leave its unrelated rows alone, including
    // duplicates and native exceptions that cannot be exported by Luna.
    private fun appendEvents(
        calendar: DeviceCalendar, events: List<Event>, guard: ContentProviderOperation,
    ): List<Event> {
        val id = calendar.id
        events.forEach { event ->
            require(event.calendarId == id && event.id == 0L && event.importId == null && event.editable)
            require(!event.needsLocalReminders(calendar.maxReminders))
            event.checkReminders(calendar.maxReminders)
        }
        // A lost reply can be reconciled only against IDs absent before this batch.
        fun existingIds() = if (events.size == 1) idsAtStart(events.single()) else resolver.storedEventIds(id)
        val known = existingIds().toMutableSet()
        val inserted = mutableListOf<Long>()
        try {
            val saved = details.insertConverted(events) {
                calendar.writeBatches(events, guard) { batch, drafts ->
                    val ids = try {
                        val result = resolver.applyBatch(CalendarContract.AUTHORITY, batch)
                        drafts.keys.map { index -> ContentUris.parseId(checkNotNull(result[index].uri)) }
                    } catch (failure: Exception) {
                        if (failure is OperationApplicationException) throw failure
                        val candidates = try {
                            existingIds() - known
                        } catch (unknown: Exception) {
                            throw ProviderConversionUncertainException(unknown)
                        }
                        if (candidates.isEmpty()) throw failure
                        try {
                            check(candidates.size == drafts.size)
                            val byContent = insertedRows(id, candidates).values.groupBy { it.copy(id = 0).providerFields() }
                                .mapValues { ArrayDeque(it.value) }
                            drafts.values.map { byContent.getValue(it.providerFields()).removeFirst().id }
                        } catch (unknown: Exception) {
                            throw ProviderConversionUncertainException(unknown)
                        }
                    }
                    if (ids.any { it <= 0 || !known.add(it) }) {
                        throw ProviderConversionUncertainException(IllegalStateException("Invalid inserted event ID"))
                    }
                    inserted.addAll(ids)
                }
                inserted
            }.map { it.asStored() }
            val actual = insertedRows(id, inserted)
            check(saved.all { it == actual[it.id] })
            return saved
        } catch (failure: Exception) {
            if (inserted.isNotEmpty()) try {
                removeInserted(calendar, inserted)
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
                throw ProviderConversionUncertainException(failure)
            }
            throw failure
        }
    }

    private fun insertedRows(
        calendar: Long, ids: Collection<Long>, snapshots: MutableMap<Long, ContentValues>? = null,
    ): Map<Long, Event> {
        val rows = mutableListOf<Event>()
        for (chunk in ids.chunked(350)) {
            val selection = "${Events._ID} IN (${chunk.joinToString(",")}) AND ${Events.CALENDAR_ID}=? AND $localEvents"
            query(Events.CONTENT_URI, masterColumns, selection, arrayOf(calendar.toString(), ACCOUNT_TYPE_LOCAL)).use { cursor ->
                check(cursor.count == chunk.size)
                while (cursor.moveToNext()) {
                    val event = checkNotNull(cursor.readEvent())
                    rows.add(event)
                    if (snapshots != null) snapshots[event.id] = ContentValues().also {
                        DatabaseUtils.cursorRowToContentValues(cursor, it)
                    }
                }
            }
        }
        val alarms = reminders(ids.toSet())
        return details.enrich(rows).associate { it.id to it.withReminders(alarms[it.id].orEmpty()) }
    }

    @Synchronized
    internal fun undoConvertedEvents(expected: List<Event>) {
        val id = expected.first().calendarId
        val ids = expected.map { it.id }
        require(ids.all { it > 0 } && ids.distinct().size == ids.size && expected.all { it.calendarId == id })
        try {
            val snapshots = mutableMapOf<Long, ContentValues>()
            val actual = insertedRows(id, ids, snapshots)
            check(expected.all { it == actual[it.id] })
            removeInserted(conversionSource(id), ids, snapshots)
        } catch (failure: Exception) {
            throw ProviderConversionUncertainException(failure)
        }
    }

    // Enforce the exact reviewed values during compensation for a failed source removal.
    // A failed insertion has no reviewed values yet, only provider-assigned IDs.
    private fun removeInserted(
        calendar: DeviceCalendar, ids: List<Long>, snapshots: Map<Long, ContentValues>? = null,
    ) {
        val batch = arrayListOf(calendar.assertWritable())
        val chunk = mutableListOf<Long>()
        fun commit() {
            val list = chunk.joinToString(",")
            val selection = "${Events._ID} IN ($list) AND ${Events.CALENDAR_ID} = ${calendar.id} AND ${Events.DELETED} = 0"
            batch.add(ContentProviderOperation.newAssertQuery(Attendees.CONTENT_URI)
                .withSelection("${Attendees.EVENT_ID} IN ($list)", null)
                .withValue(Attendees.EVENT_ID, 0).withExpectedCount(0).build())
            batch.add(ContentProviderOperation.newAssertQuery(Events.CONTENT_URI)
                .withSelection("${Events.ORIGINAL_ID} IN ($list) AND ${Events.DELETED} = 0", null)
                .withValue(Events.ORIGINAL_ID, 0).withExpectedCount(0).build())
            batch.add(ContentProviderOperation.newDelete(calendar.writeUri(Events.CONTENT_URI))
                .withSelection(selection, null).withExpectedCount(chunk.size).build())
            details.removeConverted(calendar.id, chunk) {
                try {
                    resolver.applyBatch(CalendarContract.AUTHORITY, batch)
                } catch (failure: Exception) {
                    if (failure is OperationApplicationException) throw failure
                    query(Events.CONTENT_URI, arrayOf(Events._ID), selection, emptyArray()).use {
                        if (it.count != 0) throw failure
                    }
                }
            }
            chunk.clear()
            batch.subList(1, batch.size).clear()
        }
        val parcel = Parcel.obtain()
        try {
            for (id in ids) {
                if (snapshots != null) {
                    val guard = ContentProviderOperation.newAssertQuery(Events.CONTENT_URI)
                        .withSelection("${Events._ID} = $id AND $convertibleRow", null)
                        .withValues(snapshots.getValue(id)).withExpectedCount(1).build()
                    guard.writeToParcel(parcel, 0)
                    batch.add(guard)
                }
                chunk.add(id)
                if (chunk.size >= MAX_BATCH_OPS - 4 || parcel.dataSize() >= MAX_BATCH_BYTES) {
                    commit()
                    parcel.setDataSize(0)
                    parcel.setDataPosition(0)
                }
            }
            if (chunk.isNotEmpty()) commit()
        } finally {
            parcel.recycle()
        }
    }

    @Synchronized
    fun exportEvents(id: Long): List<Event> {
        require(id > 0)
        query(
            Calendars.CONTENT_URI, arrayOf(Calendars._ID),
            "${Calendars._ID} = ? AND $activeCalendar AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
            arrayOf(id.toString(), ACCOUNT_TYPE_LOCAL, Calendars.CAL_ACCESS_READ.toString()),
        ).use { rows -> require(rows.moveToFirst() && rows.long(Calendars._ID) == id) }

        // Read the source records once. A cancelled exception also changes its master's schedule.
        val events = mutableListOf<Event>()
        query(
            Events.CONTENT_URI, masterColumns + Events.STATUS,
            "${Events.CALENDAR_ID} = ? AND $readableEvents", arrayOf(id.toString(), ACCOUNT_TYPE_LOCAL),
        ).use { rows ->
            while (rows.moveToNext()) {
                if (rows.isRecurrenceException()) {
                    throw UnsupportedCalendarExportException("Calendar contains changes to individual occurrences")
                }
                if (rows.long(Events.STATUS) == Events.STATUS_CANCELED.toLong()) continue
                if (events.size == MAX_BACKUP_EVENTS) {
                    throw UnsupportedCalendarExportException("Calendar exceeds $MAX_BACKUP_EVENTS events")
                }
                val event = rows.readEvent(forExport = true)
                if (event?.repeat == Repeat.CUSTOM) {
                    throw UnsupportedCalendarExportException("Calendar contains an unsupported repeat rule")
                }
                if (event == null || event.calendarId != id || !event.editable ||
                    rows.isNull(rows.getColumnIndexOrThrow(Events.DTSTART)) ||
                    (event.allDay && (event.start.toLocalTime() != LocalTime.MIDNIGHT ||
                        event.end.toLocalTime() != LocalTime.MIDNIGHT))) {
                    throw UnsupportedCalendarExportException("Calendar contains an unsupported event time")
                }
                events.add(event)
            }
        }
        val alarms = reminders(events.mapTo(mutableSetOf(), Event::id))
        return details.enrich(events).map { event ->
            val result = event.withReminders(alarms[event.id].orEmpty())
            if (!result.editable) throw UnsupportedCalendarExportException("Calendar contains unsupported reminders")
            result
        }
    }

    fun occurrences(from: LocalDate, until: LocalDate, zone: ZoneId): List<Event> =
        readOccurrences(from, until, zone, accountIds = null)

    internal fun accountOccurrences(
        from: LocalDate, until: LocalDate, zone: ZoneId,
        calendarIds: Set<Long> = accountCalendars().mapTo(mutableSetOf()) { it.id },
    ): List<Event> = readOccurrences(from, until, zone, calendarIds)

    private fun readOccurrences(
        from: LocalDate, until: LocalDate, zone: ZoneId, accountIds: Set<Long>?,
    ): List<Event> {
        require(until > from)
        if (accountIds != null && accountIds.isEmpty()) return emptyList()
        // All-day rows use UTC midnights regardless of the display zone.
        val uri = Instances.CONTENT_URI.buildUpon().apply {
            ContentUris.appendId(this, minOf(from.millis(zone), from.millis(ZoneOffset.UTC)))
            ContentUris.appendId(this, maxOf(until.millis(zone), until.millis(ZoneOffset.UTC)))
        }.build()
        val events = ArrayList<Event>()
        val withAlarms = mutableSetOf<Long>()
        val selection = if (accountIds == null) localEvents
            else "$accountEvents AND ${Events.CALENDAR_ID} IN (${accountIds.joinToString(",")})"
        query(uri, instanceColumns, selection, arrayOf(ACCOUNT_TYPE_LOCAL)).use { rows ->
            while (rows.moveToNext()) {
                if (accountIds != null && rows.long(Events.CALENDAR_ID) !in accountIds) continue
                val event = if (accountIds == null) rows.readEvent(zone) else rows.readAccountEvent(zone)
                if (event == null) continue
                if (event.start >= until.atStartOfDay() || event.end <= from.atStartOfDay()) continue
                events.add(event)
                if (rows.long(Events.HAS_ALARM) != 0L) withAlarms.add(event.id)
            }
        }
        val enriched = if (accountIds == null) details.enrich(events) else events
        if (withAlarms.isEmpty()) return enriched.sortedBy(Event::start)
        val alarms = if (accountIds == null) reminders(withAlarms) else accountReminders(withAlarms)
        return enriched.map { it.withReminders(alarms[it.id].orEmpty()) }.sortedBy(Event::start)
    }

    internal fun accountEvent(id: Long): Event? {
        require(id > 0)
        val event = query(
            Events.CONTENT_URI, masterColumns, "${Events._ID} = ? AND $accountEvents",
            arrayOf(id.toString(), ACCOUNT_TYPE_LOCAL),
        ).use { rows -> if (rows.moveToFirst()) rows.readAccountEvent() else null } ?: return null
        if (accountCalendars().none { it.id == event.calendarId }) return null
        return event.withReminders(accountReminders(setOf(id))[id].orEmpty())
    }

    // Provider-specific reminder formats and restrictions do not prevent
    // displaying the event. Alerts remain the account app's responsibility.
    private fun accountReminders(ids: Set<Long>): Map<Long, List<ProviderReminder>> =
        try { reminders(ids) } catch (_: Exception) { emptyMap() }

    fun event(id: Long, forExport: Boolean = false): Event? {
        require(id > 0)
        val master = query(
            Events.CONTENT_URI, masterColumns, "${Events._ID} = ? AND $localEvents",
            arrayOf(id.toString(), ACCOUNT_TYPE_LOCAL),
        ).use { if (it.moveToFirst()) it.readEvent(forExport = forExport) else null } ?: return null
        val result = details.enrich(listOf(master)).single().withReminders(reminders(setOf(id))[id].orEmpty())
        if (result.editable && result.repeat != Repeat.NONE) {
            query(
                Events.CONTENT_URI, arrayOf(Events._ID),
                "${Events.ORIGINAL_ID} = ? AND ${Events.DELETED} = 0",
                arrayOf(id.toString()),
            ).use { if (it.moveToFirst()) return result.copy(editable = false) }
        }
        return result
    }

    @Synchronized
    fun save(event: Event, original: Event? = null): Event {
        require(event.calendarId > 0 && event.importId == null && event.id >= 0 && event.editable)
        val calendar = calendars().first { it.id == event.calendarId && it.writable }
        event.checkReminders(calendar.maxReminders)
        val ops = arrayListOf(calendar.assertWritable())
        val insert = event.id == 0L
        if (insert) require(original == null)
        val before = if (insert) null else current(event.id, original)
        val eventIndex = ops.size
        calendar.appendWrite(ops, event, before)
        val result = resolver.applyBatch(CalendarContract.AUTHORITY, ops)
        val saved = if (insert) event.copy(id = ContentUris.parseId(checkNotNull(result[eventIndex].uri))) else event
        details.save(listOf(saved))
        return saved
    }

    // A split is one provider transaction, including each half's reminders. Keep the
    // original provider ID on the first result and resolve only the optional new row.
    @Synchronized
    fun replaceSeries(original: Event, replacements: List<Event>): List<Event> {
        require(original.id > 0 && !original.encrypted && original.repeat != Repeat.NONE && original.editable)
        require(replacements.size <= 2)
        val calendar = calendars().single { it.id == original.calendarId && it.writable }
        val before = current(original.id, original)
        val operations = arrayListOf(calendar.assertWritable(),
            ContentProviderOperation.newAssertQuery(Events.CONTENT_URI)
                .withSelection("${Events.ORIGINAL_ID} = ? AND ${Events.DELETED} = 0", arrayOf(original.id.toString()))
                .withValue(Events.ORIGINAL_ID, original.id)
                .withExpectedCount(0).build())
        val files = mutableSetOf<String>()
        var insert = -1
        for ((index, event) in replacements.withIndex()) {
            require(event.calendarId == calendar.id && event.importId == null && event.editable)
            require(event.id == (if (index == 0) original.id else 0L))
            require(event.attachments.all { files.add(it.id) })
            event.checkReminders(calendar.maxReminders)
            if (index == 1) insert = operations.size
            calendar.appendWrite(operations, event, if (index == 0) before else null)
        }
        if (replacements.isEmpty()) {
            operations.add(ContentProviderOperation.newDelete(calendar.writeUri(Events.CONTENT_URI))
                .withSelection(eventSelection, original.args()).withExpectedCount(1).build())
        }
        val second = replacements.getOrNull(1)
        val previous = second?.let(::idsAtStart).orEmpty()
        return details.replaceSeries(original, replacements) {
            try {
                val result = resolver.applyBatch(CalendarContract.AUTHORITY, operations)
                if (insert < 0) null else ContentUris.parseId(checkNotNull(result[insert].uri))
            } catch (failure: Exception) {
                // The provider can commit before the caller loses its reply. Only accept a
                // complete match and never claim a previously existing row as the new half.
                runCatching {
                    val primary = replacements.firstOrNull()
                    if (primary == null) {
                        query(Events.CONTENT_URI, arrayOf(Events._ID), eventSelection, original.args())
                            .use { check(it.count == 0) }
                    } else check(event(original.id)?.providerFields() == primary.providerFields())
                    second?.let { expected ->
                        (idsAtStart(expected) - previous).single { id ->
                            id != original.id && event(id)?.providerFields() == expected.copy(id = id).providerFields()
                        }
                    }
                }.getOrElse { throw failure }
            }
        }
    }

    private fun idsAtStart(event: Event): Set<Long> {
        val zone = if (event.allDay) ZoneOffset.UTC else ZoneId.of(event.zoneId)
        val start = event.start.atZone(zone).toInstant().toEpochMilli()
        return query(Events.CONTENT_URI, arrayOf(Events._ID),
            "${Events.CALENDAR_ID} = ? AND ${Events.DTSTART} = $start AND $localEvents",
            arrayOf(event.calendarId.toString(), ACCOUNT_TYPE_LOCAL)).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.long(Events._ID)) }
        }
    }

    private fun DeviceCalendar.appendWrite(ops: ArrayList<ContentProviderOperation>, event: Event, before: Event?) {
        val events = writeUri(Events.CONTENT_URI)
        val insert = event.id == 0L
        val write = if (insert) {
            ContentProviderOperation.newInsert(events)
                .withValue(Events.CALENDAR_ID, id)
        } else {
            check(before?.calendarId == id)
            ContentProviderOperation.newUpdate(events)
                .withSelection(eventSelection, event.args())
                .withExpectedCount(1)
        }
        val eventIndex = ops.size
        ops.add(write.withValues(event.providerValues(before)).build())
        if (before?.reminders.orEmpty().sorted() != event.reminders.sorted()) {
            val reminders = writeUri(Reminders.CONTENT_URI)
            if (!insert) ops.add(
                ContentProviderOperation.newDelete(reminders)
                    .withSelection("${Reminders.EVENT_ID} = ?", arrayOf(event.id.toString()))
                    .withExpectedCount(checkNotNull(before).reminders.size)
                    .build(),
            )
            for (minutes in event.reminders) {
                val alarm = ContentProviderOperation.newInsert(reminders)
                    .withValue(Reminders.MINUTES, minutes)
                    .withValue(Reminders.METHOD, Reminders.METHOD_ALERT)
                if (insert) alarm.withValueBackReference(Reminders.EVENT_ID, eventIndex)
                else alarm.withValue(Reminders.EVENT_ID, event.id)
                ops.add(alarm.build())
            }
        }
    }

    @Synchronized
    fun delete(id: Long, original: Event? = null) {
        val event = current(id, original)
        val calendar = calendars().first { it.id == event.calendarId && it.writable }
        val remove = ContentProviderOperation.newDelete(calendar.writeUri(Events.CONTENT_URI))
            .withSelection(eventSelection, event.args())
            .withExpectedCount(1)
            .build()
        resolver.applyBatch(CalendarContract.AUTHORITY, arrayListOf(calendar.assertWritable(), remove))
        details.remove(calendar.id, id)
    }

    private fun current(id: Long, original: Event?): Event {
        val master = checkNotNull(event(id))
        check(master.editable && (original == null || original == master))
        return master
    }

    // AOSP uses the first batch URI to decide whether to request a network sync.
    private fun managedUri(uri: Uri) = uri.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, account)
        .appendQueryParameter(Calendars.ACCOUNT_TYPE, ACCOUNT_TYPE_LOCAL)
        .build()

    private fun DeviceCalendar.writeUri(uri: Uri) = if (managed) managedUri(uri) else uri

    private fun DeviceCalendar.assertWritable(matchManagedName: String? = null) =
        ContentProviderOperation.newAssertQuery(writeUri(Calendars.CONTENT_URI))
            .withSelection(
                "${Calendars._ID} = ? AND $activeCalendar AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
                arrayOf(id.toString(), ACCOUNT_TYPE_LOCAL, Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
            )
            .withValue(Calendars._ID, id)
            .apply {
                if (matchManagedName != null) {
                    withValue(Calendars.ACCOUNT_NAME, account)
                    withValue(Calendars.OWNER_ACCOUNT, account)
                    withValue(Calendars.CALENDAR_DISPLAY_NAME, matchManagedName)
                }
            }
            .withExpectedCount(1)
            .build()

    private fun reminders(ids: Set<Long>): Map<Long, List<ProviderReminder>> {
        val result = mutableMapOf<Long, MutableList<ProviderReminder>>()
        for (batch in ids.chunked(400)) {
            query(
                Reminders.CONTENT_URI, arrayOf(Reminders.EVENT_ID, Reminders.MINUTES, Reminders.METHOD),
                "${Reminders.EVENT_ID} IN (${batch.joinToString { "?" }})",
                batch.map(Long::toString).toTypedArray(),
            ).use { rows ->
                while (rows.moveToNext()) {
                    val minutes = rows.text(Reminders.MINUTES).toIntOrNull() ?: -1
                    val method = rows.text(Reminders.METHOD).toIntOrNull() ?: -1
                    result.getOrPut(rows.long(Reminders.EVENT_ID)) { mutableListOf() }.add(ProviderReminder(minutes, method))
                }
            }
        }
        return result
    }

    private fun query(uri: Uri, columns: Array<String>, selection: String, args: Array<String>): Cursor =
        checkNotNull(resolver.query(uri, columns, selection, args, null))
}

private const val MAX_BATCH_OPS = 160
private const val MAX_BATCH_BYTES = 256 * 1024
private val importToken = Regex("luna-import-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
private val ownedCalendar = "${Calendars.ACCOUNT_TYPE} = ? AND ${Calendars.ACCOUNT_NAME} = ? AND " +
    "${Calendars.OWNER_ACCOUNT} = ? AND ${Calendars.DELETED} = 0 AND " +
    "${Calendars.CALENDAR_ACCESS_LEVEL} = ${Calendars.CAL_ACCESS_OWNER}"
private val ownedImport = "$ownedCalendar AND ${Calendars.CAL_SYNC10} = ?"
private val activeCalendar = "${Calendars.ACCOUNT_TYPE} = ? AND ${Calendars.DELETED} = 0 AND ${Calendars.SYNC_EVENTS} = 1"
private val readableRow = "${Events.DELETED} = 0 AND ${Events.CALENDAR_ACCESS_LEVEL} >= ${Calendars.CAL_ACCESS_READ}"
private val readableEvents = "${Events.ACCOUNT_TYPE} = ? AND $readableRow"
private val storedEventRows = "${Events.CALENDAR_ID} = ? AND $readableEvents"
private val notCancelled = "(${Events.STATUS} IS NULL OR ${Events.STATUS} != ${Events.STATUS_CANCELED})"
private val localEvents = "$readableEvents AND $notCancelled"
private val accountEvents = "${Events.ACCOUNT_TYPE} <> ? AND $readableRow AND $notCancelled"
private val eventSelection = "${Events._ID} = ? AND ${Events.CALENDAR_ID} = ? AND ${Events.DELETED} = 0"
private val convertibleRow = "${Events.DELETED} = 0 AND ${Events.DTSTART} IS NOT NULL AND " +
    "(${Events.STATUS} IS NULL OR ${Events.STATUS} = ${Events.STATUS_CONFIRMED}) AND " +
    "(${Events.AVAILABILITY} IS NULL OR ${Events.AVAILABILITY} = ${Events.AVAILABILITY_BUSY}) AND " +
    "(${Events.ACCESS_LEVEL} IS NULL OR ${Events.ACCESS_LEVEL} = ${Events.ACCESS_DEFAULT}) AND " +
    "(${Events.HAS_EXTENDED_PROPERTIES} IS NULL OR ${Events.HAS_EXTENDED_PROPERTIES} = 0) AND " +
    "(${Events.CUSTOM_APP_PACKAGE} IS NULL OR ${Events.CUSTOM_APP_PACKAGE} = '') AND " +
    "(${Events.CUSTOM_APP_URI} IS NULL OR ${Events.CUSTOM_APP_URI} = '')"

internal fun ContentResolver.storedEventIds(id: Long): Set<Long> =
    checkNotNull(query(Events.CONTENT_URI, arrayOf(Events._ID), storedEventRows,
        arrayOf(id.toString(), ACCOUNT_TYPE_LOCAL), null)).use { rows ->
        buildSet { while (rows.moveToNext()) add(rows.long(Events._ID).also { require(it > 0) }) }
    }

private fun Event.args() = arrayOf(id.toString(), calendarId.toString())
private fun LocalDate.millis(zone: ZoneId) = atStartOfDay(zone).toInstant().toEpochMilli()
