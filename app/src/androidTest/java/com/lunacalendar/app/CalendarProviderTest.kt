package com.lunacalendar.app

import android.Manifest
import android.content.ContentUris
import android.content.ContextWrapper
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunacalendar.app.storage.SystemCalendars
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.SeriesScope
import com.lunacalendar.core.atSeriesDate
import com.lunacalendar.core.changeSeries
import com.lunacalendar.core.vault.EventVault
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CalendarProviderTest {
    @Test fun realLocalCalendarAndVaultStayIndependent() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        for (permission in listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, permission)
        }
        val unique = "calendar-test-" + UUID.randomUUID()
        val system = SystemCalendars(object : ContextWrapper(app) {
            override fun getPackageName() = unique
        })
        val vaultFile = app.noBackupFilesDir.resolve(unique)
        val vault = EventVault(vaultFile)
        val id = system.ensureCalendar()
        try {
            val day = LocalDate.now().plusDays(5)
            val zone = ZoneId.systemDefault()
            val event = Event(title = unique, start = day.atTime(10, 0), end = day.atTime(11, 0))
            vault.create(unique.toCharArray())
            val privateEvent = vault.save(event)
            vault.lock()
            val shared = system.save(event.copy(calendarId = id, title = "Shared", repeat = Repeat.DAILY,
                repeatUntil = day.plusDays(1), reminders = listOf(15), color = 0xff7255a0.toInt()))
            val occurrences = system.occurrences(day, day.plusDays(3), zone).filter { it.calendarId == id }
            assertEquals(listOf("Shared", "Shared"), occurrences.map { it.title })
            assertTrue(occurrences.all { it.color == shared.color })
            assertEquals(shared.color, system.event(shared.id)?.color)
            assertEquals(listOf(15), system.event(shared.id)?.reminders)
            val edited = system.save(shared.copy(title = "Changed", reminders = emptyList(), color = null), shared)
            assertEquals(edited, system.event(edited.id))
            val custom = event.copy(calendarId = -1, color = 0xffcb5971.toInt(), reminders = (1..25).toList(),
                categories = listOf("Session", "Class"), url = "https://example.org/calendar")
            val allDay = event.copy(calendarId = -1, allDay = true, start = day.atStartOfDay(),
                end = day.plusDays(1).atStartOfDay(), reminders = listOf(-540, 900, 1440), categories = listOf("Travel"))
            val local = mutableListOf<Map<String, List<Int>>>()
            val imported = system.importCalendar(unique, 0xff3974c1.toInt(), listOf(custom, allDay)) { local.add(it) }
            try {
                val calendar = system.calendars().single { it.id == imported }
                assertTrue(calendar.imported && calendar.writable)
                system.renameCalendar(imported, "$unique renamed")
                assertEquals("$unique renamed", system.calendars().single { it.id == imported }.name)
                assertEquals(mapOf("Session" to 1, "Class" to 1, "Travel" to 1), calendar.categoryCounts)
                assertEquals(id, system.ensureCalendar())
                val rows = system.occurrences(day, day.plusDays(1), zone).filter { it.calendarId == imported }
                val row = rows.single { !it.allDay }
                assertEquals(custom.copy(id = row.id, calendarId = imported), row)
                val localRow = rows.single { it.allDay }
                assertEquals(mapOf("$imported:${localRow.id}" to allDay.reminders), local.single())
                assertTrue(checkNotNull(system.event(localRow.id)).reminders.isEmpty())
            } finally {
                system.deleteImportedCalendar(imported)
            }
            assertFalse(system.calendars().any { it.id == imported })
            assertEquals(edited, system.event(edited.id))
            val later = day.plusDays(1)
            val moved = edited.atSeriesDate(later).copy(title = "One change")
            val (master, single) = system.replaceSeries(edited, edited.changeSeries(later, moved, SeriesScope.THIS))
            assertEquals(master, system.event(edited.id))
            val changed = system.occurrences(day, day.plusDays(3), zone).filter { it.calendarId == id }
            assertEquals(listOf("Changed", "One change"), changed.map { it.title })
            system.delete(single.id, single)
            system.replaceSeries(master, master.changeSeries(day, null, SeriesScope.ALL))
            assertNull(system.event(edited.id))

            val converted = system.insertConvertedEvents(listOf(custom.copy(calendarId = id, repeat = Repeat.DAILY,
                repeatUntil = day.plusDays(3), reminders = listOf(10)))).single()
            val reviewed = system.conversionEvent(converted.id)
            val leftover = reviewed.changeSeries(later, null, SeriesScope.THIS).single()
            system.removeConvertedEvent(reviewed, leftover)
            assertEquals(leftover, system.event(converted.id))
            assertEquals(listOf(day, day.plusDays(2), day.plusDays(3)),
                system.occurrences(day, day.plusDays(4), zone).filter { it.id == converted.id }.map { it.firstDay })
            system.removeConvertedEvent(leftover)
            assertNull(system.event(converted.id))
            val destination = system.importConvertedCalendar(unique, 0xff3974c1.toInt(), listOf(custom, allDay))
            try {
                val originals = system.conversionEvents(destination)
                assertEquals(2, originals.size)
                system.removeConvertedCalendar(destination, originals, removeSource = true)
                assertTrue(system.calendars().none { it.id == destination })
            } finally {
                if (system.calendars().any { it.id == destination }) system.deleteImportedCalendar(destination)
            }
            vault.unlock(unique.toCharArray())
            assertEquals(listOf(privateEvent), vault.events())
        } finally {
            vault.lock()
            vaultFile.delete()
            val uri = ContentUris.withAppendedId(Calendars.CONTENT_URI, id).buildUpon()
                .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(Calendars.ACCOUNT_NAME, unique)
                .appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build()
            app.contentResolver.delete(uri, null, null)
        }
    }
}
