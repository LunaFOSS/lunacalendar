package com.lunacalendar.app.ui

import android.net.Uri
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.ExportOptions
import com.lunacalendar.app.model.Prompt
import com.lunacalendar.app.model.RestoreOptions
import com.lunacalendar.app.model.RestoreTarget
import com.lunacalendar.app.model.Transfer
import com.lunacalendar.app.model.TransferFile
import com.lunacalendar.app.model.asRule
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.BackupCalendar
import com.lunacalendar.core.CalendarBackup
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import com.lunacalendar.core.readCalendarBackup
import com.lunacalendar.core.readICalendar
import com.lunacalendar.core.readPlainCalendarBackup
import com.lunacalendar.core.writeCalendarBackup
import java.io.ByteArrayOutputStream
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
internal class CalendarTransferViewModelTest : CalendarViewModelFixture() {
    @Test fun exportWaitsForTheCurrentCalendarListBeforeResolvingAllSources() {
        createOrdinaryEvent()
        authenticate()
        createEncryptedEvent()
        model.transfers.exportMenu()
        // A nonblank query keeps the refresh pending until the paused main looper advances.
        model.search("Encrypted")
        assertTrue(state.loading)
        assertFalse(model.transfers.beginTransfer(TransferFile.BACKUP))
        settle()
        assertEquals(setOf(0L), state.encryptedCategoryCounts.keys)
        assertTrue(model.transfers.beginTransfer(TransferFile.BACKUP))
        model.transfers.transferResult(null)
        assertEquals(setOf(0L), state.exportOptions.encryptedCalendars)
    }

    private fun pickOutput(kind: TransferFile, options: ExportOptions? = null): ByteArrayOutputStream {
        val bytes = ByteArrayOutputStream()
        val output = Uri.parse("content://test.files/export")
        shadowOf(app.contentResolver).registerOutputStream(output, bytes)
        model.settings(true)
        if (kind == TransferFile.SETTINGS) {
            model.transfers.exportSettings()
        } else {
            model.transfers.exportMenu()
            val initial = state.exportOptions
            model.transfers.setExportOptions(options ?: initial.copy(format = kind,
                encryptedCalendars = if (kind == TransferFile.ICS) emptySet() else initial.encryptedCalendars))
        }
        assertTrue(model.transfers.beginTransfer(kind))
        model.background()
        model.resume()
        model.transfers.transferResult(output)
        settle()
        return bytes
    }

    private fun checkBackupCounts(systemEvents: Int, encryptedEvents: Int, systemCalendars: Int) {
        val page = state.transfer as Transfer.Restore
        assertFalse(page.plain)
        assertEquals(systemEvents, page.groups.filter { it.storage == EventStorage.SYSTEM }.sumOf { it.count })
        assertEquals(encryptedEvents, page.groups.filter { it.storage == EventStorage.ENCRYPTED }.sumOf { it.count })
        assertEquals(systemCalendars, page.groups.count { it.storage == EventStorage.SYSTEM })
        assertTrue(page.groups.none { it.storage == EventStorage.PRIVATE })
    }

    private fun restoreAll(allEncrypted: Boolean, mergeMatchingCalendars: Boolean = true) {
        val page = state.transfer as Transfer.Restore
        model.transfers.restoreBackup(RestoreOptions(page.groups.indices.toSet(),
            if (allEncrypted) RestoreTarget.ENCRYPTED else RestoreTarget.ORIGINAL,
            mergeMatchingCalendars = mergeMatchingCalendars))
    }

    @Test fun deletingLockedVaultWithoutProviderPermissionProtectsSystemAttachments() {
        val ordinary = attachTo(createOrdinaryEvent(), "Public attachment")
        authenticate()
        val secret = attachTo(createEncryptedEvent(), "Encrypted attachment")
        model.background()
        shadowOf(app).denyPermissions(*calendarPermissions)
        model.resume()
        settle()
        assertTrue(state.vaultExists && !state.unlocked)
        model.deleteVault()
        settle()
        assertFalse(app.graph.vault.exists())
        assertFalse(app.noBackupFilesDir.resolve("attachments").resolve(secret.id).exists())
        assertEquals("Public attachment", app.graph.attachments.read(ordinary).decodeToString())
        assertEquals(listOf("Ordinary"), providerTitles())
    }

    @Test fun plainExportOmitsVaultByDefaultAndRequiresUnlockAndConfirmationToIncludeIt() {
        createOrdinaryEvent()
        authenticate()
        createEncryptedEvent()
        val ordinary = pickOutput(TransferFile.ICS).toByteArray()
        assertNull(state.prompt)
        assertEquals("Calendar exported", state.message)
        assertEquals(listOf("Ordinary"), readICalendar(ordinary.inputStream()).events.map { it.title })
        val all = pickOutput(TransferFile.ICS, ExportOptions(TransferFile.ICS))
        assertEquals(Prompt.UNLOCK, state.prompt)
        model.transfers.exportPlaintext()
        assertEquals(0, all.size())
        model.authenticate(password)
        settle()
        assertEquals(Transfer.ConfirmPlaintext, state.transfer)
        assertEquals(0, all.size())
        model.transfers.exportPlaintext()
        settle()
        assertEquals(listOf("Ordinary", "Encrypted"), readICalendar(all.toByteArray().inputStream()).events.map { it.title })
    }

    @Test fun ambiguousMatchLeavesBackupOpenAndNeverGuessesBetweenCalendars() {
        val privateCalendars = app.graph.privateCalendars
        privateCalendars.importCalendar("Personal", blue, emptyList())
        val start = state.date.atTime(9, 0)
        val event = Event(id = 1, calendarId = -2, title = "Private notes", start = start, end = start.plusHours(1))
        val backup = CalendarBackup(listOf(BackupCalendar("Personal", blue, EventStorage.PRIVATE, listOf(event))))
        model.transfers.stage(backup, plain = true)
        restoreAll(allEncrypted = false)
        settle()
        assertEquals("Multiple calendars match. Rename one or turn off merging.", state.message)
        assertTrue(state.transfer is Transfer.Restore)
        assertEquals(listOf(0, 0), privateCalendars.calendars().map { it.eventCount })
        restoreAll(allEncrypted = false, mergeMatchingCalendars = false)
        settle()
        assertEquals("Backup imported", state.message)
        assertNull(state.transfer)
        assertEquals(listOf(0, 0, 1), privateCalendars.calendars().map { it.eventCount })
    }

    @Test fun privatePlaintextExportAndOriginalRestoreWorkWithoutSystemAccessOrAVault() {
        val start = state.date.atTime(9, 0)
        val calendar = state.privateCalendars.single()
        val original = app.graph.privateCalendars.save(Event(calendarId = calendar.id, title = "Private notes",
            start = start, end = start.plusHours(1), reminders = listOf(60)))
        model.background()
        model.resume()
        settle()
        assertFalse(state.calendarAccess)
        for (format in listOf(TransferFile.ICS, TransferFile.PLAIN)) {
            val output = pickOutput(format)
            assertEquals(Transfer.ConfirmPlaintext, state.transfer)
            assertNull(state.prompt)
            assertEquals(0, output.size())
            model.transfers.exportPlaintext()
            settle()
            val bytes = output.toByteArray()
            if (format == TransferFile.ICS) {
                assertEquals("Private notes", readICalendar(bytes.inputStream()).events.single().title)
            } else {
                val uri = Uri.parse("content://test.files/private.lunacal")
                app.graph.privateCalendars.delete(original.id, original)
                fun restore() {
                    shadowOf(app.contentResolver).registerInputStream(uri, bytes.inputStream())
                    model.readCalendar(uri)
                    settle()
                    val staged = state.transfer as Transfer.Restore
                    assertEquals(EventStorage.PRIVATE, staged.groups.single().storage)
                    model.transfers.restoreBackup(RestoreOptions(setOf(0), RestoreTarget.PRIVATE))
                    settle()
                    assertEquals(calendar.id, state.privateCalendars.single().id)
                    assertEquals("Private notes", app.graph.privateCalendars.exportEvents(calendar.id).single().title)
                }
                restore()
                assertEquals("Backup imported", state.message)
                assertTrue(state.requestImportNotifications)
                restore()
                assertEquals("Backup imported. Skipped 1 identical event.", state.message)
                assertFalse(state.requestImportNotifications)
            }
        }
        assertTrue(providerTitles().isEmpty())
        assertFalse(state.vaultExists)
    }

    @Test fun movingFromEncryptedToPrivateOrPrivateToSystemRequiresConfirmationOnRestore() {
        val system = createOrdinaryEvent()
        val original = system.copy(calendarId = 0)
        val group = BackupCalendar("Test", blue, EventStorage.ENCRYPTED, listOf(original))
        model.transfers.stage(CalendarBackup(listOf(group)), plain = true)
        val toPrivate = RestoreOptions(setOf(0), RestoreTarget.PRIVATE)
        model.transfers.restoreBackup(toPrivate)
        settle()
        assertTrue(state.transfer is Transfer.Restore)
        assertEquals(1, state.privateCalendars.size)
        model.transfers.restoreBackup(toPrivate, confirmLessProtection = true)
        settle()
        val copy = app.graph.privateCalendars.exportEvents(state.privateCalendars.single { it.imported }.id).single()
        val local = group.copy(storage = EventStorage.PRIVATE, events = listOf(copy))
        model.transfers.stage(CalendarBackup(listOf(local)), plain = true)
        val toSystem = RestoreOptions(setOf(0), RestoreTarget.SYSTEM)
        model.transfers.restoreBackup(toSystem)
        settle()
        assertTrue(state.transfer is Transfer.Restore)
        assertEquals(1, providerTitles().size)
        model.transfers.restoreBackup(toSystem, confirmLessProtection = true)
        settle()
        assertEquals(2, providerTitles().size)
    }

    @Test fun mixedBackupReimportsAsCopiesWithNewFileKeysAndPreservesEncryptedGroups() {
        val publicFile = attachTo(createOrdinaryEvent(), "Readable file")
        authenticate()
        val encryptedFile = attachTo(createEncryptedEvent(), "Secret file")
        previewFamilySchedule()
        model.importCalendar("Hidden appointments", blue, CalendarRule(allDayReminders = listOf(-525)), EventStorage.ENCRYPTED)
        settle()
        val source = state.encryptedCalendars.single()
        model.updateEncryptedCalendar(source.id, source.asRule(), visible = false)
        settle()
        val output = pickOutput(TransferFile.BACKUP)
        assertEquals(0, output.size())
        assertEquals(Prompt.UNLOCK, state.prompt)
        model.authenticate(password)
        settle()
        assertEquals(Transfer.SaveBackup, state.transfer)
        val passphrase = "standalone backup"
        val secret = passphrase.toCharArray()
        model.transfers.backupPassword(secret)
        settle()
        assertTrue(secret.all { it == '\u0000' })
        assertEquals("Encrypted backup saved", state.message)
        val bytes = output.toByteArray()
        assertTrue(bytes.isNotEmpty())
        for (marker in listOf("Ordinary", "Secret", "Encrypted", "appointments", "Readable file", "note.txt")) {
            assertFalse(marker, bytes.decodeToString().contains(marker))
        }
        val input = Uri.parse("content://test.files/backup")
        fun supplyBackup() = shadowOf(app.contentResolver).registerInputStream(input, bytes.inputStream())
        model.background()
        model.resume()
        supplyBackup()
        model.readCalendar(input)
        settle()
        assertEquals(Transfer.OpenBackup, state.transfer)
        assertNull(state.importing)
        supplyBackup()
        model.transfers.backupPassword("wrong password".toCharArray())
        settle()
        assertNotNull(state.error)
        assertEquals(listOf("Ordinary"), providerTitles())
        supplyBackup()
        model.transfers.backupPassword(passphrase.toCharArray())
        settle()
        checkBackupCounts(1, 4, 1)
        restoreAll(allEncrypted = false, mergeMatchingCalendars = false)
        assertEquals(Prompt.UNLOCK, state.prompt)
        model.authenticate(password)
        settle()
        assertEquals("Backup imported", state.message)
        assertNull(state.transfer)
        assertEquals(listOf("Ordinary", "Ordinary"), providerTitles())
        val restoredSystem = app.graph.system.exportEvents(state.calendars.single { it.imported }.id).single()
        val file = restoredSystem.attachments.single()
        assertNotEquals(publicFile.id, file.id)
        assertNotEquals(publicFile.key, file.key)
        assertEquals("Readable file", app.graph.attachments.read(file).decodeToString())
        val groups = app.graph.vault.calendars()
        assertEquals(2, groups.size)
        assertEquals(groups.first().copy(id = groups.last().id), groups.last())
        assertFalse(groups.last().visible)
        val entries = app.graph.vault.events()
        assertEquals(8, entries.size)
        val restored = entries.filter { it.importId == null }.last().attachments.single()
        assertNotEquals(encryptedFile.key, restored.key)
        assertEquals("Secret file", app.graph.attachments.read(restored).decodeToString())
        assertTrue(entries.none { it.title == "Ordinary" })
    }

    @Test fun systemOnlyBackupCanBeImportedIntoANewVaultWithoutCalendarPermission() {
        createOrdinaryEvent()
        val out = pickOutput(TransferFile.BACKUP)
        assertEquals(Transfer.SaveBackup, state.transfer)
        model.transfers.backupPassword("export password".toCharArray())
        settle()
        assertEquals("Encrypted backup saved", state.message)
        assertFalse(state.vaultExists)
        model.background()
        shadowOf(app).denyPermissions(*calendarPermissions)
        model.resume()
        val uri = Uri.parse("content://test.files/mixed.lunacal")
        shadowOf(app.contentResolver).registerInputStream(uri, out.toByteArray().inputStream())
        model.readCalendar(uri)
        settle()
        shadowOf(app.contentResolver).registerInputStream(uri, out.toByteArray().inputStream())
        model.transfers.backupPassword("export password".toCharArray())
        settle()
        checkBackupCounts(1, 0, 1)
        restoreAll(allEncrypted = false)
        assertNull(state.prompt)
        restoreAll(allEncrypted = true)
        assertEquals(Prompt.CREATE, state.prompt)
        model.authenticate(password)
        settle()
        assertEquals("Backup imported", state.message)
        assertTrue(app.graph.vault.events().single().encrypted)
        assertEquals("Ordinary", app.graph.vault.events().single().title)
        assertEquals(listOf("Ordinary"), providerTitles())
    }

    @Test fun failedSecondCalendarRollsBackNewGroupsAndFilesAndLeavesTheVaultAlone() {
        val ordinary = createOrdinaryEvent()
        val file = attachTo(ordinary, "Source file")
        authenticate()
        val encryptedEvent = createEncryptedEvent()
        val failure = CalendarBackup(listOf(
            BackupCalendar("Family", blue, EventStorage.ENCRYPTED, listOf(encryptedEvent)),
            BackupCalendar("First", orange, EventStorage.SYSTEM, listOf(ordinary.copy(attachments = listOf(file)))),
            BackupCalendar("Second", blue, EventStorage.SYSTEM, listOf(ordinary.copy(id = 88, calendarId = 11)))),
            mapOf(file.id to app.graph.attachments.read(file)))
        val out = ByteArrayOutputStream()
        writeCalendarBackup(out, failure, "rollback password".toCharArray())
        val uri = Uri.parse("content://test.files/rollback")
        shadowOf(app.contentResolver).registerInputStream(uri, out.toByteArray().inputStream())
        model.readCalendar(uri)
        settle()
        shadowOf(app.contentResolver).registerInputStream(uri, out.toByteArray().inputStream())
        model.transfers.backupPassword("rollback password".toCharArray())
        settle()
        checkBackupCounts(2, 1, 2)
        val before = app.graph.system.calendars()
        provider.failAfterBatch = provider.batches.size + 2
        restoreAll(allEncrypted = false)
        settle()
        assertEquals("Could not import backup", state.message)
        assertEquals(before, app.graph.system.calendars())
        assertEquals(listOf(encryptedEvent), app.graph.vault.events())
        assertEquals(listOf(file.id), app.noBackupFilesDir.resolve("attachments").list()!!.toList())
        assertEquals("Source file", app.graph.attachments.read(file).decodeToString())
    }

    @Test fun lockDropsPendingRestoreAndCancelsItsUnlockRequest() {
        val event = createOrdinaryEvent()
        val out = ByteArrayOutputStream()
        val group = BackupCalendar("Work", blue, EventStorage.SYSTEM, listOf(event))
        writeCalendarBackup(out, CalendarBackup(listOf(group)), password)
        val uri = Uri.parse("content://test.files/pending")
        shadowOf(app.contentResolver).registerInputStream(uri, out.toByteArray().inputStream())
        model.readCalendar(uri)
        settle()
        shadowOf(app.contentResolver).registerInputStream(uri, out.toByteArray().inputStream())
        model.transfers.backupPassword(password)
        settle()
        restoreAll(allEncrypted = true)
        assertEquals(Prompt.CREATE, state.prompt)
        model.background()
        assertNull(state.transfer)
        assertNull(state.prompt)
        authenticate()
        assertTrue(app.graph.vault.events().isEmpty())
        assertEquals(listOf("Ordinary"), providerTitles())
    }

    @Test fun settingsFromOtherAppsAreRejectedBeforeConfirmation() {
        val uri = Uri.parse("content://test.files/other-settings.json")
        shadowOf(app.contentResolver).registerInputStream(uri, """{"format":"other-app","version":1}""".byteInputStream())
        val before = state.preferences
        assertTrue(model.transfers.beginTransfer(TransferFile.READ_SETTINGS))
        model.transfers.transferResult(uri)
        settle()
        assertNull(state.transfer)
        assertNotNull(state.message)
        assertEquals(before, state.preferences)
    }

    @Test fun settingsFileRequiresConfirmationAndLeavesEventsAlone() {
        createOrdinaryEvent()
        authenticate()
        createEncryptedEvent()
        model.setPreferences(state.preferences.copy(weekNumbers = true))
        settle()
        val bytes = pickOutput(TransferFile.SETTINGS).toByteArray()
        assertEquals("Settings exported", state.message)
        assertFalse(bytes.decodeToString().contains("Ordinary"))
        assertFalse(bytes.decodeToString().contains("Secret"))
        model.setPreferences(state.preferences.copy(weekNumbers = false))
        val uri = Uri.parse("content://test.files/settings.json")
        shadowOf(app.contentResolver).registerInputStream(uri, bytes.inputStream())
        assertTrue(model.transfers.beginTransfer(TransferFile.READ_SETTINGS))
        model.transfers.transferResult(uri)
        settle()
        val review = state.transfer as Transfer.Settings
        assertTrue(review.importing)
        assertTrue("weekNumbers" in review.selected)
        shadowOf(app.contentResolver).registerInputStream(uri, "replaced".byteInputStream())
        assertFalse(state.preferences.weekNumbers)
        model.transfers.importSettings()
        settle()
        assertTrue(state.preferences.weekNumbers && app.graph.settings.load().weekNumbers)
        assertEquals(listOf("Ordinary"), providerTitles())
        authenticate()
        assertEquals("Encrypted", app.graph.vault.events().single().title)
    }

    @Test fun singleEventIcsExportsOnlyTheSavedSeriesAndUnlocksForEncryptedEvents() {
        val system = createOrdinaryEvent()
        authenticate()
        val hidden = createEncryptedEvent()
        for (event in listOf(system, hidden)) {
            model.open(event)
            await { state.editor != null }
            val draft = state.editor!!.draft.copy(title = "Unfinished title")
            model.draft(draft)
            val output = Uri.parse("content://test.files/this-event")
            val bytes = ByteArrayOutputStream()
            shadowOf(app.contentResolver).registerOutputStream(output, bytes)
            assertTrue(model.beginEventExport())
            model.background()
            model.resume()
            model.documentResult(output)
            if (event.encrypted) {
                assertEquals(Prompt.UNLOCK, state.prompt)
                assertEquals(0, bytes.size())
                model.authenticate(password)
            }
            settle()
            assertEquals("Event exported", state.message)
            assertEquals(draft, state.editor!!.draft)
            val single = readICalendar(bytes.toByteArray().inputStream()).events.single()
            assertEquals(event.title, single.title)
            assertEquals(event.notes, single.notes)
            assertEquals(event.start, single.start)
            model.closeEditor()
            if (!state.unlocked) authenticate()
        }
    }

    @Test fun systemAndVaultCalendarIdsAreIndependentInEachExportMode() {
        val system = createOrdinaryEvent()
        val file = attachTo(system, "Attachment data")
        authenticate()
        val encryptedEvent = createEncryptedEvent()
        previewFamilySchedule()
        model.importCalendar("Vault group", blue, CalendarRule(), EventStorage.ENCRYPTED)
        settle()
        val groupId = state.encryptedCalendars.single().id
        val second = app.graph.system.importCalendar("Second", orange,
            listOf(system.copy(id = 0, calendarId = -1, title = "Second calendar")))
        model.resume()
        settle()
        val one = pickOutput(TransferFile.ICS, ExportOptions(TransferFile.ICS, setOf(second), emptySet()))
        assertNull(state.prompt)
        assertEquals(listOf("Second calendar"), readICalendar(one.toByteArray().inputStream()).events.map { it.title })

        val plain = pickOutput(TransferFile.PLAIN,
            ExportOptions(TransferFile.PLAIN, setOf(system.calendarId), setOf(groupId), attachments = false))
        assertEquals(Prompt.UNLOCK, state.prompt)
        assertEquals(0, plain.size())
        model.authenticate(password)
        settle()
        assertEquals(Transfer.ConfirmPlaintext, state.transfer)
        assertEquals(0, plain.size())
        model.transfers.exportPlaintext()
        settle()
        assertEquals("Plaintext backup saved", state.message)
        val decoded = readPlainCalendarBackup(plain.toByteArray().inputStream())
        assertEquals(2, decoded.calendars.size)
        assertEquals("Ordinary", decoded.calendars.first().events.single().title)
        assertEquals("Vault group", decoded.calendars.last().name)
        assertEquals(3, decoded.calendars.last().events.size)
        assertTrue(decoded.calendars.last().events.none { it.title == encryptedEvent.title })
        assertTrue(decoded.files.isEmpty())
        assertTrue(decoded.calendars.flatMap { it.events }.all { it.attachments.isEmpty() })
        assertFalse(plain.toString("UTF-8").contains(file.key))

        val encryptedCopy = pickOutput(TransferFile.BACKUP,
            ExportOptions(TransferFile.BACKUP, emptySet(), setOf(0L), attachments = false))
        model.authenticate(password)
        settle()
        model.transfers.backupPassword(password)
        settle()
        val chosen = readCalendarBackup(encryptedCopy.toByteArray().inputStream(), password)
        assertEquals(encryptedEvent.title, chosen.calendars.single().events.single().title)
        assertTrue(chosen.files.isEmpty())

        val systemOnly = pickOutput(TransferFile.BACKUP,
            ExportOptions(TransferFile.BACKUP, setOf(system.calendarId), emptySet(), attachments = false))
        assertNull(state.prompt)
        model.transfers.backupPassword(password)
        settle()
        val systemBackup = readCalendarBackup(systemOnly.toByteArray().inputStream(), password)
        assertTrue(systemBackup.calendars.single().events.single().attachments.isEmpty())
        assertTrue(systemBackup.files.isEmpty())
    }

    @Test fun plaintextBackupIncludesFilesByChoiceAndSupportsPartialImportToEitherStore() {
        val system = createOrdinaryEvent()
        val file = attachTo(system, "File with contents")
        authenticate()
        val encryptedEvent = createEncryptedEvent()
        val original = attachTo(encryptedEvent, "Encrypted file")
        val out = pickOutput(TransferFile.PLAIN)
        model.authenticate(password)
        settle()
        model.transfers.exportPlaintext()
        settle()
        val bytes = out.toByteArray()
        assertEquals("Plaintext backup saved", state.message)
        val decoded = readPlainCalendarBackup(bytes.inputStream())
        assertEquals(2, decoded.files.size)
        assertFalse(out.toString("UTF-8").contains(original.key))
        assertFalse(out.toString("UTF-8").contains(file.key))
        val uri = Uri.parse("content://test.files/readonly.lunacal")
        fun read() {
            shadowOf(app.contentResolver).registerInputStream(uri, bytes.inputStream())
            model.readCalendar(uri)
            settle()
            assertTrue((state.transfer as Transfer.Restore).plain)
        }
        read()
        val publicCopy = RestoreOptions(setOf(1), RestoreTarget.SYSTEM, attachments = false)
        model.transfers.restoreBackup(publicCopy)
        settle()
        assertEquals(listOf("Ordinary"), providerTitles())
        model.transfers.restoreBackup(publicCopy, confirmLessProtection = true)
        settle()
        assertEquals("Backup imported", state.message)
        val restored = app.graph.system.exportEvents(state.calendars.single { it.imported }.id).single()
        assertEquals(encryptedEvent.title, restored.title)
        assertTrue(restored.attachments.isEmpty())
        read()
        model.transfers.restoreBackup(RestoreOptions(setOf(0), RestoreTarget.ENCRYPTED))
        settle()
        assertEquals("Backup imported", state.message)
        val copied = app.graph.vault.events().single { it.title == system.title }.attachments.single()
        assertNotEquals(file.key, copied.key)
        assertEquals("File with contents", app.graph.attachments.read(copied).decodeToString())
        assertEquals(2, app.graph.vault.events().size)
    }

    @Test fun encryptedBackupCanImportOneEventAndDropItsAttachments() {
        val system = createOrdinaryEvent()
        val file = attachTo(system, "Test data")
        val source = checkNotNull(app.graph.system.event(system.id))
        val group = BackupCalendar("Two", orange, EventStorage.SYSTEM,
            listOf(system.copy(id = 87, title = "Skip me"), source))
        val data = CalendarBackup(listOf(group), mapOf(file.id to app.graph.attachments.read(file)))
        val encoded = ByteArrayOutputStream()
        writeCalendarBackup(encoded, data, password)
        val uri = Uri.parse("content://test.files/pick.lunacal")
        fun supply() = shadowOf(app.contentResolver).registerInputStream(uri, encoded.toByteArray().inputStream())
        supply()
        model.readCalendar(uri)
        settle()
        supply()
        model.transfers.backupPassword(password)
        settle()
        assertEquals(listOf("Skip me", "Ordinary"), model.transfers.eventChoices(0).map { it.title })
        model.transfers.restoreBackup(RestoreOptions(setOf(0), attachments = false, excludedEvents = mapOf(0 to setOf(0))))
        settle()
        assertEquals("Backup imported", state.message)
        val restored = app.graph.system.exportEvents(state.calendars.single { it.imported }.id).single()
        assertEquals("Ordinary", restored.title)
        assertTrue(restored.attachments.isEmpty())
        assertTrue(model.transfers.eventChoices(0).isEmpty())
    }
}
