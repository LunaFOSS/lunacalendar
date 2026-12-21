package com.lunacalendar.app.ui

import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.model.CalendarFilters
import com.lunacalendar.app.model.CalendarMerge
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.CalendarSource
import com.lunacalendar.app.model.MergeSelection
import com.lunacalendar.app.model.reminderKey
import com.lunacalendar.app.model.withRule
import com.lunacalendar.core.CategoryAction
import com.lunacalendar.core.CategoryEdit
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.SeriesScope
import com.lunacalendar.core.atSeriesDate
import com.lunacalendar.core.vault.VaultCalendar
import com.lunacalendar.core.withRecurrence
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
internal class CalendarStorageViewModelTest : CalendarViewModelFixture() {
    @Test fun mergeAcrossStoresKeepsDestinationAndSupportsKeepingEmptySources() {
        val systemEvent = createOrdinaryEvent()
        val graph = app.graph
        val personal = state.privateCalendars.single()
        val target = CalendarSource(personal.id, false)
        val start = state.date.atTime(14, 0)
        val original = graph.attachments.store("note.txt", "text/plain", "Class notes".byteInputStream())
        val note = Event(title = "Class", calendarId = -1, start = start, end = start.plusHours(1),
            reminders = listOf(45), categories = listOf("Course"), attachments = listOf(original),
            url = "https://example.org", repeat = Repeat.WEEKLY, repeatUntil = state.date.plusWeeks(2))
        val early = Event(title = "Break", calendarId = -1, start = state.date.atStartOfDay(),
            end = state.date.plusDays(1).atStartOfDay(), allDay = true, reminders = listOf(-480, 1440))
        val sourceId = graph.privateCalendars.importCalendar("School", blue, listOf(note, early))
        val source = CalendarSource(sourceId, false)
        val rule = CalendarRule(color = orange, timedReminders = listOf(10), hiddenCategories = setOf("Course"))
        model.setPreferences(state.preferences.withRule(sourceId, rule).withRule(systemEvent.calendarId, rule))
        settle()
        model.settings(true)
        model.setMergeSelection(MergeSelection(source, keepSource = true))
        assertEquals(2, runBlocking { model.mergePreview(source) }.count)
        authenticate()
        assertEquals(MergeSelection(source, keepSource = true), state.mergeSelection)
        assertTrue(graph.vault.events().isEmpty())
        val vault = graph.vault
        val previous = vault.save(note.copy(id = 0, calendarId = 0, title = "Existing", attachments = emptyList()))
        val encrypted = CalendarSource(0, true)
        model.filter(CalendarFilters(calendars = setOf(source), attachments = true))
        model.mergeCalendars(CalendarMerge(source, encrypted, false, 1))
        settle()
        assertEquals(listOf(previous), vault.events())
        assertEquals(2, graph.privateCalendars.exportEvents(sourceId).size)
        model.mergeCalendars(CalendarMerge(source, encrypted, false, 2))
        settle()
        assertNull(state.mergeSelection)
        assertEquals(setOf(encrypted, source), state.filters.calendars)
        assertEquals(3, vault.events().size)
        assertTrue(previous in vault.events())
        assertTrue(graph.privateCalendars.exportEvents(sourceId).isEmpty())
        assertEquals(rule, state.preferences.calendarRules[sourceId])
        val saved = vault.events().single { it.title == "Class" }
        assertNotEquals(original.id, saved.attachments.single().id)
        assertEquals(note.repeat, saved.repeat)
        assertEquals(note.categories, saved.categories)
        assertEquals(note.reminders, saved.reminders)
        assertEquals(note.url, saved.url)

        val device = CalendarSource(systemEvent.calendarId, false)
        model.mergeCalendars(CalendarMerge(encrypted, device, false, 3))
        settle()
        assertTrue(vault.events().isEmpty())
        val rows = graph.system.exportEvents(device.id)
        assertEquals(4, rows.size)
        assertTrue(rows.any { it.id == systemEvent.id && it.title == systemEvent.title })
        assertEquals(rule, state.preferences.calendarRules[device.id])
        val holiday = rows.single { it.title == "Break" }
        assertEquals(early.reminders, state.preferences.extraReminders[holiday.reminderKey])
        val newFile = rows.single { it.title == "Class" }.attachments.single()
        assertEquals("Class notes", graph.attachments.read(newFile).decodeToString())

        model.mergeCalendars(CalendarMerge(device, target, false, 4))
        settle()
        assertTrue(graph.system.exportEvents(device.id).isEmpty())
        assertTrue(state.preferences.extraReminders.isEmpty())
        val moved = graph.privateCalendars.exportEvents(target.id)
        assertEquals(4, moved.size)
        assertEquals(early.reminders, moved.single { it.title == "Break" }.reminders)
        assertEquals("Class notes", graph.attachments.read(moved.single { it.title == "Class" }.attachments.single()).decodeToString())
        assertTrue(state.privateCalendars.any { it.id == source.id })
        assertEquals(rule, state.preferences.calendarRules[device.id])
    }

    @Test fun mergeWithOverlappingVaultAndSystemIdsMovesOnlyApprovedCalendar() {
        val existing = createOrdinaryEvent()
        val graph = app.graph
        val item = graph.system.exportEvents(existing.calendarId).single().copy(id = 0, calendarId = 0,
            title = "Old", reminders = listOf(30))
        authenticate()
        val group = VaultCalendar("Archive", blue, visible = false, hiddenCategories = setOf("Class"))
        graph.vault.importCalendarAndPlanReminders(group, listOf(item), 20)
        model.resume()
        settle()
        val from = CalendarSource(existing.calendarId, false)
        val encrypted = CalendarSource(state.encryptedCalendars.single().id, true)
        assertEquals(from.id, encrypted.id)
        model.mergeCalendars(CalendarMerge(from, encrypted, false, 1))
        settle()
        assertTrue(graph.system.exportEvents(from.id).isEmpty())
        assertEquals(group.copy(id = encrypted.id), graph.vault.calendars().single())
        assertEquals(setOf("Old", existing.title), graph.vault.events().map { it.title }.toSet())
        assertTrue(graph.vault.events().all { it.importId == encrypted.id })
        assertTrue(graph.vault.visibleEvents().isEmpty())

        val personal = CalendarSource(state.privateCalendars.single().id, false)
        model.setMergeSelection(MergeSelection(encrypted))
        model.lock()
        settle()
        assertNull(state.mergeSelection)
        model.mergeCalendars(CalendarMerge(encrypted, personal, true, 2))
        settle()
        assertTrue(graph.privateCalendars.exportEvents(personal.id).isEmpty())
        authenticate()
        model.mergeCalendars(CalendarMerge(encrypted, personal, true, 2))
        settle()
        assertTrue(graph.vault.events().isEmpty())
        assertTrue(graph.vault.calendars().isEmpty())
        assertEquals(2, graph.privateCalendars.exportEvents(personal.id).size)
        model.mergeCalendars(CalendarMerge(personal, from, false, 2))
        settle()
        assertEquals(2, graph.system.exportEvents(from.id).size)
        assertTrue(graph.privateCalendars.exportEvents(personal.id).isEmpty())
    }

    @Test fun mergeEncryptedCalendarsIncludesHiddenEntriesAndPreservesIdsAndAttachments() {
        authenticate()
        val vault = app.graph.vault
        val start = state.date.atTime(8, 30)
        val file = app.graph.attachments.store("notes.txt", "text/plain", "test data".byteInputStream())
        val original = Event(title = "Package", start = start, end = start.plusHours(1), categories = listOf("Old"),
            url = "https://example.org/", reminders = listOf(55), attachments = listOf(file))
        vault.importCalendarAndPlanReminders(VaultCalendar("X", blue, visible = false), listOf(original), 10)
        vault.importCalendarAndPlanReminders(VaultCalendar("Y", orange), listOf(original.copy(title = "Y item",
            attachments = emptyList())), 10)
        val (from, to) = vault.calendars()
        val before = vault.events()
        model.resume()
        settle()
        val source = CalendarSource(from.id, true)
        val destination = CalendarSource(to.id, true)
        model.mergeCalendars(CalendarMerge(source, destination, true, 2))
        settle()
        assertEquals(before, vault.events())
        assertEquals(2, vault.calendars().size)
        model.mergeCalendars(CalendarMerge(source, destination, true, 1))
        settle()
        assertEquals(listOf(to), vault.calendars())
        assertEquals(before.map { it.copy(importId = to.id) }, vault.events())
        assertEquals(2, state.encryptedCategoryCounts[to.id]?.get("Old"))
        assertTrue(events.all { it.color == orange })
        model.lock()
        model.mergeCalendars(CalendarMerge(destination, CalendarSource(0, true), true, 2))
        authenticate()
        assertEquals(listOf(to), vault.calendars())
        assertArrayEquals("test data".toByteArray(), app.graph.attachments.read(vault.events().first().attachments.single()))
        model.mergeCalendars(CalendarMerge(destination, CalendarSource(0, true), false, 2))
        settle()
        assertEquals(listOf(to), vault.calendars())
        assertTrue(vault.events().all { it.importId == null })
        model.mergeCalendars(CalendarMerge(CalendarSource(0, true), destination, false, 2))
        settle()
        assertEquals(before.map { it.copy(importId = to.id) }, vault.events())
        assertTrue(providerTitles().isEmpty())
    }

    @Test fun mergeSystemRekeysLocalAlarmsAndLeavesDestinationDefaultsAndCurrentFilters() {
        val other = createOrdinaryEvent()
        val dest = other.calendarId
        val date = state.date
        val row = Event(title = "Review", start = date.atStartOfDay(), end = date.plusDays(1).atStartOfDay(),
            allDay = true, calendarId = -1, reminders = listOf(-540, 60))
        var extra = emptyMap<String, List<Int>>()
        val src = app.graph.system.importCalendar("Source", blue, listOf(row)) { extra = it }
        val id = app.graph.system.exportEvents(src).single().id
        assertEquals(listOf(-540, 60), extra["$src:$id"])
        val rule = CalendarRule(color = orange, timedReminders = listOf(15))
        model.setPreferences(state.preferences.copy(extraReminders = extra, hiddenCalendars = setOf(src),
            calendarRules = mapOf(dest to rule, src to CalendarRule(color = blue))))
        settle()
        val source = CalendarSource(src, false)
        val target = CalendarSource(dest, false)
        model.filter(CalendarFilters(calendars = setOf(source), allDay = true))
        model.mergeCalendars(CalendarMerge(source, target, true, 1))
        settle()
        assertEquals(1, state.calendars.size)
        assertEquals(dest, app.graph.system.event(id)!!.calendarId)
        assertEquals(mapOf("$dest:$id" to listOf(-540, 60)), state.preferences.extraReminders)
        assertEquals(mapOf(dest to rule), state.preferences.calendarRules)
        assertTrue(state.preferences.hiddenCalendars.isEmpty())
        assertEquals(state.preferences, app.graph.settings.load())
        assertEquals(CalendarFilters(calendars = setOf(target), allDay = true), state.filters)
        assertEquals(2, app.graph.system.exportEvents(dest).size)
        assertThrows(IllegalArgumentException::class.java) { CalendarMerge(source, source, true, 1) }
    }

    @Test fun systemBulkCategoriesRefreshVisibilityFiltersAndExportsWithoutTouchingTheVault() {
        val ordinary = createOrdinaryEvent()
        val source = CalendarSource(ordinary.calendarId, false)
        val system = app.graph.system
        val tagged = system.save(ordinary.copy(categories = listOf("Old")), ordinary)
        val rule = CalendarRule(blue, listOf(30), hiddenCategories = setOf("Old"))
        model.setPreferences(state.preferences.withRule(source.id, rule))
        settle()
        assertTrue(events.isEmpty())
        authenticate()
        val encryptedEvent = createEncryptedEvent()
        model.filter(CalendarFilters(categories = setOf("Old")))
        val rows = runBlocking { model.categorySnapshot(source) }
        val rename = CategoryEdit(CategoryAction.RENAME, setOf("New"), renameFrom = "Old")
        val preview = rename.plan(rows, rule.hiddenCategories)
        var applied = false
        model.editCategories(source, preview) { applied = true }
        settle()
        assertTrue(applied)
        assertEquals(setOf("New"), state.filters.categories)
        assertEquals(rule.copy(hiddenCategories = setOf("New")), state.preferences.calendarRules[source.id])
        assertEquals(mapOf("New" to 1), state.calendars.single().categoryCounts)
        assertEquals(tagged.copy(categories = listOf("New")), system.exportEvents(source.id).single())
        assertFalse(events.any { !it.encrypted })
        val changed = runBlocking { model.categorySnapshot(source) }
        val add = CategoryEdit(CategoryAction.ADD, setOf("Visible")).plan(changed, setOf("New"))
        model.editCategories(source, add)
        settle()
        assertEquals(listOf("New", "Visible"), events.first { !it.encrypted }.categories)
        assertEquals(listOf(encryptedEvent), app.graph.vault.events())
        model.editCategories(source, preview) { fail("Replayed stale preview") }
        settle()
        assertEquals(listOf("New", "Visible"), system.event(tagged.id)?.categories)
    }

    @Test fun encryptedBulkCategoriesAffectOnlyTheChosenCollectionAndStayPrivateAfterLock() {
        val ordinary = createOrdinaryEvent()
        authenticate()
        val personal = createEncryptedEvent()
        val vault = app.graph.vault
        val hidden = setOf("Work")
        val group = VaultCalendar("Class", blue, hiddenCategories = hidden)
        vault.importCalendarAndPlanReminders(group,
            listOf(personal.copy(id = 0, title = "Hidden", categories = listOf("Work"))), 10)
        model.resume()
        settle()
        val source = CalendarSource(state.encryptedCalendars.single().id, true)
        assertEquals(ordinary.calendarId, source.id)
        val old = runBlocking { model.categorySnapshot(source) }
        val rename = CategoryEdit(CategoryAction.RENAME, setOf("Private label"), renameFrom = "Work")
        val preview = rename.plan(old, hidden)
        model.editCategories(source, preview)
        settle()
        assertEquals(setOf("Private label"), state.encryptedCalendars.single().hiddenCategories)
        assertTrue(events.none { it.title == "Hidden" })
        val ungrouped = CalendarSource(0, true)
        val rows = runBlocking { model.categorySnapshot(ungrouped) }
        assertEquals(setOf(personal.id), rows.keys)
        model.editCategories(ungrouped, CategoryEdit(CategoryAction.ADD, setOf("Personal tag")).plan(rows, emptySet()))
        settle()
        assertEquals(mapOf("Personal tag" to 1), state.encryptedCategoryCounts[0L])
        model.lock()
        settle()
        assertVaultStateCleared()
        assertThrows(IllegalStateException::class.java) { runBlocking { model.categorySnapshot(source) } }
        model.editCategories(source, preview) { fail("Updated a locked collection") }
        assertTrue(app.graph.settings.load().calendarRules.isEmpty())
        assertTrue(app.graph.system.exportEvents(ordinary.calendarId).single().categories.isEmpty())
        authenticate()
        assertEquals(listOf("Private label"), vault.events().single { it.importId != null }.categories)
        assertEquals(listOf("Personal tag"), vault.events().single { it.importId == null }.categories)
    }

    @Test fun staleBulkCategoriesDoNotOverwriteIndependentEditsOrFilterChanges() {
        val event = createOrdinaryEvent()
        val source = CalendarSource(event.calendarId, false)
        val rows = runBlocking { model.categorySnapshot(source) }
        val plan = CategoryEdit(CategoryAction.ADD, setOf("Planned")).plan(rows, emptySet())
        model.filter(CalendarFilters(categories = setOf("Newer")))
        val newer = app.graph.system.save(event.copy(categories = listOf("Newer")), event)
        model.editCategories(source, plan) { fail("Stale category snapshot") }
        settle()
        assertTrue(state.message.orEmpty().contains("Could not update categories"))
        assertEquals(setOf("Newer"), state.filters.categories)
        assertEquals(newer, app.graph.system.event(event.id))
    }

    private fun reviewMove(target: EventStorage, source: CalendarSource? = null) {
        model.moves.open(source)
        model.moves.select(target)
        await { state.storageChange?.let { it.count != null || it.error != null } == true }
        assertNull(state.storageChange?.error)
    }

    private fun completeMove() {
        model.moves.confirm()
        settle()
        assertNull(state.storageChange?.error, state.storageChange)
        assertNull(state.editor)
    }

    @Test fun storageChangeRequiresSavedEventAndExplicitConfirmationAfterUnlock() {
        val system = createOrdinaryEvent()
        model.open(system)
        await { state.editor != null }
        val saved = state.editor!!.original
        model.draft(saved.copy(title = "Unsaved"))
        model.moves.open()
        assertNull(state.storageChange)
        assertEquals("Unsaved", state.editor?.draft?.title)
        model.draft(saved)
        reviewMove(EventStorage.ENCRYPTED)
        model.moves.confirm()
        assertFalse(state.calendarBusy)
        authenticate()
        assertEquals(saved, state.editor?.draft)
        assertEquals(EventStorage.ENCRYPTED, state.storageChange?.target)
        assertTrue(app.graph.vault.events().isEmpty())
        assertEquals(listOf(saved.title), providerTitles())
        completeMove()
        val protected = app.graph.vault.events().single()
        assertTrue(providerTitles().isEmpty())
        assertEquals(saved.title, protected.title)
        model.open(protected)
        reviewMove(EventStorage.SYSTEM)
        model.lock()
        settle()
        assertNull(state.storageChange)
        model.moves.confirm()
        assertTrue(providerTitles().isEmpty())
        authenticate()
        model.open(protected)
        reviewMove(EventStorage.PRIVATE)
        completeMove()
        assertTrue(app.graph.vault.events().isEmpty())
        val privateEvent = app.graph.privateCalendars.exportEvents(state.privateCalendars.single().id).single()
        model.open(privateEvent)
        await { state.editor != null }
        reviewMove(EventStorage.SYSTEM)
        completeMove()
        assertTrue(app.graph.privateCalendars.exportEvents(privateEvent.calendarId).isEmpty())
        assertEquals(saved.title, app.graph.system.exportEvents(saved.calendarId).single().title)
    }

    @Test fun storageChangeCanSplitOneOccurrenceThenThePastAndMoveTheRemainingSeries() {
        authenticate()
        val files = app.graph.attachments
        val file = files.store("Agenda.txt", "text/plain", "meeting".byteInputStream())
        val day = state.date
        val personal = state.privateCalendars.single()
        val source = app.graph.privateCalendars.save(Event(calendarId = personal.id, title = "Meeting",
            start = day.atTime(9, 0), end = day.atTime(10, 0), attachments = listOf(file),
            reminders = listOf(30), categories = listOf("Work")).withRecurrence("FREQ=DAILY;COUNT=6"))
        model.resume()
        settle()
        fun review(date: Long) {
            model.open(events.single { it.isPrivate && it.firstDay == day.plusDays(date) })
            await { state.editor != null }
            reviewMove(EventStorage.ENCRYPTED)
            assertEquals(SeriesScope.THIS, state.storageChange?.scope)
        }
        review(2)
        completeMove()
        val exception = app.graph.vault.events().single()
        assertEquals(Repeat.NONE, exception.repeat)
        assertEquals(day.plusDays(2), exception.firstDay)
        val newFile = exception.attachments.single()
        assertNotEquals(file.id, newFile.id)
        assertArrayEquals(files.read(file), files.read(newFile))
        assertEquals(listOf(day.plusDays(2)), app.graph.privateCalendars.event(source.id)?.excludedDates)
        review(3)
        model.moves.scope(SeriesScope.PAST)
        completeMove()
        val past = app.graph.vault.events().single { it.repeat != Repeat.NONE }
        assertEquals(day.plusDays(3), past.repeatUntil)
        assertEquals(listOf(day.plusDays(2)), past.excludedDates)
        assertEquals(day.plusDays(4), app.graph.privateCalendars.event(source.id)?.firstDay)
        review(5)
        model.moves.scope(SeriesScope.ALL)
        completeMove()
        assertNull(app.graph.privateCalendars.event(source.id))
        assertEquals(6, events.size)
        assertEquals(6, events.map { it.firstDay }.distinct().size)
        assertTrue(events.all { it.encrypted && it.reminders == listOf(30) && it.categories == listOf("Work") })
        assertEquals(3, app.graph.vault.events().map { it.attachments.single().id }.distinct().size)
        assertThrows(IllegalArgumentException::class.java) { files.read(file) }
    }

    @Test fun storageChangeMovesFutureSystemEventsWithLocalRemindersIntoChosenCalendar() {
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.resume()
        settle()
        val day = state.date
        val id = app.graph.privateCalendars.importCalendar("Work", blue, emptyList())
        val series = app.graph.system.save(Event(calendarId = state.systemTarget, title = "Shift",
            start = day.atTime(9, 0), end = day.atTime(10, 0)).withRecurrence("FREQ=DAILY;COUNT=5"))
        val times = listOf(15, 120)
        model.setPreferences(state.preferences.copy(extraReminders = mapOf(series.reminderKey to times)))
        settle()
        model.open(series.atSeriesDate(day.plusDays(2)))
        await { state.editor != null }
        reviewMove(EventStorage.PRIVATE)
        model.moves.scope(SeriesScope.FUTURE)
        model.moves.destination(id)
        completeMove()
        val late = app.graph.privateCalendars.exportEvents(id).single()
        assertEquals(day.plusDays(2), late.firstDay)
        assertEquals(3, late.repeatRule.count)
        assertEquals(times, late.reminders)
        assertEquals(day.plusDays(1), app.graph.system.event(series.id)?.repeatUntil)
        assertEquals(times, state.preferences.extraReminders[series.reminderKey])
    }

    @Test fun storageChangeMovesWholeCalendarToAndFromAndroidIncludingHiddenCategories() {
        createOrdinaryEvent()
        val rule = CalendarRule(blue, listOf(25), listOf(-360), setOf("Hidden"))
        val source = state.systemTarget
        val saved = app.graph.system.exportEvents(source).single()
        app.graph.system.save(saved.copy(id = 0, title = "Hidden", categories = listOf("Hidden")))
        model.setPreferences(state.preferences.withRule(source, rule))
        settle()
        reviewMove(EventStorage.PRIVATE, CalendarSource(source, false))
        assertEquals(2, state.storageChange?.count)
        completeMove()
        assertTrue(app.graph.system.exportEvents(source).isEmpty())
        val transferred = state.privateCalendars.single { it.imported }
        assertEquals(2, transferred.eventCount)
        assertEquals(rule.copy(color = null), state.preferences.calendarRules[transferred.id])
        reviewMove(EventStorage.SYSTEM, CalendarSource(transferred.id, false))
        completeMove()
        assertTrue(state.privateCalendars.none { it.id == transferred.id })
        val destination = state.calendars.single { it.id != source }
        assertNotEquals(transferred.name, destination.name)
        assertEquals(setOf("Ordinary", "Hidden"), app.graph.system.exportEvents(destination.id).map { it.title }.toSet())
        assertEquals(rule.copy(color = null), state.preferences.calendarRules[destination.id])
        reviewMove(EventStorage.PRIVATE, CalendarSource(destination.id, false))
        completeMove()
        assertTrue(state.calendars.none { it.id == destination.id })
    }
}
