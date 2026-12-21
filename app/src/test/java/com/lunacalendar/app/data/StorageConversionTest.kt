package com.lunacalendar.app.data

import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.model.*
import com.lunacalendar.core.*
import com.lunacalendar.core.vault.VaultCalendar
import java.time.LocalDate
import java.time.ZoneId
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LunaApplication::class)
class StorageConversionTest {
    private val app get() = RuntimeEnvironment.getApplication() as LunaApplication
    private val graph get() = app.graph
    private val local get() = graph.privateCalendars
    private val vault get() = graph.vault
    private val day = LocalDate.of(2027, 3, 12)
    private val event = Event(title = "Lab", start = day.atTime(9, 0), end = day.atTime(10, 0),
        zoneId = "America/New_York", reminders = listOf(10, 30), categories = listOf("Class"),
        location = "Room 3", url = "https://example.org", notes = "Bring notes")
    private val series = event.copy(repeat = Repeat.DAILY, repeatRule = RepeatRule(count = 6),
        excludedDates = listOf(day.plusDays(1)))
    private val personal = CalendarSource(PRIVATE_CALENDAR_ID, false)

    @Before fun setup() {
        shadowOf(app).denyPermissions(*calendarPermissions)
    }

    @After fun close() {
        vault.lock()
        local.close()
    }

    private fun calendar(key: CalendarSource) = checkNotNull(CalendarState(
        preferences = graph.settings.load(), privateCalendars = local.calendars(), unlocked = vault.isOpen,
        encryptedCalendars = if (vault.isOpen) vault.calendars() else emptyList(),
    ).storageCalendar(key))

    private fun review(key: CalendarSource, editor: Editor? = null) =
        graph.reviewConversion(calendar(key), editor, graph.settings.load())

    private fun file(contents: String) = graph.attachments.store("notes.txt", "text/plain", contents.byteInputStream())

    private fun files() = app.noBackupFilesDir.resolve("attachments").list().orEmpty().toSet()

    private fun assertRekeyed(before: Attachment, after: Attachment) {
        assertNotEquals(before.id, after.id)
        assertNotEquals(before.key, after.key)
        assertEquals(before.copy(id = after.id, key = after.key), after)
        assertEquals("Lab notes", graph.attachments.read(after).decodeToString())
    }

    @Test fun encryptingClearsOnlyTheCorrespondingPostedReminder() = runBlocking {
        vault.create("vault password".toCharArray())
        val record = local.save(event.copy(calendarId = personal.id))
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        app.notifyReminder(record.title, record.id, isPrivate = true)
        app.notifyReminder("Unrelated", record.id)
        val notifications = app.getSystemService(android.app.NotificationManager::class.java)
        assertEquals(2, notifications.activeNotifications.size)
        graph.convertStorage(review(personal, Editor(record)), SeriesScope.ALL, EventStorage.ENCRYPTED,
            calendar(CalendarSource(0L, true)), "") { true }
        assertEquals(record.id.toString(), notifications.activeNotifications.single().tag)
    }

    @Test fun hiddenCalendarRoundTripPreservesRulesAndMastersAndRotatesAttachmentKeys() = runBlocking {
        vault.create("vault password".toCharArray())
        val unrelated = vault.save(event.copy(title = "Personal"))
        val original = file("Lab notes")
        val hidden = series.copy(calendarId = -1, attachments = listOf(original))
        val holiday = event.copy(calendarId = -1, title = "Break", allDay = true, start = day.atStartOfDay(),
            end = day.plusDays(1).atStartOfDay(), reminders = listOf(-540), categories = emptyList(),
            color = 0xff008877.toInt())
        val id = local.importCalendar("School", -1, listOf(hidden, holiday))
        val rule = CalendarRule(0xff234567.toInt(), listOf(5, 60), listOf(-480, 960), setOf("Class"))
        val other = Preferences(weekNumbers = true, calendarRules = mapOf(1L to CalendarRule(timedReminders = listOf(20))),
            extraReminders = mapOf("1:1" to listOf(10)))
        graph.settings.save(other.withRule(id, rule).copy(hiddenCalendars = setOf(id)))
        val preview = review(CalendarSource(id, false))
        assertEquals(local.exportEvents(id), preview.records)
        val saved = graph.convertStorage(preview, SeriesScope.ALL, EventStorage.ENCRYPTED, null, "School") { true }
        assertEquals(other, graph.settings.load())
        assertEquals(other, saved.preferences)
        assertEquals(PRIVATE_CALENDAR_ID, local.calendars().single().id)
        assertTrue(local.attachmentIds().isEmpty())

        vault.lock()
        vault.unlock("vault password".toCharArray())
        val encrypted = calendar(saved.destination)
        assertEquals(rule, encrypted.rule)
        assertFalse(encrypted.visible)
        assertEquals(listOf(unrelated), vault.visibleEvents())
        val back = review(saved.destination)
        assertEquals(2, back.records.size)
        val protected = back.records.first().attachments.single()
        assertRekeyed(original, protected)
        assertEquals(setOf(protected.id), files())
        val restored = graph.convertStorage(back, SeriesScope.ALL, EventStorage.PRIVATE, null, "School") { true }
        val target = calendar(restored.destination)
        assertTrue(target.key.isPrivate)
        assertNotEquals(id, target.key.id)
        assertEquals("School", target.name)
        assertEquals(rule, target.rule)
        assertFalse(target.visible)
        assertEquals(other, graph.settings.load().withoutCalendar(target.key.id))
        assertTrue(vault.calendars().isEmpty())
        assertEquals(listOf(unrelated), vault.events())
        val rows = local.exportEvents(target.key.id)
        val returned = rows.first().attachments.single()
        assertRekeyed(protected, returned)
        assertEquals(setOf(returned.id), files())
        assertEquals(listOf(hidden.copy(attachments = listOf(returned)), holiday),
            rows.map { it.copy(id = 0, calendarId = -1) })
    }

    @Test fun convertingPartOfASeriesKeepsEachLiveDateExactlyOnceAndEachSideOwnsItsFiles() = runBlocking {
        vault.create("vault password".toCharArray())
        val live = listOf(0L, 2L, 3L, 4L, 5L).map(day::plusDays)
        val selected = day.plusDays(3)
        fun dates(event: Event) = event.occurrences(DateWindow(day, day.plusWeeks(2)), ZoneId.of(event.zoneId))
            .map { it.firstDay }.toList()
        for (scope in SeriesScope.entries) {
            val original = file("Lab notes")
            val source = vault.save(series.copy(title = scope.name, attachments = listOf(original)))
            val preview = review(source.source, Editor(source.atSeriesDate(selected), series = source))
            graph.convertStorage(preview, scope, EventStorage.PRIVATE, calendar(personal), "") { true }
            val moved = local.exportEvents(personal.id).single { it.title == source.title }
            val remaining = vault.events().find { it.id == source.id }
            val expected = live.filter {
                when (scope) {
                    SeriesScope.THIS -> it == selected
                    SeriesScope.PAST -> it <= selected
                    SeriesScope.FUTURE -> it >= selected
                    SeriesScope.ALL -> true
                }
            }
            assertEquals(expected, dates(moved))
            assertEquals(live - expected.toSet(), remaining?.let(::dates).orEmpty())
            assertEquals(source.reminders, moved.reminders)
            assertRekeyed(original, moved.attachments.single())
            assertEquals(scope != SeriesScope.ALL, original.id in files())
            if (remaining != null) {
                assertEquals(source.attachments, remaining.attachments)
                assertEquals("Lab notes", graph.attachments.read(original).decodeToString())
            }
        }
    }

    @Test fun staleMergePreservesOriginalCalendarAndExistingDestinationRows() = runBlocking {
        vault.create("vault password".toCharArray())
        val original = file("Lab notes")
        val previous = file("Keep")
        val old = local.save(event.copy(calendarId = personal.id, attachments = listOf(previous)))
        vault.importCalendarAndPlanReminders(VaultCalendar("Labs", -1),
            listOf(event.copy(attachments = listOf(original)), series), 10)
        val source = vault.events().first().source
        val before = vault.events()
        val preview = review(source)
        val extra = vault.save(event.copy(title = "Added after review", importId = source.id))
        val merge = CalendarMerge(source, personal, true, before.size)
        val failure = runCatching {
            graph.convertStorage(preview, SeriesScope.ALL, EventStorage.PRIVATE, calendar(personal), "", merge) { true }
        }.exceptionOrNull()
        assertEquals(IllegalStateException::class.java, failure?.javaClass)
        assertEquals(before + extra, vault.events())
        assertEquals(listOf(old), local.exportEvents(personal.id))
        assertEquals(setOf(previous.id, original.id), files())
        assertEquals("Keep", graph.attachments.read(previous).decodeToString())
    }

    @Test fun stalePrivateEventRollsBackOnlyTheInsertedVaultCopy() = runBlocking {
        vault.create("vault password".toCharArray())
        val keep = file("Existing")
        vault.importCalendarAndPlanReminders(VaultCalendar("Work", -1),
            listOf(event.copy(attachments = listOf(keep))), 10)
        val existing = vault.events().single()
        val original = file("Lab notes")
        val source = local.save(event.copy(calendarId = personal.id, attachments = listOf(original)))
        val preview = review(personal, Editor(source))
        val edited = local.save(source.copy(title = "Revised"), source)
        assertThrows(IllegalStateException::class.java) { review(personal, Editor(source)) }
        val failure = runCatching {
            graph.convertStorage(preview, SeriesScope.ALL, EventStorage.ENCRYPTED, calendar(existing.source), "") { true }
        }.exceptionOrNull()
        assertEquals(IllegalStateException::class.java, failure?.javaClass)
        assertEquals(listOf(existing), vault.events())
        assertEquals(listOf(edited), local.exportEvents(personal.id))
        assertEquals(setOf(keep.id, original.id), files())
        assertEquals("Lab notes", graph.attachments.read(original).decodeToString())
    }

    @Test fun missingSecondFileDiscardsEarlierCopiesAndAFreshRetryKeepsTheBuiltInCalendar() = runBlocking {
        vault.create("vault password".toCharArray())
        val first = file("Lab notes")
        val missing = file("Other")
        val original = local.save(event.copy(calendarId = personal.id, attachments = listOf(first, missing)))
        val before = calendar(personal)
        val preview = review(personal)
        graph.attachments.remove(missing)
        val failure = runCatching {
            graph.convertStorage(preview, SeriesScope.ALL, EventStorage.ENCRYPTED, null, "Study") { true }
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals(listOf(original), local.exportEvents(personal.id))
        assertTrue(vault.calendars().isEmpty())
        assertTrue(vault.events().isEmpty())
        assertEquals(setOf(first.id), files())

        local.save(original.copy(attachments = listOf(first)), original)
        graph.convertStorage(review(personal), SeriesScope.ALL, EventStorage.ENCRYPTED, null, "Study") { true }
        assertEquals(before, calendar(personal))
        assertTrue(local.exportEvents(personal.id).isEmpty())
        val moved = vault.events().single().attachments.single()
        assertRekeyed(first, moved)
        assertEquals(setOf(moved.id), files())
    }

    @Test fun newEncryptedRecordSinceReviewCancelsWholeCalendarRemovalAndCleansUpPrivateCopy() = runBlocking {
        vault.create("vault password".toCharArray())
        val original = file("Lab notes")
        vault.importCalendarAndPlanReminders(VaultCalendar("School", -1),
            listOf(event.copy(attachments = listOf(original))), 10)
        val source = vault.events().single()
        val preview = review(source.source)
        val extra = vault.save(event.copy(title = "New", importId = source.importId))
        val before = local.calendars()
        val failure = runCatching {
            graph.convertStorage(preview, SeriesScope.ALL, EventStorage.PRIVATE, null, "School") { true }
        }.exceptionOrNull()
        assertEquals(IllegalStateException::class.java, failure?.javaClass)
        assertEquals(before, local.calendars())
        assertTrue(local.attachmentIds().isEmpty())
        assertEquals(listOf(source, extra), vault.events())
        assertEquals(setOf(original.id), files())
        assertEquals("Lab notes", graph.attachments.read(original).decodeToString())
    }

    @Test fun lockAfterPrivateInsertionRollsBackTheNewRowAndFile() = runBlocking {
        vault.create("vault password".toCharArray())
        val keep = local.save(event.copy(calendarId = personal.id, title = "Keep"))
        val original = file("Lab notes")
        val source = vault.save(event.copy(attachments = listOf(original)))
        val preview = review(source.source, Editor(source))
        val failure = runCatching {
            graph.convertStorage(preview, SeriesScope.ALL, EventStorage.PRIVATE, calendar(personal), "") {
                if (local.exportEvents(personal.id).size > 1) vault.lock()
                vault.isOpen
            }
        }.exceptionOrNull()
        assertEquals(IllegalStateException::class.java, failure?.javaClass)
        assertFalse(vault.isOpen)
        assertEquals(listOf(keep), local.exportEvents(personal.id))
        assertEquals(setOf(original.id), files())
        vault.unlock("vault password".toCharArray())
        assertEquals(listOf(source), vault.events())
        assertEquals("Lab notes", graph.attachments.read(original).decodeToString())
    }

    @Test fun scheduledExportsPauseOnlyAfterRemovingTheExactCalendarAndNeverFollowTheMove() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = ExportStore(app) { key }
        val written = mutableListOf<String>()
        val files = object : ExportDestination {
            override fun retain(folder: String) = Unit
            override fun release(folder: String) = Unit
            override fun write(plan: ExportPlan, password: CharArray?, active: () -> Boolean) { written.add(plan.id) }
        }
        val now = day.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val scheduler = ExportScheduler(store, files, { true }, { _, _ -> }) { now }
        val removed = CalendarSource(9L, true)
        val mixed = ExportPlan(options = ExportOptions(TransferFile.ICS, setOf(3), setOf(9)),
            folder = "content://test/tree/primary%3AArchive", start = day.atStartOfDay())
        val system = ExportPlan(options = ExportOptions(TransferFile.ICS, setOf(9), emptySet()),
            folder = mixed.folder, start = mixed.start)
        store.put(mixed)
        store.put(system)
        assertTrue(runCatching { scheduler.convertStorage(removed) { error("Stale source") } }.isFailure)
        assertTrue(scheduler.convertStorage(null) {})
        assertEquals(setOf(mixed, system), store.plans().toSet())
        assertTrue(scheduler.convertStorage(removed) {})
        val paused = store.plans().single { it.id == mixed.id }
        assertFalse(paused.enabled)
        assertNotNull(paused.issue)
        assertEquals(mixed.options, paused.options)
        scheduler.refresh()
        assertEquals(listOf(system.id), written)
    }
}
