package com.lunacalendar.app.ui

import android.app.AlarmManager
import android.net.Uri
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.data.CalendarRequest
import com.lunacalendar.app.model.CalendarFilters
import com.lunacalendar.app.model.CalendarImportOptions
import com.lunacalendar.app.model.CalendarMerge
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.CalendarSource
import com.lunacalendar.app.model.Prompt
import com.lunacalendar.app.model.asRule
import com.lunacalendar.app.model.withRule
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.Repeat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.runBlocking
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
internal class CalendarImportViewModelTest : CalendarViewModelFixture() {
    @Test fun privateImportFiltersRenamesAndMergesWithoutPermission() {
        previewFamilySchedule()
        val rule = CalendarRule(timedReminders = listOf(20), hiddenCategories = setOf("Excluded"))
        val options = CalendarImportOptions("Home", rule, EventStorage.PRIVATE)
        model.setImportOptions(options)
        model.importCalendar("Home", blue, rule, EventStorage.PRIVATE)
        settle()
        assertNull(state.importing)
        val cal = state.privateCalendars.single { it.imported }
        assertEquals(mapOf("Family" to 1, "Health" to 1), cal.categoryCounts)
        assertTrue(events.all { it.isPrivate })
        assertEquals(listOf(20), events.single { !it.allDay }.reminders)
        val from = CalendarSource(cal.id, false)
        assertEquals(2, runBlocking { model.categorySnapshot(from) }.size)
        model.updateCalendar(cal.id, rule.copy(hiddenCategories = setOf("Health")), "House")
        settle()
        assertEquals("House", state.privateCalendars.single { it.imported }.name)
        assertTrue(events.none { it.title == "Checkup" })
        val into = CalendarSource(state.privateCalendars.single { !it.imported }.id, false)
        model.mergeCalendars(CalendarMerge(from, CalendarSource(2, false), true, 2))
        assertFalse(state.calendarBusy)
        assertEquals(2, app.graph.privateCalendars.exportEvents(from.id).size)
        model.filter(CalendarFilters(calendars = setOf(from)))
        model.mergeCalendars(CalendarMerge(from, into, true, 2))
        settle()
        assertEquals(setOf(into), state.filters.calendars)
        assertEquals(1, state.privateCalendars.size)
        assertEquals(2, app.graph.privateCalendars.exportEvents(into.id).size)
        assertTrue(events.any { it.title == "Checkup" })
        assertTrue(providerTitles().isEmpty())
        assertFalse(state.vaultExists || state.calendarAccess)
    }

    @Test fun renamingCalendarsWithTheSameIdKeepsVaultAndSystemDataSeparate() {
        val event = createOrdinaryEvent()
        authenticate()
        previewFamilySchedule()
        model.importCalendar("Private", blue, CalendarRule(), EventStorage.ENCRYPTED)
        settle()
        val encryptedCalendar = state.encryptedCalendars.single()
        assertEquals(event.calendarId, encryptedCalendar.id)
        val encryptedEvents = app.graph.vault.events()
        val rule = CalendarRule(orange, listOf(10))
        model.updateCalendar(event.calendarId, rule, "Home")
        settle()
        assertEquals("Home", state.calendars.single().name)
        assertEquals(encryptedCalendar, state.encryptedCalendars.single())
        val settings = app.graph.settings.load()
        assertEquals(rule, settings.calendarRules[event.calendarId])
        model.updateEncryptedCalendar(encryptedCalendar.id, encryptedCalendar.asRule(), true, "  Family  ")
        settle()
        model.lock()
        assertTrue(state.encryptedCalendars.isEmpty())
        assertEquals(settings, app.graph.settings.load())
        authenticate()
        assertEquals(encryptedCalendar.copy(name = "Family"), state.encryptedCalendars.single())
        assertEquals(encryptedEvents, app.graph.vault.events())
        assertEquals("Home", state.calendars.single().name)
        assertEquals(event, app.graph.system.event(event.id))
    }

    @Test fun encryptedImportWorksWithoutCalendarAccessAndPersistsOnlyInTheVault() {
        val before = app.graph.settings.load()
        assertFalse(state.calendarAccess)
        previewFamilySchedule()
        val rule = CalendarRule(blue, listOf(20), listOf(900), setOf("Excluded"))
        val options = CalendarImportOptions("Family plans", rule, EventStorage.ENCRYPTED)
        model.setImportOptions(options)
        model.importCalendar(options.name, blue, rule, EventStorage.ENCRYPTED)
        assertEquals(Prompt.CREATE, state.prompt)
        assertFalse(app.graph.vault.exists())
        model.prompt(null)
        assertEquals(options, state.importOptions)
        assertNotNull(state.importing)
        model.importCalendar(options.name, blue, rule, EventStorage.ENCRYPTED)
        model.authenticate(password)
        settle()
        assertTrue(state.unlocked)
        assertNull(state.importing)
        assertNull(state.importOptions)
        assertTrue(state.requestImportNotifications)
        model.importNotificationsHandled()
        val calendar = state.encryptedCalendars.single()
        assertEquals(options.name, calendar.name)
        assertEquals(rule.copy(hiddenCategories = emptySet()), calendar.asRule())
        assertEquals(mapOf("Family" to 1, "Health" to 1), state.encryptedCategoryCounts[calendar.id])
        assertEquals(2, events.size)
        assertTrue(events.all { it.encrypted && it.importId == calendar.id })
        val (annual, visit) = events
        assertEquals(Repeat.YEARLY, annual.repeat)
        assertEquals("https://example.org/annual", annual.url)
        assertEquals(blue, annual.color)
        assertEquals(listOf(-540), annual.reminders)
        assertEquals(orange, visit.color)
        assertEquals(listOf(20), visit.reminders)
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        val trigger = state.date.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals(trigger, alarms.scheduledAlarms.single().triggerAtMs)
        model.open(annual)
        assertNull(state.editor?.draft?.color)
        model.closeEditor()
        model.filter(CalendarFilters(categories = setOf("Health")))
        assertEquals(listOf(visit), state.filters.applyTo(state.schedule).values.flatten())
        assertEquals(trigger, alarms.scheduledAlarms.single().triggerAtMs)
        model.lock()
        assertVaultStateCleared()
        assertEquals(CalendarFilters(), state.filters)
        assertEquals(trigger, alarms.scheduledAlarms.single().triggerAtMs)
        assertEquals(before, app.graph.settings.load())
        for (table in listOf("calendars", "events", "reminders")) {
            provider.db.rawQuery("SELECT * FROM $table", null).use { assertEquals(0, it.count) }
        }
        authenticate()
        assertEquals(calendar, state.encryptedCalendars.single())
        assertEquals(listOf(annual, visit), events)
        model.updateEncryptedCalendar(calendar.id, calendar.asRule().copy(hiddenCategories = setOf("Family")), true)
        settle()
        assertEquals(listOf(visit), events)
        assertEquals(1, state.encryptedCategoryCounts[calendar.id]?.get("Family"))
        assertTrue(alarms.scheduledAlarms.single().triggerAtMs > trigger)
        model.updateEncryptedCalendar(calendar.id, calendar.asRule(), visible = false)
        settle()
        assertTrue(events.isEmpty())
        assertTrue(alarms.scheduledAlarms.isEmpty())
        model.lock()
        authenticate()
        assertFalse(state.encryptedCalendars.single().visible)
        assertTrue(events.isEmpty())
        model.updateEncryptedCalendar(calendar.id, calendar.asRule().copy(color = orange, timedReminders = listOf(10)), true)
        settle()
        assertEquals(listOf(annual.copy(color = orange), visit), events)
        assertEquals(before, app.graph.settings.load())
    }

    @Test fun cancelledOrFailedEncryptedImportNeverFallsBackToSystem() {
        val ordinary = createOrdinaryEvent()
        authenticate()
        val personal = createEncryptedEvent()
        model.lock()
        previewFamilySchedule()
        val rule = CalendarRule(blue, hiddenCategories = setOf("Excluded"))
        val options = CalendarImportOptions("Family plans", rule, EventStorage.ENCRYPTED)
        model.setImportOptions(options)
        model.importCalendar(options.name, blue, rule, EventStorage.ENCRYPTED)
        assertEquals(Prompt.UNLOCK, state.prompt)
        model.authenticate("incorrect password".toCharArray())
        settle()
        assertFalse(state.unlocked)
        assertNotNull(state.error)
        model.prompt(null)
        assertEquals(options, state.importOptions)
        model.importCalendar(options.name, blue, rule, EventStorage.SYSTEM)
        assertFalse(state.calendarBusy)
        assertEquals(listOf(ordinary.title), providerTitles())
        model.background()
        assertNull(state.importing)
        assertNull(state.importOptions)
        model.resume()
        authenticate()
        assertEquals(listOf(personal), app.graph.vault.events())
        assertTrue(state.encryptedCalendars.isEmpty())
        previewFamilySchedule()
        model.importCalendar(options.name, blue, rule, EventStorage.ENCRYPTED)
        settle()
        val imported = state.encryptedCalendars.single()
        assertEquals(ordinary.calendarId, imported.id)
        assertEquals(ordinary.calendarId, state.systemTarget)
        assertEquals(listOf(ordinary.title), providerTitles())
        assertEquals(3, app.graph.vault.events().size)
        val entry = app.graph.vault.events().first { it.importId == imported.id }
        model.open(entry)
        val file = app.graph.attachments.store("private", "text/plain", "note".byteInputStream())
        val updated = entry.copy(attachments = listOf(file))
        model.draft(updated)
        model.save(updated)
        settle()
        assertEquals(listOf(file), app.graph.vault.events().single { it.id == entry.id }.attachments)
        model.removeEncryptedCalendar(imported.id)
        settle()
        assertFalse(app.noBackupFilesDir.resolve("attachments").resolve(file.id).exists())
        assertEquals(listOf(personal), app.graph.vault.events())
        assertTrue(state.encryptedCalendars.isEmpty())
        assertEquals(listOf(ordinary.title), providerTitles())
        assertEquals(ordinary.calendarId, state.calendars.single().id)
    }

    @Test fun lockingAsAnEncryptedImportCommitsClearsThePreviewAndKeepsAnonymousAlarms() {
        authenticate()
        previewFamilySchedule()
        val before = app.graph.settings.load()
        val rule = CalendarRule(blue, hiddenCategories = setOf("Excluded"))
        model.importCalendar("Family plans", blue, rule, EventStorage.ENCRYPTED)
        backgroundAfterCommit { it.size == 2 }
        assertNull(state.importing)
        assertNull(state.importOptions)
        assertTrue(providerTitles().isEmpty())
        assertEquals(before, app.graph.settings.load())
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        assertEquals(1, alarms.scheduledAlarms.size)
        val times = app.createDeviceProtectedStorageContext().noBackupFilesDir.resolve("reminders").readBytes()
        assertEquals(0, times.size % Long.SIZE_BYTES)
        assertFalse(times.toString(Charsets.UTF_8).contains("Annual appointment"))
        authenticate()
        assertEquals("Family plans", state.encryptedCalendars.single().name)
        assertEquals(2, events.size)
    }

    @Test fun importCopiesDefaultsOnceAndKeepsRemovedNotificationsOff() {
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.resume()
        settle()
        val target = state.systemTarget
        val uri = Uri.parse("content://test.files/school.ics")
        val date = state.date.format(DateTimeFormatter.BASIC_ISO_DATE)
        val file = """
            BEGIN:VCALENDAR
            VERSION:2.0
            X-WR-CALNAME:School
            BEGIN:VEVENT
            DTSTART:${date}T090000
            DTEND:${date}T100000
            SUMMARY:Class
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        shadowOf(app.contentResolver).registerInputStream(uri, file.byteInputStream())
        model.readCalendar(uri)
        await { !state.calendarBusy }
        assertEquals("School", state.importing?.name)
        assertTrue(providerTitles().isEmpty())
        model.importCalendar("School", blue, CalendarRule(timedReminders = listOf(30)))
        await { !state.calendarBusy && !state.loading }
        assertNull(state.importing)
        val school = state.calendars.single { it.imported }
        assertEquals(target, state.systemTarget)
        val id = provider.db.rawQuery("SELECT _id FROM events", null).use { assertTrue(it.moveToFirst()); it.getLong(0) }
        val start = state.date.atTime(9, 0).atZone(ZoneId.systemDefault())
        provider.instance(id, start.toInstant().toEpochMilli(), start.plusHours(1).toInstant().toEpochMilli())
        model.resume()
        settle()
        assertEquals(blue, events.single().color)
        assertEquals(listOf(30), events.single().reminders)
        val raw = checkNotNull(app.graph.system.event(id))
        assertNull(raw.color)
        assertEquals(listOf(30), raw.reminders)
        model.open(events.single())
        await { state.editor != null }
        val draft = checkNotNull(state.editor).draft.copy(color = orange, reminders = emptyList())
        model.draft(draft)
        model.save(draft)
        settle()
        model.setPreferences(state.preferences.withRule(school.id, CalendarRule(blue, listOf(10))))
        settle()
        assertEquals(orange, events.single().color)
        assertTrue(events.single().reminders.isEmpty())
        assertEquals(state.preferences, app.graph.settings.load())
        model.open(events.single())
        await { state.editor != null }
        val reset = checkNotNull(state.editor).draft.copy(color = null)
        model.draft(reset)
        model.save(reset)
        settle()
        assertEquals(blue, events.single().color)
        assertTrue(events.single().reminders.isEmpty())
        model.removeCalendar(school.id)
        await { !state.calendarBusy && !state.loading }
        assertTrue(providerTitles().isEmpty())
        assertEquals(target, state.systemTarget)
        assertTrue(state.preferences.calendarRules.isEmpty())
    }

    @Test fun importSelectionAndVisibilityUseAllCategoryLabelsAndPreserveUrl() {
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.resume()
        settle()
        val uri = Uri.parse("content://test.files/schedule.ics")
        val date = state.date.format(DateTimeFormatter.BASIC_ISO_DATE)
        val file = """
            BEGIN:VCALENDAR
            VERSION:2.0
            X-WR-CALNAME:Schedule
            BEGIN:VEVENT
            DTSTART:${date}T090000
            DTEND:${date}T100000
            SUMMARY:Session
            CATEGORIES:Design,Review
            URL:https://example.org/project
            END:VEVENT
            BEGIN:VEVENT
            DTSTART:${date}T090000
            DTEND:${date}T100000
            SUMMARY:Session
            CATEGORIES:Review
            END:VEVENT
            BEGIN:VEVENT
            DTSTART:${date}T100000
            DTEND:${date}T110000
            SUMMARY:Lunch
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        shadowOf(app.contentResolver).registerInputStream(uri, file.byteInputStream())
        model.readCalendar(uri)
        await { !state.calendarBusy }
        assertEquals(3, state.importing?.events?.size)
        model.importCalendar("Project", blue, CalendarRule(timedReminders = listOf(75), hiddenCategories = setOf("", "Review")))
        await { !state.calendarBusy && !state.loading }
        assertEquals(listOf("Session"), providerTitles())
        val calendar = state.calendars.single { it.imported }
        assertEquals(mapOf("Design" to 1, "Review" to 1), calendar.categoryCounts)
        val id = provider.db.rawQuery("SELECT _id FROM events", null).use { assertTrue(it.moveToFirst()); it.getLong(0) }
        val at = state.date.atTime(9, 0).atZone(ZoneId.systemDefault())
        provider.instance(id, at.toInstant().toEpochMilli(), at.plusHours(1).toInstant().toEpochMilli())
        fun hide(vararg labels: String) {
            val prefs = state.preferences.withRule(calendar.id, CalendarRule(hiddenCategories = labels.toSet()))
            model.setPreferences(prefs)
            settle()
            assertEquals(prefs, app.graph.settings.load())
        }
        hide("Design")
        assertEquals("https://example.org/project", events.single().url)
        assertEquals(listOf("Design", "Review"), events.single().categories)
        hide("Design", "Review")
        assertTrue(events.isEmpty())
        hide()
        model.open(events.single())
        await { state.editor != null }
        val changed = checkNotNull(state.editor).draft.copy(categories = listOf("Other"))
        model.draft(changed)
        model.save(changed)
        settle()
        assertEquals(mapOf("Other" to 1), state.calendars.single { it.imported }.categoryCounts)
        assertEquals(changed, app.graph.system.event(id))
        model.removeCalendar(calendar.id)
        await { !state.calendarBusy && !state.loading }
        assertTrue(providerTitles().isEmpty())
    }

    @Test fun importedNotificationsSurviveAndMissingOnesUseTheMatchingDefault() {
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.resume()
        settle()
        val uri = Uri.parse("content://test.files/schedule.ics")
        val file = """
            BEGIN:VCALENDAR
            VERSION:2.0
            X-WR-CALNAME:Schedule
            BEGIN:VEVENT
            DTSTART:20271102T090000
            DTEND:20271102T100000
            SUMMARY:Class
            BEGIN:VALARM
            ACTION:DISPLAY
            TRIGGER:-PT20M
            END:VALARM
            END:VEVENT
            BEGIN:VEVENT
            DTSTART:20271102
            SUMMARY:Exams
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        shadowOf(app.contentResolver).registerInputStream(uri, file.byteInputStream())
        model.readCalendar(uri)
        await { !state.calendarBusy }
        val defaults = CalendarRule(timedReminders = listOf(30), allDayReminders = listOf(-540))
        model.importCalendar("Term", blue, defaults)
        await { !state.calendarBusy && !state.loading }
        val id = state.calendars.single { it.imported }.id
        val prefs = app.graph.settings.load()
        assertEquals(defaults, prefs.calendarRules[id])
        val ids = provider.db.rawQuery("SELECT _id FROM events ORDER BY _id", null).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getLong(0)) }
        }
        assertEquals(listOf(20), app.graph.system.event(ids[0])?.reminders)
        assertEquals(mapOf("$id:${ids[1]}" to listOf(-540)), prefs.extraReminders)
        model.removeCalendar(id)
        await { !state.calendarBusy && !state.loading }
        assertTrue(app.graph.settings.load().extraReminders.isEmpty())
    }

    @Test fun yearlyAllDayImportKeepsCombinedDurationsAndSameDayAlertsWhenDefaultsChange() {
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.resume()
        settle()
        val uri = Uri.parse("content://test.files/annual.ics")
        val triggers = listOf("-P2W6DT12H", "-P6DT12H", "-P2DT12H", "-PT12H", "PT9H")
        val file = buildString {
            appendLine("BEGIN:VCALENDAR")
            appendLine("VERSION:2.0")
            appendLine("NAME:Annual")
            appendLine("BEGIN:VEVENT")
            appendLine("UID:annual-1@example.invalid")
            appendLine("SUMMARY:Annual review")
            appendLine("DTSTART;VALUE=DATE:20281015")
            appendLine("DTEND;VALUE=DATE:20281016")
            appendLine("RRULE:FREQ=YEARLY")
            for (trigger in triggers) {
                appendLine("BEGIN:VALARM")
                appendLine("ACTION:DISPLAY")
                appendLine("DESCRIPTION:Reminder")
                appendLine("TRIGGER:$trigger")
                appendLine("END:VALARM")
            }
            appendLine("END:VEVENT")
            appendLine("END:VCALENDAR")
        }
        shadowOf(app.contentResolver).registerInputStream(uri, file.byteInputStream())
        model.readCalendar(uri)
        await { !state.calendarBusy }
        val expected = listOf(-540, 720, 3600, 9360, 29520)
        val preview = checkNotNull(state.importing) { state.message.orEmpty() }
        assertEquals(0, preview.skipped)
        assertEquals(expected, preview.events.single().reminders)
        val defaults = CalendarRule(allDayReminders = listOf(1440))
        model.importCalendar("Annual", blue, defaults)
        await { !state.calendarBusy && !state.loading }
        val calendar = state.calendars.single { it.imported }.id
        val id = provider.db.rawQuery("SELECT _id FROM events WHERE calendar_id=?", arrayOf(calendar.toString())).use {
            assertEquals(1, it.count)
            assertTrue(it.moveToFirst())
            it.getLong(0)
        }
        val saved = checkNotNull(app.graph.system.event(id))
        assertTrue(saved.allDay)
        assertEquals(Repeat.YEARLY, saved.repeat)
        assertTrue(saved.reminders.isEmpty())
        val preferences = app.graph.settings.load()
        assertEquals(defaults, preferences.calendarRules[calendar])
        assertEquals(mapOf("$calendar:$id" to expected), preferences.extraReminders)
        model.setPreferences(preferences.withRule(calendar, CalendarRule(allDayReminders = listOf(-480))))
        settle()
        model.open(saved)
        await { state.editor != null }
        assertEquals(saved.copy(reminders = expected), state.editor?.draft)
    }

    @Test fun openWithImportsOnlyApprovedPartialsAndPreservesExceptionsThroughUnlock() {
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.accessResult(explicit = false)
        settle()
        val uri = Uri.parse("content://test.files/review.ics")
        val file = """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            UID:weekly
            SUMMARY:Meeting
            DTSTART:20261201T130000Z
            RRULE:FREQ=WEEKLY;COUNT=4
            END:VEVENT
            BEGIN:VEVENT
            UID:weekly
            RECURRENCE-ID:20261208T130000Z
            STATUS:CANCELLED
            END:VEVENT
            BEGIN:VEVENT
            SUMMARY:Partial
            DTSTART:20261212T120000Z
            RRULE:FREQ=MONTHLY;BYMONTHDAY=15,30
            END:VEVENT
            BEGIN:VEVENT
            SUMMARY:Declined
            DTSTART:20261214T120000Z
            DURATION:invalid
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        for (encrypted in listOf(false, true)) {
            shadowOf(app.contentResolver).registerInputStream(uri, file.byteInputStream())
            model.handle(CalendarRequest.Import(uri))
            settle()
            assertEquals(setOf(3, 4), state.importing?.partials?.keys)
            val options = CalendarImportOptions("Review", storage = if (encrypted) EventStorage.ENCRYPTED else EventStorage.SYSTEM, approvedPartials = setOf(3))
            model.setImportOptions(options)
            model.importCalendar(options.name, blue, options.rule, options.storage)
            if (encrypted) {
                assertEquals(Prompt.CREATE, state.prompt)
                model.authenticate(password)
            }
            settle()
            assertNull(state.importing)
            val stored = if (encrypted) app.graph.vault.events()
                else app.graph.system.exportEvents(state.calendars.single { it.imported }.id)
            assertEquals(setOf("Meeting", "Partial"), stored.map { it.title }.toSet())
            assertEquals(Repeat.NONE, stored.single { it.title == "Partial" }.repeat)
            assertEquals(listOf("2026-12-08"), stored.single { it.title == "Meeting" }.excludedDates.map { it.toString() })
        }
    }

    @Test fun icsIndividualChoicesIntersectCategoriesAndSurviveVaultCreation() {
        previewFamilySchedule()
        val rule = CalendarRule(hiddenCategories = setOf("Health"))
        model.setImportOptions(CalendarImportOptions("Filtered", rule, EventStorage.ENCRYPTED, excludedEvents = setOf(2)))
        model.importCalendar("Filtered", orange, rule, EventStorage.ENCRYPTED)
        assertEquals(Prompt.CREATE, state.prompt)
        model.authenticate(password)
        settle()
        assertEquals("Annual appointment", app.graph.vault.events().single().title)
    }
}
