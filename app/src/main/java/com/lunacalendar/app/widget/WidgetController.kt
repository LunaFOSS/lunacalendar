package com.lunacalendar.app.widget

import android.app.AlarmManager
import android.app.KeyguardManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.R
import com.lunacalendar.app.canUseCalendar
import com.lunacalendar.app.model.distinctHolidays
import com.lunacalendar.core.Event
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*

internal class WidgetController(
    private val context: Context,
    private val graph: AppGraph,
    private val cache: WidgetCache = WidgetCache(context),
) {
    private val store = WidgetStore(context, cache)
    private val manager = AppWidgetManager.getInstance(context)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val legacyAgendas = ConcurrentHashMap<Int, LegacyAgenda>()
    private val screenGeneration = AtomicLong()
    private var watching = false
    @Volatile var revision = 0L
        private set

    fun installed() = store.ids().isNotEmpty()
    fun configured(id: Int) = store.configured(id)
    fun config(id: Int) = store.config(id)

    fun recoverReveals() {
        val stale = store.published()
        if (stale.isNotEmpty()) {
            stale.forEach(::blank)
            enqueue { update(stale) }
        }
    }

    fun kind(id: Int): WidgetKind? = when (manager.getAppWidgetInfo(id)?.provider) {
        ComponentName(context, MonthWidget::class.java) -> WidgetKind.MONTH
        ComponentName(context, AgendaWidget::class.java) -> WidgetKind.AGENDA
        else -> null
    }

    fun enqueue(action: WidgetController.() -> Unit) {
        scope.launch {
            try { action() } catch (_: Exception) { ensureActive() }
        }
    }

    fun refreshSoon() {
        if (installed()) enqueue { update() }
    }

    // All publication and snapshot writes share a monitor. No worker queues decrypted events.
    @Synchronized fun committed(events: List<Event>) {
        revision++
        if (installed()) rebuild(events)
    }

    @Synchronized fun unlocked() {
        if (installed() && graph.vault.isOpen) rebuild(graph.vault.visibleEvents(), preserveReveals = true)
    }

    private fun rebuild(events: List<Event>, preserveReveals: Boolean = false) {
        for (id in store.ids()) {
            if (preserveReveals && cache.expiry(id) != null) continue
            try {
                val config = store.config(id)
                cache.save(id, config, events, projectionWindow(store.date(id, LocalDate.now())))
            } catch (_: Exception) {
                runCatching { cache.clear(id) }
                blank(id)
            }
        }
        refreshSoon()
    }

    @Synchronized fun forgetEncrypted() {
        revision++
        val ids = store.ids()
        ids.forEach(::blank)
        try {
            store.forgetEncrypted()
        } finally {
            try { cache.destroy() } finally { refreshSoon() }
        }
    }

    @Synchronized fun resolve(target: WidgetTarget): Event? {
        if (!graph.vault.isOpen || kind(target.widgetId) == null || !configured(target.widgetId)) return null
        val id = target.widgetId
        val config = store.config(id)
        if (!config.hasEncryptedData) return null
        val visible = graph.vault.visibleEvents()
        val match = cache.resolve(id, target.key, visible) ?: return null
        if (config.encryptedCalendars != null && (match.importId ?: 0L) !in config.encryptedCalendars) return null
        // Editing needs the original record, without a calendar's inherited color applied.
        return graph.vault.events().find { it.id == match.id }
    }

    @Synchronized fun configure(id: Int, options: WidgetConfig, events: List<Event>?, expectedRevision: Long) {
        check(kind(id) != null)
        val config = options.normalized()
        if (config.hasEncryptedData) check(events != null && expectedRevision == revision && graph.vault.exists())
        // First clear the old view, including on a downgrade to Hidden or on a failed write.
        blank(id)
        cache.clear(id)
        store.put(id, config.copy(privacy = WidgetPrivacy.HIDDEN, revealMinutes = 0, encryptedCalendars = null))
        val day = store.date(id, LocalDate.now())
        try {
            if (config.hasEncryptedData) cache.save(id, config, checkNotNull(events), projectionWindow(day))
            store.put(id, config)
        } catch (failure: Exception) {
            cache.clear(id)
            refreshSoon()
            throw failure
        }
        update(setOf(id))
    }

    private fun screenAvailable() = context.getSystemService(PowerManager::class.java).isInteractive &&
        !context.getSystemService(KeyguardManager::class.java).isDeviceLocked

    @Synchronized fun reveal(id: Int, options: WidgetConfig, events: List<Event>, expectedRevision: Long, active: () -> Boolean) {
        val generation = screenGeneration.get()
        check(expectedRevision == revision && graph.vault.exists() && active() && screenAvailable())
        check(kind(id) != null && configured(id) && options == config(id) && options.revealMinutes > 0)
        check(!lockScreenHost(id))
        val window = projectionWindow(store.date(id, LocalDate.now()))
        // Schedule removal before giving any temporary details to the launcher.
        val until = SystemClock.elapsedRealtime() + options.revealMinutes * 60_000L
        try {
            cache.save(id, options, events, window)
            cache.reveal(id, options, events, window, until)
            check(cache.expiry(id) != null && active() && screenAvailable() && generation == screenGeneration.get())
            scheduleExpiry()
            store.publish(id)
            render(id)
            check(active() && screenAvailable() && generation == screenGeneration.get() && cache.expiry(id) != null)
        } catch (failure: Exception) {
            cache.hide(id)
            blank(id)
            refreshSoon()
            throw failure
        }
    }

    private fun lockScreenHost(id: Int): Boolean {
        val category = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY)
        return category and AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD != 0
    }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = hideReveals()
    }

    // Invalidate in-memory slots immediately, without waiting for a provider query.
    fun hideReveals() {
        screenGeneration.incrementAndGet()
        val ids = store.published() + store.ids().filter { cache.expiry(it) != null }
        for (id in ids) {
            cache.hide(id)
            blank(id)
        }
        if (ids.isNotEmpty()) enqueue { update(ids.toSet()) }
    }

    private val expire = Runnable {
        // Do not wait behind a slow provider query to remove an expired launcher view.
        for (id in store.published()) if (cache.expiry(id) == null) blank(id)
        enqueue { update() }
    }

    private fun scheduleExpiry() {
        val active = store.ids().mapNotNull { id -> cache.expiry(id)?.let { id to it } }.toMap()
        val stale = store.published() - active.keys
        if (stale.isNotEmpty()) {
            stale.forEach(::blank)
            val cleared = stale - store.published()
            if (cleared.isNotEmpty()) enqueue { update(cleared) }
        }
        val next = active.values.minOrNull()
        val alarm = WidgetActions(context, 0).command(WidgetCommand.EXPIRE)
        main.removeCallbacks(expire)
        if (next == null) {
            alarms.cancel(alarm)
            if (watching) context.unregisterReceiver(screenOff)
            watching = false
            return
        }
        if (!watching) {
            ContextCompat.registerReceiver(context, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            watching = true
        }
        main.postDelayed(expire, (next - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        // The independent alarm also redraws a launcher holding an old view after process death.
        try {
            alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, next, alarm)
        } catch (_: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, next, alarm)
        }
    }

    @Synchronized fun command(id: Int, action: WidgetCommand) {
        if (action == WidgetCommand.EXPIRE || action == WidgetCommand.MIDNIGHT) {
            update()
            return
        }
        val kind = kind(id) ?: return
        if (!store.configured(id)) return
        val today = LocalDate.now()
        when (action) {
            WidgetCommand.NEXT, WidgetCommand.PREVIOUS -> {
                val delta = if (action == WidgetCommand.NEXT) 1L else -1L
                store.move(id, kind.navigate(store.date(id, today), delta, today))
            }
            WidgetCommand.TODAY -> store.move(id, null)
            WidgetCommand.NEXT_PAGE, WidgetCommand.PREVIOUS_PAGE -> {
                if (kind != WidgetKind.AGENDA) return
                val date = store.date(id, today)
                val delta = if (action == WidgetCommand.NEXT_PAGE) 1 else -1
                store.page(id, date, store.page(id, date) + delta)
            }
            WidgetCommand.HIDE -> {
                cache.hide(id)
                blank(id)
            }
            else -> return
        }
        update(setOf(id))
    }

    @Synchronized fun remove(ids: IntArray) {
        for (id in ids) {
            legacyAgendas.remove(id)
            store.remove(id)
            runCatching { cache.clear(id) }
        }
        if (!installed()) runCatching { cache.destroy() }
        update(emptySet())
    }

    @Synchronized fun update(ids: Set<Int> = store.ids()) {
        val stale = store.published().filter { cache.expiry(it) == null }
        stale.forEach(::blank)
        for (id in ids + stale) {
            try { render(id) } catch (_: Exception) { blank(id) }
        }
        scheduleExpiry()
        val midnight = WidgetActions(context, 0).command(WidgetCommand.MIDNIGHT)
        if (installed()) {
            val tomorrow = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant()
            alarms.set(AlarmManager.RTC, tomorrow.toEpochMilli(), midnight)
            if (context.canUseCalendar()) graph.calendarAlarms.watchChanges(false)
        } else alarms.cancel(midnight)
    }

    fun restoreLegacyAgenda(id: Int) {
        if (!legacyAgendas.containsKey(id) && configured(id)) enqueue {
            if (!legacyAgendas.containsKey(id) && kind(id) == WidgetKind.AGENDA) update(setOf(id))
        }
    }

    fun legacyRows(id: Int, token: String): List<RemoteViews> {
        val agenda = legacyAgendas[id] ?: return emptyList()
        return agenda.available(token, cache.expiry(id), ::screenAvailable)
    }

    private fun blank(id: Int) {
        legacyAgendas.remove(id)
        runCatching {
            val empty = RemoteViews(context.packageName, R.layout.widget_initial)
            empty.setOnClickPendingIntent(android.R.id.background, WidgetActions(context, id).configure())
            manager.updateAppWidget(id, empty)
            store.redacted(id)
        }
    }

    private fun render(id: Int) {
        val kind = kind(id) ?: return
        if (!store.configured(id) || lockScreenHost(id)) return blank(id)
        val config = store.config(id)
        val prefs = graph.settings.load()
        val today = LocalDate.now()
        val date = store.date(id, today)
        val window = kind.window(date, prefs, config)
        val zone = ZoneId.systemDefault()
        val entries = mutableListOf<WidgetEntry>()
        var needsAccess = false
        if (config.system?.isEmpty() != true) {
            try {
                if (!context.canUseCalendar()) needsAccess = true
                else entries += config.calendarEntries(prefs, graph.system.calendars(),
                    graph.system.occurrences(window.from, window.until, zone))
            } catch (_: Exception) { needsAccess = true }
        }
        if (prefs.showAccountCalendars && config.accountCalendars.any { it !in prefs.hiddenCalendars }) {
            if (!context.canUseCalendar()) needsAccess = true
            else try {
                val accounts = graph.system.accountCalendars().filter {
                    it.id in config.accountCalendars && it.id !in prefs.hiddenCalendars
                }
                if (accounts.isNotEmpty()) {
                    val ids = accounts.mapTo(mutableSetOf()) { it.id }
                    entries += config.calendarEntries(prefs, accounts,
                        graph.system.accountOccurrences(window.from, window.until, zone, ids))
                }
            } catch (_: Exception) {
                // An account provider can be unavailable while local calendars still work.
                if (!context.canUseCalendar()) needsAccess = true
            }
        }
        if (config.privateCalendars?.isEmpty() != true) {
            val local = graph.privateCalendars
            entries += config.calendarEntries(prefs, local.calendars(), local.occurrences(window.from, window.until, zone))
        }
        val holidays = config.visibleHolidays(prefs)
        if (holidays.isNotEmpty()) {
            val dates = runCatching { distinctHolidays(graph.holidays.events(holidays, window)) }.getOrDefault(emptyList())
            for (event in dates) {
                entries += WidgetEntry(event.start, event.end, true, event.title.take(256),
                    color = event.color, storage = null)
            }
        }
        val exists = graph.vault.exists()
        val generation = screenGeneration.get()
        if (!exists || !screenAvailable()) cache.hide(id)
        val expiry = cache.expiry(id)
        val encryptedEntries = if (exists) cache.read(id, config, window) else emptyList()
        entries += encryptedEntries.orEmpty()
        val page = WidgetPage(id, kind, config, prefs, today, date, window.groupEntries(entries),
            revealed = expiry != null, needsUnlock = encryptedEntries == null, needsAccess = needsAccess, vaultExists = exists,
            agendaPage = store.page(id, date))
        if (kind == WidgetKind.AGENDA && page.agenda.index != page.agendaPage) store.page(id, date, page.agenda.index)
        val legacy = if (kind == WidgetKind.AGENDA && Build.VERSION.SDK_INT < 31) LegacyAgenda(expiry) else null
        val options = manager.getAppWidgetOptions(id)
        val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 276).coerceIn(160, 1000)
        val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT,
            if (kind == WidgetKind.MONTH) 244 else 180).coerceIn(96, 980)
        val portrait = widgetViews(context, page, width, height, legacy)
        val wide = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width).coerceIn(160, 1000)
        val short = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height).coerceIn(96, 980)
        val views = if (wide == width && short == height) portrait
            else RemoteViews(widgetViews(context, page, wide, short, legacy), portrait)
        fun expired() = expiry != null && (cache.expiry(id) != expiry || generation != screenGeneration.get() || !screenAvailable())
        if (!expired()) {
            if (legacy != null) {
                if (legacy.rows.isEmpty()) legacyAgendas.remove(id) else legacyAgendas[id] = legacy
            }
            manager.updateAppWidget(id, views)
            if (expiry == null) store.redacted(id)
        }
        if (expired()) {
            cache.hide(id)
            blank(id)
            render(id)
        }
    }
}
