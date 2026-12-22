package com.lunacalendar.app.data

import android.content.pm.ProviderInfo
import android.database.Cursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.CalendarContract
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.model.*
import com.lunacalendar.app.storage.CalendarFixture
import com.lunacalendar.core.*
import com.lunacalendar.core.vault.VaultCalendar
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LunaApplication::class)
class ExportFilesTest {
    private val calendars = CalendarFixture()
    private val documents = FolderProvider()
    private val tree = DocumentsContract.buildTreeDocumentUri("test.documents", "primary:My backups")
    private lateinit var app: LunaApplication
    private lateinit var files: ExportFiles
    private val graph get() = app.graph
    private val start = LocalDateTime.of(2027, 3, 2, 10, 0)
    private val event = Event(title = "Meeting", start = start, end = start.plusHours(1), zoneId = "UTC")

    @Before fun setup() {
        app = RuntimeEnvironment.getApplication() as LunaApplication
        shadowOf(app).grantPermissions(*calendarPermissions)
        calendars.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, calendars)
        documents.attachInfo(app, ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
        ShadowContentResolver.registerProviderInternal(tree.authority, documents)
        files = ExportFiles(app, graph)
    }

    @After fun close() {
        graph.vault.lock()
        calendars.db.close()
    }

    private fun plan(format: TransferFile, system: Set<Long> = emptySet(), vaultIds: Set<Long> = emptySet(),
                     attachments: Boolean = true, privateIds: Set<Long> = emptySet(),
                     countries: Set<String> = emptySet()) = ExportPlan(
        folder = tree.toString(), options = ExportOptions(format, system, vaultIds, attachments, privateIds, countries),
    ).also { it.validate() }

    private fun export(plan: ExportPlan, password: CharArray? = null): ByteArray {
        val before = documents.created
        files.write(plan, password) { true }
        assertEquals(before + 1, documents.created)
        val item = documents.items.values.last()
        assertEquals(plan.format.mimeType, item.mime)
        assertTrue(item.name.contains(plan.id.take(6)))
        return item.file.readBytes()
    }

    @Test fun settingsRoundTripWithoutCalendarAccessAndReleaseFolderPermission() {
        shadowOf(app).denyPermissions(*calendarPermissions)
        val prefs = Preferences(theme = ThemeMode.DARK, weekNumbers = true)
        graph.settings.save(prefs)
        files.retain(tree.toString())
        files.retain(tree.toString())
        val grant = app.contentResolver.persistedUriPermissions.single()
        assertEquals(tree, grant.uri)
        assertTrue(grant.isReadPermission && grant.isWritePermission)
        val data = export(plan(TransferFile.SETTINGS))
        assertTrue(documents.items.values.single().name.let { it.startsWith("LunaCalendar-settings-") && it.endsWith(".json") })
        assertEquals(prefs, readSettings(data.inputStream(), Preferences(), emptyList()))
        files.release(tree.toString())
        assertTrue(app.contentResolver.persistedUriPermissions.isEmpty())
        assertThrows(ExportIssue::class.java) { export(plan(TransferFile.ICS, setOf(1L))) }
        assertEquals(1, documents.created)
    }

    @Test fun selectedCalendarReadsCurrentRecordsAndLocalReminders() {
        val id = graph.system.ensureCalendar()
        val saved = graph.system.save(event.copy(calendarId = id))
        graph.system.save(saved.copy(title = "Revised"), saved)
        graph.system.save(event.copy(calendarId = id, title = "Lunch"))
        graph.system.importCalendar("Other", -1, listOf(event.copy(calendarId = -1)))
        graph.settings.save(Preferences(extraReminders = mapOf(saved.reminderKey to listOf(5, 20))))
        val calendar = readICalendar(export(plan(TransferFile.ICS, setOf(id))).inputStream())
        assertEquals(setOf("Lunch", "Revised"), calendar.events.map { it.title }.toSet())
        val item = calendar.events.single { it.title == "Revised" }
        assertEquals(listOf(5, 20), item.reminders)
        assertTrue(documents.items.values.first().name.let { it.startsWith("LunaCalendar-events-") && it.endsWith(".ics") })
    }

    @Test fun mixedBackupsRespectAttachmentChoiceAndEncryptAllThreeSources() {
        val id = graph.system.ensureCalendar()
        graph.system.save(event.copy(calendarId = id))
        graph.vault.create("vault password".toCharArray())
        val attachment = graph.attachments.store("a.txt", "text/plain", "Contents".byteInputStream())
        val privateEvent = graph.privateCalendars.save(event.copy(calendarId = PRIVATE_CALENDAR_ID, title = "Private"))
        graph.vault.save(event.copy(title = "Encrypted", attachments = listOf(attachment)))
        val sources = setOf(privateEvent.calendarId)
        val plain = plan(TransferFile.PLAIN, setOf(id), setOf(0L), attachments = false, privateIds = sources)
        val backup = readPlainCalendarBackup(export(plain).inputStream())
        assertEquals(EventStorage.entries, backup.calendars.map { it.storage })
        val titles = listOf("Meeting", "Private", "Encrypted")
        assertEquals(titles, backup.calendars.map { it.events.single().title })
        assertTrue(backup.files.isEmpty())
        assertTrue(backup.calendars.all { it.events.single().attachments.isEmpty() })
        val secret = "backup password".toCharArray()
        val bytes = export(plan(TransferFile.BACKUP, setOf(id), setOf(0L), privateIds = sources), secret)
        assertTrue(secret.all { it == '\u0000' })
        assertFalse(bytes.decodeToString().contains("Meeting"))
        assertFalse(bytes.decodeToString().contains("Private"))
        val restored = readCalendarBackup(bytes.inputStream(), "backup password".toCharArray())
        assertEquals(titles, restored.calendars.map { it.events.single().title })
        assertArrayEquals("Contents".toByteArray(), restored.files.values.single())
        val options = RestoreOptions(restored.calendars.indices.toSet())
        for (copy in listOf(backup, restored)) {
            val result = graph.restoreCalendar(copy, options, Preferences()) { true }
            assertEquals(3, result.skippedEvents)
            assertEquals(1, graph.system.calendars().size)
            assertEquals(1, graph.privateCalendars.calendars().size)
            assertEquals(attachment, graph.vault.events().single().attachments.single())
        }
        val vaultPlan = plan(TransferFile.ICS, vaultIds = setOf(0L))
        assertEquals("Encrypted", readICalendar(export(vaultPlan).inputStream()).events.single().title)
        val mixed = plan(TransferFile.ICS, setOf(id), setOf(0L), privateIds = sources)
        assertEquals(titles.toSet(), readICalendar(export(mixed).inputStream()).events.map { it.title }.toSet())
    }

    private val christmas = LocalDate.of(2027, 12, 25)
    private val window = DateWindow(christmas.minusDays(1), christmas.plusDays(1))
    private val us = setOf("US")
    private val country = HolidayCalendar("US", "United States", reminders = listOf(-540))

    @Test fun holidayExportSelectsSavedDatesByCountryAcrossRegionsAndKeepsEffectiveAlarms() {
        shadowOf(app).denyPermissions(*calendarPermissions)
        val region = country.copy(key = "US-NY", reminders = listOf(-600))
        val prefs = Preferences(holidays = listOf(country, region))
        graph.settings.save(prefs)
        val visible = graph.holidayEvents(window)
        val date = visible.first { it.firstDay == christmas }
        val details = date.copy(notes = "Family dinner", location = "Home", url = "https://example.com")
        graph.holidayDetails.save(date, details)
        val other = date.copy(holidayKey = "CA")
        graph.holidayDetails.save(other, other.copy(notes = "Different country"))
        assertEquals(setOf("US", "CA"), graph.holidayDetails.countries())
        val plan = plan(TransferFile.ICS, countries = us)
        val entry = readICalendar(export(plan).inputStream()).events.single()
        assertEquals(date.title, entry.title)
        assertEquals(details.notes, entry.notes)
        assertEquals(details.location, entry.location)
        assertEquals(details.url, entry.url)
        assertEquals(listOf(-600, -540), entry.reminders)
        assertTrue(entry.allDay)
        assertTrue(entry.attachments.isEmpty())
        // A scheduled run reads current details even after hiding or removing the source calendar.
        graph.settings.save(Preferences())
        graph.holidayDetails.save(details, details.copy(notes = "Lunch", reminders = listOf(900),
            holidayDefaults = date.reminders))
        val next = readICalendar(export(plan).inputStream()).events.single()
        assertEquals("Lunch", next.notes)
        assertEquals(listOf(900), next.reminders)
        assertFalse(graph.vault.exists())
    }

    @Test fun restoreHolidayDetailsRespectsConflictsFileSelectionAndReminderInheritance() {
        shadowOf(app).denyPermissions(*calendarPermissions)
        val prefs = Preferences(holidays = listOf(country))
        graph.settings.save(prefs)
        val dates = graph.holidayEvents(window)
        val date = dates.single { it.firstDay == christmas }
        val eve = dates.single { it.firstDay != christmas }
        val file = graph.attachments.store("invite.txt", "text/plain", "Dinner".byteInputStream())
        val custom = date.copy(notes = "Dinner", reminders = emptyList(), holidayDefaults = date.reminders,
            attachments = listOf(file))
        val inherited = eve.copy(location = "Home")
        graph.holidayDetails.save(date, custom)
        graph.holidayDetails.save(eve, inherited)
        val without = readPlainCalendarBackup(export(plan(TransferFile.PLAIN, attachments = false, countries = us)).inputStream())
        assertTrue(without.files.isEmpty())
        assertTrue(without.calendars.single().events.all { it.attachments.isEmpty() })
        val secret = "holiday password"
        val bytes = export(plan(TransferFile.BACKUP, countries = us), secret.toCharArray())
        assertFalse(bytes.decodeToString().contains("Dinner"))
        val backup = readCalendarBackup(bytes.inputStream(), secret.toCharArray())
        assertEquals("US", backup.calendars.single().holidayCountry)
        assertEquals("Dinner", backup.files.values.single().decodeToString())
        graph.holidayDetails.save(custom, date)
        graph.holidayDetails.save(inherited, eve.copy(location = "Newer"))
        val options = RestoreOptions(setOf(0))
        fun current(day: LocalDate) = graph.holidayEvents(window).single { it.firstDay == day }
        graph.restoreCalendar(backup, options, prefs) { true }
        val restored = current(christmas)
        assertEquals("Dinner", restored.notes)
        assertEquals(date.reminders, restored.holidayDefaults)
        assertTrue(restored.reminders.isEmpty())
        val newFile = restored.attachments.single()
        assertNotEquals(file.id, newFile.id)
        assertEquals("Dinner", graph.attachments.read(newFile).decodeToString())
        assertEquals("Newer", current(eve.firstDay).location)
        graph.restoreCalendar(backup, options.copy(replaceHolidayDetails = true, attachments = false), prefs) { true }
        assertEquals("Home", current(eve.firstDay).location)
        assertEquals(listOf(newFile), current(christmas).attachments)
        val changed = prefs.copy(holidays = listOf(country.copy(reminders = listOf(-700))))
        graph.settings.save(changed)
        assertEquals(listOf(-700), current(eve.firstDay).reminders)
        assertTrue(current(christmas).reminders.isEmpty())
        val index = backup.calendars.single().events.indexOfFirst { it.firstDay == christmas }
        graph.restoreCalendar(backup, options.copy(target = RestoreTarget.PRIVATE,
            excludedEvents = mapOf(0 to setOf(index))), changed) { true }
        val copy = graph.privateCalendars.calendars().single { it.id != PRIVATE_CALENDAR_ID }
        val privateEvent = graph.privateCalendars.exportEvents(copy.id).single()
        assertTrue(privateEvent.isPrivate && privateEvent.editable && privateEvent.allDay)
        assertNull(privateEvent.holidayKey)
        assertEquals(inherited.location, privateEvent.location)
        assertEquals(inherited.reminders, privateEvent.reminders)
    }

    @Test fun interruptedRestoreLeavesTheOriginalHolidayIntact() {
        val prefs = Preferences(holidays = listOf(country))
        graph.settings.save(prefs)
        val date = graph.holidayEvents(window).first()
        graph.holidayDetails.save(date, date.copy(notes = "Original"))
        val details = BackupCalendar("US holidays", -1, EventStorage.PRIVATE,
            listOf(date.copy(notes = "Replacement")), holidayCountry = "US")
        val backup = CalendarBackup(listOf(details))
        val options = RestoreOptions(setOf(0), replaceHolidayDetails = true)
        // Interrupt only once the holiday table has been updated.
        assertThrows(IllegalStateException::class.java) {
            graph.restoreCalendar(backup, options, prefs) {
                graph.holidayDetails.export(us).values.single().notes == "Original"
            }
        }
        assertEquals("Original", graph.holidayDetails.export(us).values.single().notes)
    }

    @Test fun privateExportAndRestoreNeedNoProviderPermissionOrVault() {
        shadowOf(app).denyPermissions(*calendarPermissions)
        val file = graph.attachments.store("notes.txt", "text/plain", "Notes".byteInputStream())
        val stored = graph.privateCalendars.save(event.copy(calendarId = PRIVATE_CALENDAR_ID,
            attachments = listOf(file), reminders = listOf(10), categories = listOf("Local")))
        val privatePlan = plan(TransferFile.ICS, privateIds = setOf(stored.calendarId))
        assertEquals("Meeting", readICalendar(export(privatePlan).inputStream()).events.single().title)
        assertThrows(IllegalStateException::class.java) {
            export(plan(TransferFile.ICS, privateIds = setOf(-99L)))
        }
        val plan = plan(TransferFile.PLAIN, privateIds = setOf(stored.calendarId))
        val backup = readPlainCalendarBackup(export(plan).inputStream())
        assertEquals(EventStorage.PRIVATE, backup.calendars.single().storage)
        graph.privateCalendars.delete(stored.id, stored)
        val result = graph.restoreCalendar(backup, RestoreOptions(setOf(0)), Preferences()) { true }
        assertTrue(result.hasReminders)
        assertTrue(result.preferences.extraReminders.isEmpty())
        val destination = graph.privateCalendars.calendars().single()
        assertEquals(stored.calendarId, destination.id)
        val restored = graph.privateCalendars.exportEvents(destination.id).single()
        assertTrue(restored.isPrivate)
        assertEquals(stored.reminders, restored.reminders)
        assertEquals(stored.categories, restored.categories)
        val restoredFile = restored.attachments.single()
        assertNotEquals(file.id, restoredFile.id)
        assertNotEquals(file.key, restoredFile.key)
        assertEquals("Notes", graph.attachments.read(restoredFile).decodeToString())
        val repeated = graph.restoreCalendar(backup, RestoreOptions(setOf(0)), result.preferences) { true }
        assertEquals(1, repeated.skippedEvents)
        assertEquals(listOf(restored), graph.privateCalendars.exportEvents(stored.calendarId))
        assertFalse(graph.vault.exists())
    }

    @Test fun systemRestoreBeforeFirstScheduleReadUsesTheDefaultCalendar() {
        assertTrue(graph.system.calendars().isEmpty())
        val backup = CalendarBackup(listOf(BackupCalendar("Luna Calendar", -1, EventStorage.SYSTEM,
            listOf(event.copy(id = 4, calendarId = 32)))))
        val options = RestoreOptions(setOf(0), RestoreTarget.SYSTEM)
        graph.restoreCalendar(backup, options, Preferences()) { true }
        val calendar = graph.system.calendarsWithDefault().single()
        assertFalse(calendar.imported)
        assertEquals(graph.system.ensureCalendar(), calendar.id)
        assertEquals(event.title, graph.system.exportEvents(calendar.id).single().title)
    }

    @Test fun restoreReusesDefaultCalendarsAndComparesSystemRemindersOnRepeat() {
        val id = graph.system.ensureCalendar()
        val calendar = graph.system.calendars().single()
        val personal = graph.privateCalendars.calendars().single()
        val rule = CalendarRule(color = -555, timedReminders = listOf(5))
        val prefs = Preferences(hiddenCalendars = setOf(id), calendarRules = mapOf(id to rule, personal.id to rule))
        val prior = graph.system.save(event.copy(calendarId = id, title = "Local"))
        val day = event.copy(id = 72, calendarId = 101, allDay = true, start = start.toLocalDate().atStartOfDay(),
            end = start.toLocalDate().plusDays(1).atStartOfDay(), reminders = listOf(-540))
        val backup = CalendarBackup(listOf(
            BackupCalendar(calendar.name, -1, EventStorage.SYSTEM, listOf(day)),
            BackupCalendar(personal.name, -1, EventStorage.PRIVATE, emptyList()),
        ))
        val options = RestoreOptions(setOf(0, 1))
        val result = graph.restoreCalendar(backup, options, prefs) { true }
        assertEquals(0, result.skippedEvents)
        assertEquals(calendar, graph.system.calendars().single())
        assertEquals(personal, graph.privateCalendars.calendars().single())
        val restored = graph.system.exportEvents(id).single { it.id != prior.id }
        assertEquals(prefs.copy(extraReminders = mapOf(restored.reminderKey to day.reminders)), result.preferences)
        val repeated = graph.restoreCalendar(backup, options, result.preferences) { true }
        assertEquals(1, repeated.skippedEvents)
        assertEquals(result.preferences, repeated.preferences)
        assertEquals(setOf(prior, restored), graph.system.exportEvents(id).toSet())
        assertEquals(1, graph.system.calendars().size)
        assertEquals(1, graph.privateCalendars.calendars().size)
    }

    @Test fun sameNameInDifferentStoresAndVaultPersonalStaySeparateAcrossRestores() {
        val local = calendars.accountCalendar("Personal", CalendarContract.ACCOUNT_TYPE_LOCAL)
        calendars.accountCalendar("Personal")
        graph.vault.create("test password".toCharArray())
        val source = VaultCalendar("Personal", -1, id = 31, visible = false)
        val backup = CalendarBackup(listOf(
            BackupCalendar("Personal", -1, EventStorage.SYSTEM, listOf(event.copy(id = 1, calendarId = local))),
            BackupCalendar("Personal", -1, EventStorage.PRIVATE, listOf(event.copy(id = 2, calendarId = -7))),
            BackupCalendar("Personal", -1, EventStorage.ENCRYPTED, listOf(event.copy(id = 3))),
            BackupCalendar("Personal", -1, EventStorage.ENCRYPTED, listOf(event.copy(id = 4, importId = source.id)), source),
        ))
        val options = RestoreOptions(backup.calendars.indices.toSet())
        assertEquals(0, graph.restoreCalendar(backup, options, Preferences()) { true }.skippedEvents)
        assertEquals(4, graph.restoreCalendar(backup, options, Preferences()) { true }.skippedEvents)
        val managed = graph.system.calendars().single { it.managed }
        assertTrue(graph.system.exportEvents(local).isEmpty())
        assertEquals(1, graph.system.exportEvents(managed.id).size)
        assertEquals(1, graph.privateCalendars.calendars().single().eventCount)
        val named = graph.vault.calendars().single()
        assertNotEquals(source.id, named.id)
        assertFalse(named.visible)
        assertEquals(listOf(null, named.id), graph.vault.events().map { it.importId })
    }

    @Test fun interruptedRestoreUndoesOnlyNewRowsInMatchedCalendars() {
        val id = graph.system.ensureCalendar()
        val system = graph.system.save(event.copy(calendarId = id, title = "Existing"))
        val personal = graph.privateCalendars.save(event.copy(calendarId = PRIVATE_CALENDAR_ID, title = "Existing"))
        val file = Attachment("import", "note.txt", "text/plain", 4, "")
        val backup = CalendarBackup(listOf(
            BackupCalendar("Personal", -1, EventStorage.PRIVATE, listOf(event.copy(id = 5, calendarId = -5))),
            BackupCalendar(graph.system.calendars().single().name, -1, EventStorage.SYSTEM,
                listOf(event.copy(id = 6, calendarId = 12, attachments = listOf(file)))),
        ), mapOf(file.id to "Note".toByteArray()))
        var inserted = false
        assertThrows(IllegalStateException::class.java) {
            graph.restoreCalendar(backup, RestoreOptions(setOf(0, 1)), Preferences()) {
                inserted = graph.system.exportEvents(id).size == 2
                !inserted
            }
        }
        assertTrue(inserted)
        assertEquals(listOf(system), graph.system.exportEvents(id))
        assertEquals(listOf(personal), graph.privateCalendars.exportEvents(personal.calendarId))
        assertTrue(graph.system.attachmentIds().isEmpty())
        assertTrue(app.noBackupFilesDir.resolve("attachments").list().orEmpty().isEmpty())
    }

    @Test fun failedRestoreRollsBackPrivateCalendarsAsWellAsSystemCalendars() {
        val initial = graph.privateCalendars.calendars()
        val original = graph.privateCalendars.save(event.copy(calendarId = PRIVATE_CALENDAR_ID))
        val privateGroup = BackupCalendar("Private", -1, EventStorage.PRIVATE, listOf(original))
        val encrypted = BackupCalendar("Encrypted", -1, EventStorage.ENCRYPTED, listOf(event.copy(id = 1)))
        val backup = CalendarBackup(listOf(privateGroup, encrypted))
        assertThrows(IllegalStateException::class.java) {
            graph.restoreCalendar(backup, RestoreOptions(setOf(0, 1)), Preferences()) { true }
        }
        assertEquals(initial.map { it.id }, graph.privateCalendars.calendars().map { it.id })
        assertEquals(original, graph.privateCalendars.event(original.id))
    }

    @Test fun changedSelectionAndInterruptedWritesDeleteOnlyTheFailedDocument() {
        val id = graph.system.ensureCalendar()
        graph.system.save(event.copy(calendarId = id))
        val old = export(plan(TransferFile.ICS, setOf(id)))
        val wrong = plan(TransferFile.ICS, setOf(id + 1))
        assertThrows(IllegalStateException::class.java) { export(wrong) }
        assertThrows(IllegalStateException::class.java) {
            files.write(plan(TransferFile.SETTINGS), null) {
                documents.created < 3 || documents.items.values.last().file.length() == 0L
            }
        }
        assertEquals(3, documents.created)
        assertArrayEquals(old, documents.items.values.single().file.readBytes())
    }

    @Test fun encryptedCalendarScopeDoesNotRequireProviderPermissionOrIncludePersonalEntries() {
        shadowOf(app).denyPermissions(*calendarPermissions)
        val vault = graph.vault
        vault.create("vault password".toCharArray())
        vault.save(event)
        vault.importCalendarAndPlanReminders(VaultCalendar("Class", -1), listOf(event.copy(title = "Lab")), 10)
        val selected = setOf(vault.calendars().single().id)
        val scope = plan(TransferFile.ICS, vaultIds = selected)
        val data = export(scope)
        assertEquals("Lab", readICalendar(data.inputStream()).events.single().title)
        assertThrows(IllegalStateException::class.java) {
            export(plan(TransferFile.ICS, vaultIds = setOf(selected.single() + 1)))
        }
        assertThrows(IllegalStateException::class.java) {
            files.write(scope, null) {
                // Simulate locking after bytes have reached the new file.
                if (documents.created == 3 && documents.items.values.last().file.length() > 0) vault.lock()
                vault.isOpen
            }
        }
        assertFalse(vault.isOpen)
        assertArrayEquals(data, documents.items.values.single().file.readBytes())
    }
}

// Exercise the real tree URI and DocumentsContract path with file descriptors in the test sandbox.
private class FolderProvider : DocumentsProvider() {
    data class Item(val name: String, val mime: String, val file: File)
    val items = linkedMapOf<String, Item>()
    var created = 0

    override fun onCreate() = true
    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        assertEquals("primary:My backups", parentDocumentId)
        val id = "file-${++created}"
        items[id] = Item(displayName, mimeType, File.createTempFile("export", ".tmp", context!!.cacheDir))
        return id
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String) =
        parentDocumentId == "primary:My backups" && documentId in items

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        ParcelFileDescriptor.open(items.getValue(documentId).file, ParcelFileDescriptor.parseMode(mode))

    override fun deleteDocument(documentId: String) {
        check(items.remove(documentId)!!.file.delete())
    }

    override fun queryRoots(projection: Array<String>?): Cursor = error("Unused")
    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor = error("Unused")
    override fun queryChildDocuments(parentDocumentId: String, projection: Array<String>?, sortOrder: String?): Cursor =
        error("Unused")
}
