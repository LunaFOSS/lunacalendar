package com.lunacalendar.app.data

import android.app.job.JobScheduler
import android.content.Context
import android.net.Uri
import com.lunacalendar.app.storage.DeviceCalendar
import com.lunacalendar.app.ui.ExportScheduleUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import com.lunacalendar.app.model.*
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExportSchedulerTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun store() = ExportStore(context) { key }
    private val january = LocalDateTime.of(2026, 1, 31, 9, 30)
    private var instant = january.minusDays(1)
    private var open = true
    private val runs = mutableListOf<String>()
    private val released = mutableListOf<String>()
    private var checkWrite: (ExportPlan, CharArray?, () -> Boolean) -> Unit = { _, _, _ -> }
    private var due: Long? = null
    private val target = object : ExportDestination {
        override fun retain(folder: String) = Unit
        override fun release(folder: String) { released.add(folder) }
        override fun write(plan: ExportPlan, password: CharArray?, active: () -> Boolean) {
            checkWrite(plan, password, active)
            check(active())
            runs.add(plan.id)
        }
    }

    private fun LocalDateTime.time() = atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun scheduler() = ExportScheduler(store(), target, { open }, { next, _ -> due = next }, { instant.time() })
    private fun plan(format: TransferFile = TransferFile.ICS, needsVault: Boolean = false) =
        ExportPlan(options = ExportOptions(format, setOf(12L), if (needsVault) setOf(0L) else emptySet()),
            start = january, unit = ExportUnit.MONTHS, folder = "content://test/tree/primary%3AArchive")

    @Test fun intervalsStayOnOriginalDayAfterShortMonthsAndDelays() {
        val plan = plan()
        val february = january.plusMonths(1)
        assertEquals(february, plan.occurrence(january, false))
        assertEquals(february, plan.occurrence(february))
        assertEquals(january.plusMonths(2), plan.occurrence(february, false))
        assertEquals(january.plusMonths(2), plan.occurrence(february.plusMinutes(1)))
        assertEquals(january.plusMonths(13), plan.occurrence(january.plusYears(1).plusDays(1)))
        for (unit in listOf(ExportUnit.HOURS, ExportUnit.DAYS, ExportUnit.WEEKS)) {
            val interval = plan.copy(unit = unit, every = 3)
            assertEquals(january.plus(6, unit.period), interval.occurrence(january.plus(4, unit.period)))
        }
    }

    @Test fun mergingNeverBroadensCalendarExports() = runBlocking {
        val service = scheduler()
        val from = CalendarSource(12, false)
        val into = CalendarSource(7, false)
        val merge = CalendarMerge(from, into, true, 1)
        val sourceOnly = plan()
        val both = plan().copy(options = sourceOnly.options.copy(system = setOf(12, 7)))
        val encrypted = plan().copy(options = sourceOnly.options.copy(system = emptySet(), encryptedCalendars = setOf(12)))
        for (item in listOf(sourceOnly, both, encrypted)) service.save(item, null, true)
        assertTrue(service.mergeCalendars(merge) {})
        val updated = store().plans().associateBy { it.id }
        assertFalse(updated.getValue(sourceOnly.id).enabled)
        assertEquals(setOf(12L), updated.getValue(sourceOnly.id).options.system)
        assertEquals(setOf(7L), updated.getValue(both.id).options.system)
        assertTrue(updated.getValue(both.id).enabled)
        assertEquals(encrypted, updated.getValue(encrypted.id))
        assertEquals(encrypted, encrypted.afterMerge(CalendarMerge(CalendarSource(12, true),
            CalendarSource(0, true), false, 1)))
    }

    @Test fun crossStorageMergeChecksDestinationStorageEvenWhenIdsCollide() = runBlocking {
        val service = scheduler()
        val source = CalendarSource(12, true)
        val target = CalendarSource(12, false)
        val sourceOnly = plan().copy(options = ExportOptions(TransferFile.PLAIN, emptySet(), setOf(12L)))
        val both = plan().copy(options = sourceOnly.options.copy(system = setOf(12)))
        val targetOnly = plan().copy(options = sourceOnly.options.copy(system = setOf(12), encryptedCalendars = emptySet()))
        for (item in listOf(sourceOnly, both, targetOnly)) service.save(item, null, true)
        val merge = CalendarMerge(source, target, true, 2)
        assertTrue(service.mergeCalendars(merge) {})
        val updated = store().plans().associateBy { it.id }
        assertFalse(updated.getValue(sourceOnly.id).enabled)
        assertTrue(updated.getValue(sourceOnly.id).options.system!!.isEmpty())
        assertEquals(both.copy(options = targetOnly.options), updated.getValue(both.id))
        assertEquals(targetOnly, updated.getValue(targetOnly.id))
        assertEquals(sourceOnly, sourceOnly.afterMerge(merge.copy(removeSource = false)))
    }

    @Test fun unknownScopeCannotTurnIntoAWholeCalendarExport() = runBlocking {
        val item = plan()
        val prefs = context.getSharedPreferences("export-schedules", Context.MODE_PRIVATE)
        val record = JSONObject().put("format", "ICS").put("system", JSONArray("[12]"))
            .put("private", JSONArray()).put("encrypted", JSONArray()).put("holidayCountries", JSONArray())
            .put("files", false).put("folder", item.folder).put("every", 1).put("unit", "MONTHS")
            .put("start", january.toString()).put("next", january.toString()).put("enabled", true)
            .put("onlyCategory", "School")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD("plan:${item.id}".toByteArray())
        val sealed = Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(record.toString().toByteArray()))
        assertTrue(prefs.edit().putString(item.id, sealed).commit())
        instant = january
        val failure = runCatching { scheduler().refresh() }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(runs.isEmpty())
        assertTrue(prefs.contains(item.id))
    }

    @Test fun scheduleSurvivesProcessRestartAndCoalescesOverdueRuns() = runBlocking {
        val plan = plan()
        scheduler().save(plan, null, false)
        assertEquals(january.time(), due)
        open = false
        val restarted = scheduler()
        restarted.refresh()
        assertTrue(runs.isEmpty())
        instant = january.plusMonths(3).plusMinutes(13)
        coroutineScope { repeat(4) { launch { restarted.refresh() } } }
        assertEquals(listOf(plan.id), runs)
        assertEquals(january.plusMonths(4).time(), due)
        assertEquals(instant.time(), store().plans().single().last)
    }

    @Test fun mixedScopeWaitsWithoutBlockingSettingsOrSystemAndCatchesUpOnce() = runBlocking {
        val service = scheduler()
        val mixed = plan(needsVault = true)
        val public = plan()
        val settings = plan(TransferFile.SETTINGS).copy(options = ExportOptions(TransferFile.SETTINGS, emptySet(), emptySet(), false))
        service.save(mixed, null, true)
        service.save(public, null, false)
        service.save(settings, null, false)
        open = false
        instant = january
        service.refresh()
        assertEquals(setOf(public.id, settings.id), runs.toSet())
        val waiting = store().plans().single { it.id == mixed.id }
        assertEquals(january, waiting.next)
        assertEquals("Waiting for vault unlock", waiting.issue)
        assertEquals(january.plusMonths(1).time(), due)
        service.refresh()
        assertEquals(2, runs.size)
        open = true
        service.refresh()
        service.refresh()
        assertEquals(mixed.id, runs.last())
        assertEquals(3, runs.size)
        assertTrue(store().plans().all { it.issue == null })
    }

    @Test fun privateSchedulesNeedPlaintextConsentButRemainActiveWhenTheVaultIsLockedOrDeleted() = runBlocking {
        val service = scheduler()
        val options = ExportOptions(TransferFile.ICS, emptySet(), emptySet(), privateCalendars = setOf(-3L))
        val both = plan().copy(options = options.copy(privateCalendars = setOf(-3L, -2L)))
        val calendar = plan().copy(options = options)
        val mixed = plan(needsVault = true).let { it.copy(options = it.options.copy(privateCalendars = setOf(-3L))) }
        service.save(mixed, null, true)
        open = false
        assertTrue(runCatching { service.save(both, null, false) }.isFailure)
        service.save(both, null, true)
        service.save(calendar, null, true)
        instant = january
        service.refresh()
        assertEquals(setOf(both.id, calendar.id), runs.toSet())
        val merge = CalendarMerge(CalendarSource(-3L, false), CalendarSource(-2L, false), true, 1)
        assertTrue(service.mergeCalendars(merge) {})
        service.forgetEncrypted()
        val updated = store().plans().associateBy { it.id }
        assertEquals(setOf(both.id, calendar.id), updated.keys)
        assertEquals(setOf(-2L), updated.getValue(both.id).options.privateCalendars)
        assertFalse(updated.getValue(calendar.id).enabled)
        assertTrue(updated.getValue(both.id).enabled)
    }

    @Test fun holidaySchedulesRememberTheChosenCountriesAndRequirePlaintextConsent() = runBlocking {
        open = false
        val service = scheduler()
        val options = ExportOptions(TransferFile.ICS, emptySet(), emptySet(), holidayCountries = setOf("US", "CA"))
        for (format in listOf(TransferFile.ICS, TransferFile.PLAIN, TransferFile.BACKUP)) {
            val draft = plan().copy(options = options.copy(format = format))
            if (format == TransferFile.BACKUP) service.save(draft, "backup secret".toCharArray(), false)
            else {
                assertTrue(runCatching { service.save(draft, null, false) }.isFailure)
                service.save(draft, null, true)
            }
        }
        val invalid = plan().copy(options = options.copy(holidayCountries = setOf("US-CA")))
        assertTrue(runCatching { service.save(invalid, null, true) }.isFailure)
        val saved = store().plans()
        assertEquals(3, saved.size)
        assertTrue(saved.all { !it.needsVault && it.options.holidayCountries == setOf("US", "CA") })
        instant = january
        scheduler().refresh()
        assertEquals(saved.map { it.id }.toSet(), runs.toSet())
    }

    @Test fun lockDuringWriteInvalidatesEvenAfterAnImmediateUnlock() = runBlocking {
        val service = scheduler()
        val plan = plan(needsVault = true)
        service.save(plan, null, true)
        instant = january
        checkWrite = { _, _, active ->
            assertTrue(active())
            service.locked()
            open = false
            assertFalse(active())
            open = true
            assertFalse(active())
        }
        service.refresh()
        assertTrue(runs.isEmpty())
        assertNull(store().plans().single().last)
        checkWrite = { _, _, _ -> }
        service.refresh()
        assertEquals(listOf(plan.id), runs)
    }

    @Test fun backupPasswordAndFolderAreSealedAndEditingPreservesPassword() = runBlocking {
        val service = scheduler()
        val plan = plan(TransferFile.BACKUP)
        val initial = "Žluťoučký🔒".toCharArray()
        service.save(plan, initial, false)
        assertTrue(initial.all { it == '\u0000' })
        val prefs = context.getSharedPreferences("export-schedules", Context.MODE_PRIVATE)
        val record = prefs.getString(plan.id, null)!!
        assertFalse(record.contains("Archive"))
        assertFalse(record.contains("Žluťoučký"))
        service.save(plan.copy(every = 2), null, false)
        var received: CharArray? = null
        checkWrite = { _, password, _ ->
            received = password
            assertArrayEquals("Žluťoučký🔒".toCharArray(), password)
        }
        assertNull(scheduler().runNow(plan.id))
        assertTrue(received!!.all { it == '\u0000' })
        assertEquals(january.time(), due)
        prefs.edit().putString(plan.id, record.replaceRange(4, 5, if (record[4] == 'A') "B" else "A")).commit()
        assertTrue(runCatching { store().plans() }.isFailure)
    }

    @Test fun pauseManualRunAndRemovalReleaseSharedFolderOnlyAfterLastUse() = runBlocking {
        val service = scheduler()
        val plan = plan()
        val other = plan(needsVault = true)
        service.save(plan, null, false)
        service.save(other, null, true)
        service.enabled(plan.id, false)
        service.forgetEncrypted()
        assertTrue(released.isEmpty())
        assertNull(due)
        instant = january.plusDays(1)
        service.refresh()
        assertTrue(runs.isEmpty())
        service.runNow(plan.id)
        assertEquals(listOf(plan.id), runs)
        assertFalse(store().plans().single().enabled)
        service.enabled(plan.id, true)
        assertEquals(january.plusMonths(1).time(), due)
        service.delete(plan.id)
        assertEquals(listOf(plan.folder), released)
        assertNull(due)
        assertFalse(store().exists())
    }

    @Test fun failureReportsCauseAndDoesNotSkipNextScheduleOrMarkSuccess() = runBlocking {
        val service = scheduler()
        val denied = plan()
        val ok = plan()
        service.save(denied, null, false)
        service.save(ok, null, false)
        checkWrite = { current, _, _ -> if (current == denied) throw ExportIssue("Check folder") }
        instant = january
        service.refresh()
        assertEquals(listOf(ok.id), runs)
        val failed = store().plans().single { it.id == denied.id }
        assertNull(failed.last)
        assertEquals("Check folder", failed.issue)
        assertEquals(january.plusMonths(1), failed.next)
        assertEquals(failed.next.time(), due)
    }

    @Test fun forbidUnapprovedPrivatePlaintextAndInvalidOrUnboundedSelections() = runBlocking {
        val service = scheduler()
        for (type in listOf(TransferFile.ICS, TransferFile.PLAIN)) {
            assertTrue(runCatching { service.save(plan(type, true), null, false) }.isFailure)
        }
        for (invalid in listOf(plan().copy(every = 0), plan().copy(folder = "file:///a"),
            plan().copy(options = ExportOptions(TransferFile.ICS)),
            plan().copy(options = ExportOptions(TransferFile.PLAIN, setOf(-2L), emptySet())))) {
            assertTrue(runCatching { service.save(invalid, null, true) }.isFailure)
        }
        open = false
        val secret = "test password".toCharArray()
        assertTrue(runCatching { service.save(plan(TransferFile.BACKUP, true), secret, true) }.isFailure)
        assertTrue(secret.all { it == '\u0000' })
        assertFalse(store().exists())
    }
    @Test fun rejectedRegistrationCannotActivateAPlanOrReplaceItsPreviousPassword() = runBlocking {
        val denied = ExportScheduler(store(), target, { open }, { _, _ -> throw ExportIssue("Denied") }, { instant.time() })
        val plan = plan(TransferFile.BACKUP, true)
        assertTrue(runCatching { denied.save(plan, "password".toCharArray(), false) }.isFailure)
        assertTrue(store().plans().isEmpty())
        assertEquals(listOf(plan.folder), released)
        scheduler().save(plan, "original-password".toCharArray(), false)
        assertTrue(runCatching { denied.save(plan.copy(every = 7), "different".toCharArray(), false) }.isFailure)
        assertEquals(plan, store().plans().single())
        assertArrayEquals("original-password".toCharArray(), store().password(plan.id))
    }

    @Test fun manualRequestRacingUnlockProducesOnlyOneDueCopy() = runBlocking {
        val service = scheduler()
        val plan = plan(needsVault = true)
        service.save(plan, null, true)
        instant = january
        open = false
        service.refresh()
        val waiting = store().plans().single()
        open = true
        service.refresh()
        assertNull(service.runNow(waiting.id, waiting))
        assertEquals(listOf(plan.id), runs)
        assertNull(service.runNow(plan.id, store().plans().single()))
        assertEquals(2, runs.size)
    }

    @Test fun persistsOneWakeupForTheEarliestEnabledSchedule() {
        val jobs = context.getSystemService(JobScheduler::class.java)
        val wake = ExportWakeup(context)
        val future = System.currentTimeMillis() + 3_600_000
        wake.schedule(future, false)
        val job = jobs.allPendingJobs.single { it.service.className == ExportJob::class.java.name }
        assertTrue(job.isPersisted)
        assertEquals(future, job.extras.getLong("due"))
        assertTrue(job.minLatencyMillis in 3_500_000L..3_600_000L)
        wake.schedule(future - 600_000L, false)
        assertEquals(future - 600_000L, checkNotNull(jobs.getPendingJob(job.id)).extras.getLong("due"))
        wake.schedule(null, false)
        assertNull(jobs.getPendingJob(job.id))
    }

    @Test fun folderPickerLockDoesNotLoseSelectionOrEnlargePrivateScope() = runBlocking {
        val service = scheduler()
        val state = MutableStateFlow(CalendarState(calendarAccess = true, vaultExists = true, unlocked = true,
            calendars = listOf(DeviceCalendar(2L, "Work", true, 1), DeviceCalendar(9L, "School", true, 2)),
            encryptedCategoryCounts = mapOf(0L to emptyMap())))
        val messages = mutableListOf<String>()
        val control = ExportScheduleUi(service, state, this, {}, messages::add)
        suspend fun idle() = withTimeout(5_000) { control.screen.first { it?.busy == false }!! }
        control.open(ExportOptions(TransferFile.PLAIN, setOf(9L), null, attachments = false))
        val draft = idle().draft!!
        assertTrue(control.beginFolder())
        state.value = state.value.copy(unlocked = false, encryptedCategoryCounts = emptyMap())
        control.folder(Uri.parse(plan().folder))
        assertEquals(draft.copy(folder = plan().folder), idle().draft)
        control.save(null, true)
        idle()
        assertTrue(store().plans().isEmpty())
        state.value = state.value.copy(unlocked = true, encryptedCategoryCounts = mapOf(0L to emptyMap()))
        control.save(null, true)
        idle()
        val saved = store().plans().single()
        assertEquals(setOf(0L), saved.options.encryptedCalendars)
        assertEquals(setOf(9L), saved.options.system)
        assertFalse(saved.options.attachments)
        control.close()
        assertFalse(control.visible)
    }

    @Test fun emptyVaultDoesNotBlockSystemOnlyOrSettingsExports() = runBlocking {
        val service = scheduler()
        val state = MutableStateFlow(CalendarState(calendarAccess = true, vaultExists = true, unlocked = true,
            calendars = listOf(DeviceCalendar(9L, "School", true, 2))))
        val control = ExportScheduleUi(service, state, this, {}, {})
        suspend fun idle() = withTimeout(5_000) { control.screen.first { it?.busy == false }!! }
        control.open()
        for (format in listOf(TransferFile.PLAIN, TransferFile.SETTINGS)) {
            idle()
            control.newPlan()
            control.change(idle().draft!!.copy(folder = plan().folder, options = ExportOptions(format)))
            control.save(null, false)
        }
        idle()
        assertEquals(2, store().plans().size)
        assertTrue(store().plans().none { it.needsVault })
        assertEquals(setOf(9L), store().plans().single { it.format == TransferFile.PLAIN }.options.system)
        control.close()
    }
}
