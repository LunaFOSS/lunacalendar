package com.lunacalendar.app.ui

import android.net.Uri
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.data.CalendarRequest
import com.lunacalendar.app.data.holidayEvents
import com.lunacalendar.app.model.CalendarFilters
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.HolidayCalendar
import com.lunacalendar.app.model.filterCalendars
import com.lunacalendar.app.model.reminderKey
import com.lunacalendar.app.model.withRule
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.SeriesScope
import com.lunacalendar.core.atSeriesDate
import com.lunacalendar.core.readICalendar
import com.lunacalendar.core.withRecurrence
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LunaApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
internal class CalendarScheduleViewModelTest : CalendarViewModelFixture() {
    @Test fun holidaysAreSearchableWithoutPermissionAndNeverOpenAProviderOrVaultEditor() {
        val day = LocalDate.of(2027, 12, 25)
        model.select(day)
        settle()
        assertFalse(state.calendarAccess)
        assertTrue(events.isEmpty())
        val country = HolidayCalendar("US", "United States")
        model.setPreferences(state.preferences.copy(holidays = listOf(country)))
        settle()
        val source = state.filterCalendars().single { it.key.holidayKey != null }
        assertEquals(country.name, source.name)
        assertEquals(setOf("Public"), source.categories)
        model.filter(CalendarFilters(calendars = setOf(source.key)))
        model.search("Christmas")
        settle()
        assertEquals(2, events.size)
        val holiday = state.schedule.getValue(day).single()
        model.open(holiday)
        assertEquals(holiday, state.editor?.draft)
        assertEquals("US", state.editor?.original?.holidayKey)
        assertNull(state.prompt)
        assertTrue(model.beginEventExport())
        model.documentResult(null)
        assertFalse(state.vaultExists)
        model.closeEditor()
        assertNull(state.editor)
        assertTrue(providerTitles().isEmpty())
        model.setPreferences(state.preferences.copy(holidays = listOf(country.copy(visible = false))))
        settle()
        assertTrue(events.isEmpty())
        assertNull(state.filters.calendars)
        assertTrue(state.filterCalendars().none { it.key.holidayKey != null })
    }

    @Test fun singleHolidayIcsUsesSavedDetailsAndEffectiveRemindersWithoutCalendarPermission() {
        val day = LocalDate.of(2027, 12, 25)
        val country = HolidayCalendar("US", "United States", reminders = listOf(-540, 900))
        model.select(day)
        model.setPreferences(state.preferences.copy(holidays = listOf(country)))
        settle()
        assertFalse(state.calendarAccess)
        val file = app.graph.attachments.store("menu.txt", "text/plain", "menu".byteInputStream())
        val holiday = state.schedule.getValue(day).single()
        model.open(holiday)
        model.draft(holiday.copy(location = "Maple Street", url = "https://example.org/dinner",
            notes = "Bring pie", attachments = listOf(file)))
        model.saveHoliday()
        settle()
        val saved = state.schedule.getValue(day).single()
        model.open(saved)
        val draft = saved.copy(notes = "Draft", reminders = emptyList(), holidayDefaults = saved.reminders)
        model.draft(draft)
        val uri = Uri.parse("content://test.files/holiday.ics")
        val bytes = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(uri, bytes)
        assertTrue(model.beginEventExport())
        model.background()
        model.resume()
        model.documentResult(uri)
        settle()
        assertEquals("Event exported", state.message)
        assertEquals(draft, state.editor?.draft)
        val single = readICalendar(bytes.toByteArray().inputStream()).events.single()
        assertTrue(single.allDay)
        assertEquals(day, single.firstDay)
        assertEquals(day, single.lastDay)
        assertEquals(saved.title, single.title)
        assertEquals("Maple Street", single.location)
        assertEquals("https://example.org/dinner", single.url)
        assertEquals("Bring pie", single.notes)
        assertEquals(country.reminders, single.reminders)
        assertEquals(saved.categories, single.categories)
        assertEquals(saved.color, single.color)
        assertFalse(bytes.toString("UTF-8").contains("menu.txt"))
        assertTrue(single.attachments.isEmpty())
        assertTrue(providerTitles().isEmpty())
    }

    @Test fun holidayPlansBelongToOneDateAndSurviveHidingAndVaultDeletion() {
        val us = HolidayCalendar("US", "United States", reminders = listOf(-540))
        val ny = HolidayCalendar("US-NY", "New York", reminders = listOf(900))
        val day = LocalDate.of(2027, 12, 25)
        fun christmas() = state.schedule.getValue(day).first()
        model.setPreferences(state.preferences.copy(holidays = listOf(us, ny)))
        model.select(day)
        settle()
        assertEquals(listOf(-540, 900), christmas().reminders)
        model.open(christmas())
        val uri = Uri.parse("content://test.holidays/party")
        shadowOf(app.contentResolver).registerInputStream(uri, "invitation".byteInputStream())
        assertTrue(model.beginDocument(null))
        model.background()
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.resume()
        model.documentResult(uri)
        settle()
        val draft = checkNotNull(state.editor).draft
        assertEquals(-1L, draft.calendarId)
        assertEquals("US", draft.holidayKey)
        val file = draft.attachments.single()
        model.draft(draft.copy(notes = "Bring pie", location = "Family home", url = "https://example.org",
            reminders = listOf(-600), holidayDefaults = draft.reminders))
        model.saveHoliday()
        settle()
        assertNull(state.editor)
        assertEquals("Bring pie", christmas().notes)
        assertEquals(listOf(-600), christmas().reminders)
        assertEquals(setOf(file.id), app.graph.holidayDetails.attachmentIds())
        assertTrue(providerTitles().isEmpty())
        assertTrue(app.graph.privateCalendars.eventsWithReminders().isEmpty())
        val next = day.plusYears(1)
        val later = app.graph.holidayEvents(DateWindow(next, next.plusDays(1))).first()
        assertEquals(listOf(-540, 900), later.reminders)
        assertTrue(later.notes.isEmpty() && later.attachments.isEmpty() && later.url.isEmpty())
        val redacted = app.graph.holidayEvents(DateWindow(day, day.plusDays(1)), remindersOnly = true)
        assertTrue(redacted.all { it.location.isEmpty() && it.url.isEmpty() && it.notes.isEmpty() && it.attachments.isEmpty() })
        model.setPreferences(state.preferences.copy(holidays = emptyList()))
        settle()
        assertTrue(events.isEmpty())
        assertEquals(setOf("US"), state.holidayCountries)
        authenticate()
        model.background()
        shadowOf(app).denyPermissions(*calendarPermissions)
        model.resume()
        settle()
        model.deleteVault()
        settle()
        assertEquals("invitation", app.graph.attachments.read(file).decodeToString())
        model.setPreferences(state.preferences.copy(holidays = listOf(ny)))
        settle()
        assertEquals("Family home", christmas().location)
        assertEquals("https://example.org", christmas().url)
        assertEquals(listOf(900), christmas().holidayDefaults)
        model.open(christmas())
        model.draft(christmas().copy(notes = "", location = "", url = "", attachments = emptyList(),
            reminders = listOf(900), holidayDefaults = null))
        model.saveHoliday()
        settle()
        assertTrue(app.graph.holidayDetails.attachmentIds().isEmpty())
        assertTrue(state.holidayCountries.isEmpty())
        assertFalse(app.noBackupFilesDir.resolve("attachments").resolve(file.id).exists())
        assertEquals(listOf(900), christmas().reminders)
        assertNull(christmas().holidayDefaults)
    }

    @Test fun twentyFiveRemindersSurviveALowerProviderLimitAndCanReturnToNativeAlerts() {
        val event = createOrdinaryEvent()
        provider.db.execSQL("UPDATE calendars SET maxReminders=1")
        model.resume()
        settle()
        assertEquals(1, state.calendars.single().maxReminders)
        val times = (1..25).map { it * 19 }
        model.open(event)
        await { state.editor != null }
        val changed = checkNotNull(state.editor).draft.copy(reminders = times)
        model.draft(changed)
        model.save(changed)
        settle()
        assertNull(state.editor)
        assertEquals(times, events.single().reminders)
        assertTrue(checkNotNull(app.graph.system.event(event.id)).reminders.isEmpty())
        assertEquals(times, state.preferences.extraReminders.values.single())
        assertEquals(state.preferences, app.graph.settings.load())
        model.open(events.single())
        await { state.editor != null }
        assertEquals(changed, state.editor?.draft)
        val native = changed.copy(reminders = listOf(19))
        model.draft(native)
        model.save(native)
        settle()
        assertNull(state.editor)
        assertTrue(app.graph.settings.load().extraReminders.isEmpty())
        assertEquals(native.reminders, app.graph.system.event(event.id)?.reminders)
    }

    @Test fun defaultsAreCopiedOnCreationOnlyAndEmptyListsSurviveReopening() {
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.resume()
        settle()
        val id = state.systemTarget
        val defaults = CalendarRule(timedReminders = listOf(15, 1440), allDayReminders = listOf(-540, 900))
        model.setPreferences(state.preferences.withRule(id, defaults))
        settle()
        assertEquals(defaults, app.graph.settings.load().calendarRules[id])
        model.new(hour = 9)
        val timed = checkNotNull(state.editor).draft.copy(title = "Class")
        assertEquals(listOf(15, 1440), timed.reminders)
        model.draft(timed)
        model.save(timed)
        settle()
        val savedId = provider.db.rawQuery("SELECT _id FROM events", null).use { assertTrue(it.moveToFirst()); it.getLong(0) }
        val saved = checkNotNull(app.graph.system.event(savedId))
        assertEquals(timed.copy(id = savedId), saved)
        model.setPreferences(state.preferences.withRule(id, defaults.copy(timedReminders = listOf(10))))
        settle()
        model.open(saved)
        await { state.editor != null }
        assertEquals(saved, state.editor?.draft)
        val silent = saved.copy(reminders = emptyList())
        model.draft(silent)
        model.save(silent)
        settle()
        model.open(saved)
        await { state.editor != null }
        assertEquals(silent, state.editor?.draft)
        model.closeEditor()
        model.new()
        assertEquals(listOf(10), state.editor?.draft?.reminders)
        model.closeEditor()
        model.handle(CalendarRequest.Insert(timed.asAllDay().copy(calendarId = -1, reminders = emptyList())))
        val day = checkNotNull(state.editor).draft
        assertEquals(listOf(-540, 900), day.reminders)
        model.save(day)
        settle()
        assertNull(state.editor)
        val local = app.graph.settings.load().extraReminders.entries.single()
        val dayId = local.key.substringAfter(':').toLong()
        assertEquals(day.reminders, local.value)
        val raw = checkNotNull(app.graph.system.event(dayId))
        assertTrue(raw.reminders.isEmpty())
        model.open(raw)
        await { state.editor != null }
        assertEquals(day.reminders, state.editor?.draft?.reminders)
        model.save(checkNotNull(state.editor).draft.copy(reminders = emptyList()))
        settle()
        assertNull(state.editor)
        assertTrue(app.graph.settings.load().extraReminders.isEmpty())
    }

    @Test fun encryptedDraftCanKeepOrClearPrefilledNotificationsWithoutWritingToSystem() {
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.resume()
        settle()
        val id = state.systemTarget
        model.setPreferences(state.preferences.withRule(id, CalendarRule(timedReminders = listOf(15))))
        settle()
        model.new(hour = 9)
        model.changeStorage(EventStorage.ENCRYPTED)
        model.authenticate(password)
        settle()
        val draft = checkNotNull(state.editor).draft.copy(title = "Private")
        assertEquals(listOf(15), draft.reminders)
        model.draft(draft)
        model.save(draft)
        settle()
        val saved = app.graph.vault.events().single()
        assertEquals(draft.copy(id = saved.id), saved)
        model.open(saved)
        val silent = saved.copy(reminders = emptyList())
        model.draft(silent)
        model.save(silent)
        settle()
        model.lock()
        authenticate()
        assertEquals(silent, app.graph.vault.events().single())
        assertTrue(providerTitles().isEmpty())
        assertTrue(app.graph.settings.load().extraReminders.isEmpty())
    }

    @Test fun incomingSeriesStartSurvivesPermissionRequestAndMustStillBeAnOccurrence() {
        val zone = ZoneId.of("Pacific/Kiritimati")
        val day = state.date
        val system = app.graph.system
        val series = system.save(Event(calendarId = system.ensureCalendar(), title = "Shift",
            start = day.atTime(0, 30), end = day.plusDays(2).atTime(1, 30), zoneId = zone.id,
            excludedDates = listOf(day.plusDays(1))).withRecurrence("FREQ=DAILY;COUNT=5"))
        fun begin(index: Long) = series.start.plusDays(index).atZone(zone).toInstant().toEpochMilli()
        model.handle(CalendarRequest.Open(series.id, begin(3)))
        assertNull(state.editor)
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.accessResult(explicit = true)
        await { state.editor != null }
        assertEquals(series.atSeriesDate(day.plusDays(3)), state.editor?.original)
        assertEquals(series, state.editor?.series)
        for (invalid in listOf(begin(1), begin(5), begin(3) + 60_000, Long.MAX_VALUE)) {
            model.closeEditor()
            model.handle(CalendarRequest.Open(series.id, invalid))
            await { state.editor != null }
            assertEquals(series, state.editor?.original)
        }
    }

    @Test fun incomingAllDaySeriesStartsUseUtcMidnight() {
        val id = createOrdinaryEvent().calendarId
        val day = state.date
        val series = app.graph.system.save(Event(calendarId = id, title = "Holiday", allDay = true, zoneId = "UTC",
            start = day.atStartOfDay(), end = day.plusDays(1).atStartOfDay(), repeat = Repeat.WEEKLY))
        val selected = day.plusWeeks(2)
        val begin = selected.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()
        model.handle(CalendarRequest.Open(series.id, begin))
        await { state.editor != null }
        assertEquals(selected, state.editor?.original?.firstDay)
    }

    @Test fun privateSeriesRestoresTheSelectedOccurrenceAndSplitsAttachmentsSafely() {
        authenticate()
        val graph = app.graph
        val file = graph.attachments.store("Plan.txt", "text/plain", "test".byteInputStream())
        val day = state.date
        val master = graph.vault.save(Event(title = "Class", start = day.atTime(9, 0), end = day.atTime(10, 0),
            attachments = listOf(file)).withRecurrence("FREQ=DAILY;COUNT=5"))
        val clicked = master.atSeriesDate(day.plusDays(2))
        model.open(clicked)
        assertEquals(clicked, state.editor?.draft)
        val edited = clicked.copy(title = "Rescheduled", start = clicked.start.plusHours(1), end = clicked.end.plusHours(1))
        model.draft(edited)
        model.lock()
        assertVaultStateCleared()
        authenticate()
        assertEquals(edited, state.editor?.draft)
        assertEquals(master, state.editor?.series)
        model.save(edited, SeriesScope.THIS)
        settle()
        assertNull(state.editor)
        val (remaining, moved) = graph.vault.events()
        assertEquals(listOf(clicked.firstDay), remaining.excludedDates)
        assertEquals(Repeat.NONE, moved.repeat)
        assertEquals(edited.start, moved.start)
        assertNotEquals(file.id, moved.attachments.single().id)
        assertEquals("test", graph.attachments.read(moved.attachments.single()).decodeToString())
        model.open(moved)
        model.delete(moved)
        settle()
        assertEquals("test", graph.attachments.read(file).decodeToString())
        model.open(remaining.atSeriesDate(day.plusDays(1)))
        model.delete(checkNotNull(state.editor).original, SeriesScope.PAST)
        settle()
        model.lock()
        authenticate()
        val tail = graph.vault.events().single()
        assertEquals(day.plusDays(3), tail.firstDay)
        assertEquals(2, tail.repeatRule.count)
    }

    @Test fun systemSeriesKeepsLocalRemindersWithBothRangesAcrossTimeZones() {
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.accessResult(explicit = false)
        settle()
        provider.db.execSQL("UPDATE calendars SET maxReminders=1")
        model.resume()
        settle()
        assertEquals(1, state.calendars.single().maxReminders)
        val day = state.date
        val system = app.graph.system
        val series = system.save(Event(calendarId = state.systemTarget, title = "Shift",
            start = day.atTime(0, 30), end = day.atTime(1, 30), zoneId = "Pacific/Kiritimati")
            .withRecurrence("FREQ=DAILY;COUNT=5"))
        val times = listOf(15, 120)
        model.setPreferences(state.preferences.copy(extraReminders = mapOf(series.reminderKey to times)))
        settle()
        val selected = day.plusDays(2)
        val instant = series.atSeriesDate(selected).start.atZone(ZoneId.of(series.zoneId)).toInstant()
        val id = series.id
        provider.instance(id, instant.toEpochMilli(), instant.plusSeconds(3600).toEpochMilli())
        model.resume()
        settle()
        model.open(events.single())
        await { state.editor != null }
        val opened = checkNotNull(state.editor).draft
        assertEquals(selected, opened.firstDay)
        assertEquals(times, opened.reminders)
        model.save(opened.copy(title = "Later"), SeriesScope.FUTURE)
        settle()
        assertNull(state.editor)
        val (early, late) = system.exportEvents(series.calendarId).sortedBy { it.start }
        assertEquals("Shift", early.title)
        assertEquals(selected.minusDays(1), early.repeatUntil)
        assertEquals("Later", late.title)
        assertEquals(selected, late.firstDay)
        assertEquals(3, late.repeatRule.count)
        assertEquals(times, state.preferences.extraReminders[early.reminderKey])
        assertEquals(times, state.preferences.extraReminders[late.reminderKey])
        model.open(late)
        await { state.editor != null }
        model.delete(checkNotNull(state.editor).original, SeriesScope.ALL)
        settle()
        assertNull(state.editor)
        assertEquals(listOf(early), system.exportEvents(series.calendarId))
        assertEquals(mapOf(early.reminderKey to times), state.preferences.extraReminders)
    }
}
