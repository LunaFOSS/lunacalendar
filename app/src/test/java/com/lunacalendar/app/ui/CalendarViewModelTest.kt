package com.lunacalendar.app.ui

import android.app.AlarmManager
import android.net.Uri
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.data.CalendarRequest
import com.lunacalendar.app.model.CalendarFilters
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.CalendarSource
import com.lunacalendar.app.model.Prompt
import com.lunacalendar.app.model.withRule
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.Repeat
import com.lunacalendar.core.SeriesScope
import java.io.ByteArrayOutputStream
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
internal class CalendarViewModelTest : CalendarViewModelFixture() {
    @Test fun privateDraftAndSeriesNeedNeitherVaultNorCalendarAccess() {
        val personal = state.privateCalendars.single()
        val rule = CalendarRule(timedReminders = listOf(15), allDayReminders = listOf(-480))
        model.setPreferences(state.preferences.withRule(personal.id, rule))
        settle()
        model.new(hour = 10)
        assertEquals(EventStorage.SYSTEM, state.editor?.draft?.storage)
        model.changeStorage(EventStorage.PRIVATE)
        val event = checkNotNull(state.editor).draft.copy(title = "Lunch", repeat = Repeat.DAILY,
            repeatUntil = state.date.plusDays(3), categories = listOf("Friends"), url = "https://example.org/lunch")
        assertEquals(personal.id, event.calendarId)
        assertEquals(listOf(15), event.reminders)
        model.draft(event)
        model.changeStorage(EventStorage.ENCRYPTED)
        assertEquals(Prompt.CREATE, state.prompt)
        model.prompt(null)
        assertEquals(event, state.editor?.draft)
        model.save(event)
        settle()
        assertNull(state.editor)
        assertTrue(state.preferences.extraReminders.isEmpty())
        assertEquals(4, events.size)
        val occurrence = events.single { it.firstDay == event.firstDay.plusDays(1) }
        model.open(occurrence)
        await { state.editor != null }
        val edit = checkNotNull(state.editor)
        assertNotNull(edit.series)
        model.changeStorage(EventStorage.SYSTEM)
        model.draft(edit.draft.copy(calendarId = -1))
        assertEquals(edit, state.editor)
        model.save(edit.draft.copy(title = "Brunch"), SeriesScope.THIS)
        settle()
        assertEquals(1, events.count { it.title == "Brunch" })
        assertEquals(3, events.count { it.title == "Lunch" })
        assertTrue(events.all { it.isPrivate && it.url == event.url })
        model.search("Brunch")
        settle()
        val single = events.single()
        model.handle(CalendarRequest.Open(single.id, isPrivate = true))
        await { state.editor != null }
        model.delete(checkNotNull(state.editor).original)
        settle()
        assertTrue(events.none { it.title == "Brunch" })
        assertTrue(providerTitles().isEmpty())
        assertFalse(state.vaultExists || state.calendarAccess)
    }

    @Test fun sameIdsKeepThreeIndependentRecordsAndDeletingVaultRetainsLocalFiles() {
        val system = createOrdinaryEvent()
        model.new(hour = 10)
        model.changeStorage(EventStorage.PRIVATE)
        val local = checkNotNull(state.editor).draft.copy(title = "Journal", color = orange)
        model.draft(local)
        model.save(local)
        settle()
        val stored = events.single { it.isPrivate }
        val file = attachTo(stored, "Journal attachment")
        authenticate()
        val encrypted = createEncryptedEvent()
        assertEquals(system.id, encrypted.id)
        assertEquals(system.id, stored.id)
        assertEquals(EventStorage.entries, events.map { it.storage })
        val selector = CalendarFilters(calendars = setOf(CalendarSource(stored.calendarId, false)))
        assertEquals("Journal", selector.applyTo(state.schedule).values.flatten().single().title)
        model.open(stored)
        await { state.editor != null }
        model.lock()
        settle()
        assertTrue(checkNotNull(state.editor).draft.isPrivate)
        model.closeEditor()
        model.deleteVault()
        settle()
        assertFalse(state.vaultExists)
        assertEquals("Journal attachment", app.graph.attachments.read(file).decodeToString())
        assertEquals(listOf(system.title), providerTitles())
        assertEquals(listOf(EventStorage.SYSTEM, EventStorage.PRIVATE), events.map { it.storage })
        shadowOf(app).denyPermissions(*calendarPermissions)
        model.resume()
        settle()
        assertEquals("Journal", events.single().title)
    }

    @Test fun savingToHiddenPrivateCalendarDoesNotExposeItOrReenableAlarms() {
        val id = state.privateCalendars.single().id
        model.setPreferences(state.preferences.copy(hiddenCalendars = setOf(id)))
        settle()
        model.new(hour = 10)
        model.changeStorage(EventStorage.PRIVATE)
        val event = checkNotNull(state.editor).draft.copy(title = "Hidden", reminders = listOf(15))
        model.draft(event)
        model.save(event)
        settle()
        assertTrue(events.isEmpty())
        assertEquals(setOf(id), app.graph.settings.load().hiddenCalendars)
        assertEquals("Saved to a hidden calendar", state.message)
        assertEquals("Hidden", app.graph.privateCalendars.exportEvents(id).single().title)
        model.setPreferences(state.preferences.copy(hiddenCalendars = emptySet()))
        settle()
        assertEquals("Hidden", events.single().title)
    }

    @Test fun colorsAndEditsAreIndependentForOrdinaryAndEncryptedEventsWithMatchingIds() {
        val ordinary = createOrdinaryEvent()
        authenticate()
        val encrypted = createEncryptedEvent()
        assertEquals(ordinary.id, encrypted.id)
        assertEquals(listOf(ordinary, encrypted), events)
        assertEquals(listOf(orange, blue), events.map { it.color })
        model.search(" ")
        settle()
        assertEquals(listOf(ordinary, encrypted), events)
        model.search(null)
        settle()
        model.open(encrypted)
        assertEquals(encrypted, state.editor?.original)
        model.changeStorage(EventStorage.SYSTEM)
        assertEquals(encrypted, state.editor?.draft)
        model.save(encrypted.copy(calendarId = ordinary.calendarId))
        model.delete(encrypted.copy(calendarId = ordinary.calendarId))
        settle()
        assertEquals(encrypted, state.editor?.original)
        assertEquals(listOf(ordinary.title), providerTitles())

        model.lock()
        assertVaultStateCleared()
        settle()
        assertEquals(listOf(ordinary), events)
        model.open(encrypted)
        assertNull(state.editor)
        model.handle(CalendarRequest.Open(encrypted.id))
        await { state.editor != null }
        assertEquals(ordinary, state.editor?.original)
        val edited = ordinary.copy(title = "Revision", color = blue)
        model.draft(edited)
        model.background()
        assertEquals(edited, state.editor?.draft)
        model.resume()
        model.save(edited)
        settle()
        assertNull(state.editor)
        assertEquals(listOf(edited.title), providerTitles())
        authenticate()
        assertEquals(listOf(edited, encrypted), events)
        assertEquals(listOf(encrypted), app.graph.vault.events())
    }

    @Test fun backgroundClearsSearchAndRestoresOnlyTheUnsavedDraftAfterAuthentication() {
        authenticate()
        val original = createEncryptedEvent()
        model.search(original.notes)
        settle()
        assertEquals(listOf(original), events)
        model.open(original)
        val changed = original.copy(title = "Unsaved title", location = "Unsaved location")
        model.draft(changed)
        model.background()
        assertVaultStateCleared()
        model.resume()
        settle()
        model.unlock()
        assertEquals(Prompt.UNLOCK, state.prompt)
        val wrong = "wrong password".toCharArray()
        model.authenticate(wrong)
        settle()
        assertTrue(wrong.all { it == '\u0000' })
        assertNotNull(state.error)
        assertVaultStateCleared()
        model.authenticate(password)
        settle()
        assertTrue(state.unlocked)
        assertNull(state.error)
        assertEquals(original, state.editor?.original)
        assertEquals(changed, state.editor?.draft)
        assertEquals(listOf(original), events)
        model.save(changed)
        settle()
        model.background()
        authenticate()
        assertNull(state.editor)
        assertEquals(listOf(changed), events)
        assertTrue(providerTitles().isEmpty())
    }

    @Test fun cancellingEncryptionPreservesTheOrdinaryDraftAndOnlyAuthenticationChecksIt() {
        val time = state.date.atTime(12, 0)
        val imported = Event(calendarId = -1, title = "Incoming event", start = time, end = time.plusHours(1), color = orange)
        model.handle(CalendarRequest.Insert(imported))
        assertNull(state.prompt)
        assertEquals(imported, state.editor?.draft)
        model.changeStorage(EventStorage.ENCRYPTED)
        assertEquals(Prompt.CREATE, state.prompt)
        assertEquals(imported, state.editor?.draft)
        model.prompt(null)
        assertFalse(state.unlocked)
        assertEquals(imported, state.editor?.draft)
        val encrypted = imported.copy(calendarId = 0)
        model.draft(encrypted)
        assertEquals(imported, state.editor?.draft)
        model.changeStorage(EventStorage.ENCRYPTED)
        model.authenticate(password)
        settle()
        assertEquals(encrypted, state.editor?.draft)
        val waiting = encrypted.copy(notes = "Private draft")
        model.draft(waiting)
        model.background()
        assertVaultStateCleared()
        assertNull(state.prompt)
        authenticate()
        assertEquals(imported, state.editor?.original)
        assertEquals(waiting, state.editor?.draft)
        assertFalse(state.calendarAccess)
        model.changeStorage(EventStorage.SYSTEM)
        assertEquals(waiting.copy(calendarId = -1), state.editor?.draft)
        assertTrue(providerTitles().isEmpty())
        assertTrue(app.graph.vault.events().isEmpty())
    }

    @Test fun startingAnotherEncryptedDraftWhileLockedPreservesBothDrafts() {
        authenticate()
        model.new(hour = 10)
        model.changeStorage(EventStorage.ENCRYPTED)
        val first = checkNotNull(state.editor).draft.copy(title = "First private draft")
        model.draft(first)
        model.background()
        model.resume()
        settle()
        model.new(hour = 13)
        assertFalse(checkNotNull(state.editor).draft.encrypted)
        model.changeStorage(EventStorage.ENCRYPTED)
        model.authenticate(password)
        settle()
        val second = checkNotNull(state.editor).draft.copy(title = "Second private draft")
        assertTrue(second.encrypted)
        model.draft(second)
        model.background()
        assertVaultStateCleared()
        authenticate()
        assertEquals(second, state.editor?.draft)
        model.save(second)
        settle()
        assertEquals(first, state.editor?.draft)
        model.closeEditor()
        assertNull(state.editor)
        assertEquals(listOf(second.title), events.map { it.title })
        assertTrue(providerTitles().isEmpty())
    }

    @Test fun grantingAccessUpdatesAnOrdinaryDraftWithoutChangingItsContentsOrSavingIt() {
        assertTrue(model.requestOnStart())
        model.accessResult(explicit = false)
        assertFalse(model.requestOnStart())
        assertNull(state.prompt)
        model.new(hour = 14)
        val draft = checkNotNull(state.editor).draft.copy(title = "Meeting", color = blue)
        assertFalse(draft.encrypted)
        model.draft(draft)
        model.accessResult(explicit = true)
        assertEquals(Prompt.PERMISSION, state.prompt)
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.resume()
        settle()
        assertNull(state.prompt)
        assertTrue(state.systemTarget > 0)
        assertEquals(draft.copy(calendarId = state.systemTarget), state.editor?.draft)
        assertTrue(providerTitles().isEmpty())
    }

    @Test fun accountEventsAreVisibleByDefaultButReadOnlyAndCanBeDisabled() {
        val local = createOrdinaryEvent()
        val account = provider.accountCalendar()
        val id = provider.accountEvent(account, Event(title = "Planning", start = state.date.atTime(13, 0),
            end = state.date.atTime(14, 0), reminders = listOf(15)))
        model.resume()
        settle()
        val prefs = state.preferences
        assertTrue(prefs.showAccountCalendars)
        assertTrue(state.accountCalendars.single().isAccount)
        assertFalse(state.accountCalendars.single().writable)
        assertEquals(listOf(local.calendarId), state.calendars.map { it.id })
        assertEquals(local.calendarId, state.systemTarget)
        val work = events.single { it.calendarId == account }
        assertEquals(listOf(15), work.reminders)
        model.open(work)
        await { state.editor != null }
        assertTrue(checkNotNull(state.editor).isAccount)
        assertFalse(checkNotNull(state.editor).draft.editable)
        assertFalse(model.beginEventExport())
        model.closeEditor()

        model.setPreferences(prefs.copy(hiddenCalendars = setOf(account)))
        settle()
        assertEquals(listOf(local), events)
        model.setPreferences(prefs.copy(calendarRules = mapOf(account to CalendarRule(color = blue))))
        settle()
        assertEquals(blue, events.single { it.calendarId == account }.color)
        model.filter(CalendarFilters(calendars = setOf(CalendarSource(account, false))))
        assertEquals("Planning", state.filters.applyTo(state.schedule).values.flatten().single().title)

        model.setPreferences(prefs.copy(showAccountCalendars = false))
        assertEquals(listOf(local), events)
        assertNull(state.filters.calendars)
        settle()
        assertFalse(app.graph.settings.load().showAccountCalendars)
        assertTrue(state.accountCalendars.isEmpty())
        assertEquals(listOf(local), events)
        model.handle(CalendarRequest.Open(id))
        await { state.message == "Event unavailable" }
        assertNull(state.editor)
        model.clearMessage()
        model.setPreferences(prefs)
        settle()
        model.handle(CalendarRequest.Open(id))
        await { state.editor?.isAccount == true }
        shadowOf(app).denyPermissions(*calendarPermissions)
        model.resume()
        assertNull(state.editor)
        settle()
        assertTrue(state.accountCalendars.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test fun accountReadFailureLeavesLocalEventsAvailableAndCanBeRetried() {
        val local = createOrdinaryEvent()
        provider.accountEvent(provider.accountCalendar(), local.copy(id = 0, title = "Work"))
        provider.denyAccountQueries = true
        model.resume()
        settle()
        assertTrue(state.accountsUnavailable)
        assertEquals(listOf(local), events)
        model.setPreferences(state.preferences.copy(showAccountCalendars = false))
        settle()
        assertFalse(state.accountsUnavailable)
        assertEquals(listOf(local), events)
        model.setPreferences(state.preferences.copy(showAccountCalendars = true))
        settle()
        assertTrue(state.accountsUnavailable)
        provider.denyAccountQueries = false
        model.retryCalendars()
        settle()
        assertFalse(state.accountsUnavailable)
        assertEquals(setOf("Ordinary", "Work"), events.map { it.title }.toSet())
    }

    @Test fun accountRepeatsOpenAtTheSelectedInstanceFromCalendarAndAndroid() {
        val day = state.date
        val start = day.atTime(12, 0)
        val id = provider.accountEvent(provider.accountCalendar(), Event(title = "Meeting", start = start.minusWeeks(5),
            end = start.minusWeeks(5).plusHours(1), repeat = Repeat.WEEKLY))
        val begin = start.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        provider.instance(id, begin, begin + 3_600_000)
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.resume()
        settle()
        model.open(events.single { it.start == start })
        await { state.editor != null }
        assertEquals(start, state.editor?.draft?.start)
        model.closeEditor()
        model.handle(CalendarRequest.Open(id, begin))
        await { state.editor != null }
        assertEquals(start, state.editor?.draft?.start)
        assertEquals(false, state.editor?.draft?.editable)
    }

    @Test fun permissionChangesAndCalendarVisibilityNeverMovePrivateEntriesToTheProvider() {
        val ordinary = createOrdinaryEvent()
        authenticate()
        val encrypted = createEncryptedEvent()
        val preferences = state.preferences
        model.setPreferences(preferences.copy(hiddenCalendars = setOf(ordinary.calendarId)))
        settle()
        assertTrue(state.unlocked)
        assertEquals(listOf(encrypted), events)
        model.setPreferences(preferences)
        shadowOf(app).denyPermissions(*calendarPermissions)
        model.resume()
        settle()
        assertFalse(state.calendarAccess)
        assertTrue(state.calendars.isEmpty())
        assertEquals(listOf(encrypted), events)
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.resume()
        settle()
        assertTrue(state.calendarAccess)
        assertEquals(listOf(ordinary, encrypted), events)
        assertEquals(listOf(ordinary.title), providerTitles())
    }

    @Test fun backgroundDuringUnlockAndClearingTheModelBothInvalidateOutstandingRequests() {
        authenticate()
        val encrypted = createEncryptedEvent()
        model.lock()
        model.unlock()
        model.authenticate(password)
        model.background()
        await { job.children.none() }
        assertVaultStateCleared()
        assertFalse(state.working)
        authenticate()
        assertEquals(listOf(encrypted), events)
        model.search(encrypted.title)
        model.open(encrypted)
        models.clear()
        await { job.isCompleted }
        assertVaultStateCleared()
    }

    @Test fun lockDuringSaveLeavesEitherTheSavedEventOrARecoverableDraft() {
        authenticate()
        model.new(hour = 10)
        model.changeStorage(EventStorage.ENCRYPTED)
        val event = checkNotNull(state.editor).draft.copy(title = "Interrupted save")
        model.draft(event)
        model.save(event)
        model.background()
        await { job.children.none() }
        assertVaultStateCleared()
        authenticate()
        val retained = events + listOfNotNull(state.editor?.draft)
        assertEquals(listOf(event), retained.map { it.copy(id = 0) })
        assertTrue(providerTitles().isEmpty())
    }

    @Test fun lockingAfterCommitBeforeTheEditorClosesStillReplacesAndRemovesAlarms() {
        authenticate()
        await { job.children.none() }
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        model.new(day = state.today.plusDays(1), hour = 11)
        model.changeStorage(EventStorage.ENCRYPTED)
        val event = checkNotNull(state.editor).draft.copy(title = "Appointment", reminders = listOf(10))
        model.draft(event)
        model.save(event)
        backgroundAfterCommit { it.isNotEmpty() }
        assertEquals(event.start.atZone(ZoneId.systemDefault()).minusMinutes(10).toInstant().toEpochMilli(),
            alarms.scheduledAlarms.single().triggerAtMs)
        authenticate()
        await { job.children.none() }
        assertNull(state.editor)
        val saved = app.graph.vault.events().single()
        model.open(saved)
        model.delete(saved)
        backgroundAfterCommit { it.isEmpty() }
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test fun filePickerRestoresOnlyAfterUnlockAndExportsAnAuthenticatedCopy() {
        val bytes = "test attachment contents".toByteArray()
        val source = Uri.parse("content://test.files/source")
        val output = Uri.parse("content://test.files/copy")
        val result = java.io.ByteArrayOutputStream()
        val resolver = shadowOf(app.contentResolver)
        resolver.registerInputStream(source, bytes.inputStream())
        resolver.registerOutputStream(output, result)
        authenticate()
        val saved = createEncryptedEvent()
        model.open(saved)
        assertTrue(model.beginDocument(null))
        model.background()
        assertVaultStateCleared()
        model.resume()
        model.documentResult(source)
        assertEquals(Prompt.UNLOCK, state.prompt)
        assertNull(state.editor)
        model.authenticate(password)
        settle()
        val draft = checkNotNull(state.editor).draft
        assertNull(state.editor?.error)
        assertArrayEquals(bytes, app.graph.attachments.read(draft.attachments.single()))
        model.save(draft)
        settle()
        model.background()
        assertVaultStateCleared()
        authenticate()
        model.open(events.single())
        assertEquals(draft, state.editor?.draft)
        val file = draft.attachments.single()
        assertTrue(model.beginDocument(file))
        model.background()
        model.resume()
        model.documentResult(output)
        assertEquals(Prompt.UNLOCK, state.prompt)
        assertEquals(0, result.size())
        model.authenticate(password)
        settle()
        assertArrayEquals(bytes, result.toByteArray())
        model.draft(saved)
        model.save(saved)
        settle()
        await { job.children.none() }
        assertFalse(app.noBackupFilesDir.resolve("attachments").resolve(file.id).exists())
        assertTrue(app.graph.vault.events().single().attachments.isEmpty())
        assertTrue(providerTitles().isEmpty())
    }

    @Test fun systemAppearanceAndWeekNumbersPersistAndPermissionIsRequestedOnce() {
        assertTrue(model.firstNotificationRequest())
        assertFalse(model.firstNotificationRequest())
        assertEquals(com.lunacalendar.app.model.ThemeMode.SYSTEM, state.preferences.theme)
        assertEquals(com.lunacalendar.app.model.Accent.SYSTEM, state.preferences.accent)
        assertFalse(state.preferences.weekNumbers)
        model.setPreferences(state.preferences.copy(weekNumbers = true))
        settle()
        assertTrue(app.graph.settings.load().weekNumbers)
    }
}
