package com.lunacalendar.app.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.model.CalendarMerge
import com.lunacalendar.app.model.CalendarSource
import com.lunacalendar.app.model.calendarIds
import com.lunacalendar.app.model.afterMerge
import com.lunacalendar.app.model.ExportPlan
import com.lunacalendar.app.model.TransferFile
import com.lunacalendar.app.storage.UnsupportedCalendarExportException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val WAITING = "Waiting for vault unlock"
private const val EXPORT_JOB = 2

internal data class ExportStatus(val plans: List<ExportPlan> = emptyList(), val running: Set<String> = emptySet())

// All callers (job, picker, Run now, vault unlock) share a queue. A lock can invalidate an
// export immediately without waiting on the provider, the backup KDF or a slow document write.
internal class ExportScheduler(
    private val store: ExportStore,
    private val files: ExportDestination,
    private val unlocked: () -> Boolean,
    private val wake: (Long?, Boolean) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context, graph: AppGraph) : this(ExportStore(context), ExportFiles(context, graph),
        { graph.vault.isOpen }, ExportWakeup(context)::schedule)

    private val mutex = Mutex()
    private val generation = AtomicLong()
    private val mutable = MutableStateFlow(ExportStatus())
    val status = mutable.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun locked() { generation.incrementAndGet() }

    fun refreshSoon() {
        if (store.exists()) scope.launch { runCatching { refresh() } }
    }

    private fun now() = LocalDateTime.ofInstant(Instant.ofEpochMilli(clock()), ZoneId.systemDefault())
    private fun ExportPlan.due() = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun ExportPlan.waiting() = needsVault && issue == WAITING && !unlocked() && due() <= clock()

    private fun reload(): List<ExportPlan> {
        val plans = store.plans().sortedWith(compareBy<ExportPlan> { !it.enabled }.thenBy { it.next })
        mutable.value = ExportStatus(plans)
        return plans
    }

    private fun arm(force: Boolean = false) {
        val earliest = reload().filter { it.enabled && !it.waiting() }.minOfOrNull { it.due() }
        wake(earliest, force)
    }

    suspend fun rearm() = withContext(Dispatchers.IO) {
        mutex.withLock { if (store.exists()) arm(force = true) }
    }

    suspend fun load() = withContext(Dispatchers.IO) { mutex.withLock { reload() } }

    suspend fun save(draft: ExportPlan, password: CharArray?, confirmPlain: Boolean) {
        val ticket = generation.get()
        try {
            withContext(Dispatchers.IO) {
                mutex.withLock {
                    draft.validate()
                    val previous = reload().find { it.id == draft.id }
                    if (draft.needsVault || previous?.needsVault == true) {
                        check(unlocked() && ticket == generation.get())
                    }
                    require(!draft.options.confirmPlaintext || confirmPlain)
                    val timingUnchanged = previous != null && previous.start == draft.start &&
                        previous.every == draft.every && previous.unit == draft.unit
                    val next = if (timingUnchanged) checkNotNull(previous).next else draft.occurrence(now())
                    val plan = draft.copy(next = next, last = previous?.last, issue = null,
                        enabled = previous?.enabled ?: true)
                    files.retain(plan.folder)
                    try {
                        if (plan.needsVault) check(unlocked() && ticket == generation.get())
                        store.replace(plan, password) { arm() }
                    } catch (failure: Exception) {
                        reload()
                        releaseUnused(plan.folder)
                        throw failure
                    }
                    if (previous != null && previous.folder != plan.folder) releaseUnused(previous.folder)
                }
            }
        } finally { password?.fill('\u0000') }
    }

    private fun releaseUnused(folder: String) {
        if (store.plans().none { it.folder == folder }) runCatching { files.release(folder) }
    }

    suspend fun enabled(id: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val plan = reload().single { it.id == id }
            if (enabled && plan.needsVault) check(unlocked())
            try {
                store.replace(plan.copy(enabled = enabled, issue = null,
                    next = if (enabled) plan.occurrence(now()) else plan.next)) { arm() }
            } finally { reload() }
        }
    }

    suspend fun delete(id: String) = remove { it.id == id }

    // Serialize moves with exports, so a job cannot read the same event from both calendars.
    // Once the calendar commit succeeded, any failure here is an export warning only.
    suspend fun mergeCalendars(merge: CalendarMerge, move: () -> Unit): Boolean = mutex.withLock {
        move()
        try {
            var changed = false
            for (plan in store.plans()) {
                val updated = plan.afterMerge(merge)
                if (updated != plan) {
                    store.put(updated)
                    changed = true
                }
            }
            if (changed) arm()
            true
        } catch (_: Exception) { false }
    }

    // A conversion must not race a plaintext export. A schedule for a removed
    // calendar needs review, never an automatic grant to the new storage type.
    suspend fun convertStorage(removed: CalendarSource?, move: () -> Unit): Boolean = mutex.withLock {
        move()
        if (removed == null) return@withLock true
        try {
            for (plan in store.plans()) {
                if (removed.id in plan.calendarIds(removed.storage)) {
                    store.put(plan.copy(enabled = false, issue = "Storage changed. Review selection."))
                }
            }
            arm()
            true
        } catch (_: Exception) { false }
    }

    // Remove before destroying the vault. Reused local IDs in a newly created vault must
    // never become targets of an old plaintext export.
    suspend fun forgetEncrypted() = withContext(Dispatchers.IO) {
        mutex.withLock {
            // Emergency deletion must also work if the device key is no longer usable.
            // Never leave unreadable grants live against a subsequently recreated vault.
            val old = try { store.plans() } catch (_: Exception) {
                store.clear()
                emptyList()
            }
            val vaultPlans = old.filter { it.needsVault }
            if (vaultPlans.isNotEmpty()) {
                store.remove(vaultPlans.mapTo(mutableSetOf()) { it.id })
                vaultPlans.map { it.folder }.distinct().forEach { releaseUnused(it) }
            }
            reload()
            runCatching { arm() }
            Unit
        }
    }

    private suspend fun remove(match: (ExportPlan) -> Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val selected = reload().filter(match)
            if (selected.isEmpty()) return@withLock
            store.remove(selected.mapTo(mutableSetOf()) { it.id })
            selected.map { it.folder }.distinct().forEach { releaseUnused(it) }
            arm()
        }
    }

    suspend fun refresh(force: Boolean = false) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val due = reload().filter { it.enabled && it.due() <= clock() && !it.waiting() }
            for (plan in due) {
                ensureActive()
                execute(plan)
            }
            arm(force)
        }
    }

    suspend fun runNow(id: String, requested: ExportPlan? = null): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val plan = reload().single { it.id == id }
            // Unlock can also wake the automatic worker. If that run just consumed the same
            // due occurrence, the manual request is already satisfied.
            if (requested != null && requested.id == plan.id && requested.next < plan.next &&
                requested.last != plan.last && plan.issue == null) return@withLock null
            val issue = execute(plan)
            arm()
            issue
        }
    }

    private suspend fun execute(plan: ExportPlan): String? {
        val job = currentCoroutineContext().job
        val ticket = generation.get()
        fun allowed() = !plan.needsVault || (unlocked() && ticket == generation.get())
        if (!allowed()) {
            store.put(plan.copy(issue = WAITING))
            return WAITING
        }
        mutable.value = mutable.value.copy(running = setOf(plan.id))
        var password: CharArray? = null
        val issue = try {
            if (plan.format == TransferFile.BACKUP) password = store.password(plan.id)
            files.write(plan, password) { job.isActive && allowed() }
            null
        } catch (failure: Exception) {
            job.ensureActive()
            if (!allowed()) WAITING else when (failure) {
                is NoEventsException -> "No events to export"
                is UnsupportedCalendarExportException -> "Unsupported calendar events"
                is BackupFilesTooLarge -> "Attachments exceed 64 MiB"
                is ExportIssue -> failure.reason
                else -> "Export failed. Check calendars and folder access."
            }
        } finally {
            password?.fill('\u0000')
            mutable.value = mutable.value.copy(running = emptySet())
        }
        // Manual runs before the scheduled time leave it unchanged. Missed intervals produce
        // one current export, never a burst of identical files. Only lock deferrals stay due.
        val advance = plan.enabled && plan.due() <= clock() && issue != WAITING
        store.put(plan.copy(issue = issue, last = if (issue == null) clock() else plan.last,
            next = if (advance) plan.occurrence(maxOf(now(), plan.next), inclusive = false) else plan.next))
        reload()
        return issue
    }
}

internal class ExportWakeup(private val context: Context) {
    private val jobs = context.getSystemService(JobScheduler::class.java)

    fun schedule(time: Long?, force: Boolean) {
        val pending = jobs.getPendingJob(EXPORT_JOB)
        if (time == null) {
            if (pending != null && !force) jobs.cancel(EXPORT_JOB)
            return
        }
        if (!force && pending?.extras?.getLong("due") == time) return
        val delay = (time - System.currentTimeMillis()).coerceAtLeast(0)
        val job = JobInfo.Builder(EXPORT_JOB, ComponentName(context, ExportJob::class.java))
            .setPersisted(true)
            .setExtras(PersistableBundle().apply { putLong("due", time) })
            .setMinimumLatency(delay)
            .setOverrideDeadline(delay + 15 * 60_000L)
            .build()
        if (jobs.schedule(job) != JobScheduler.RESULT_SUCCESS) throw ExportIssue("Could not schedule export")
    }
}

class ExportJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val scheduler = (application as LunaApplication).graph.exports
        work = CoroutineScope(Dispatchers.Main).launch {
            val retry = runCatching { scheduler.refresh(force = true) }.isFailure
            ensureActive()
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }
}

class ExportReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) return
        val scheduler = (context.applicationContext as LunaApplication).graph.exports
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { runCatching { scheduler.rearm() } } finally { pending.finish() }
        }
    }
}
