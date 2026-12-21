package com.lunacalendar.app.ui

import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Looper
import android.provider.CalendarContract
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.model.CalendarImportOptions
import com.lunacalendar.app.storage.CalendarFixture
import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event
import com.lunacalendar.core.EventStorage
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver

internal abstract class CalendarViewModelFixture {
    protected val models = ViewModelStore()
    protected val provider = CalendarFixture()
    protected lateinit var app: LunaApplication
    protected lateinit var model: CalendarViewModel
    protected lateinit var job: Job
    protected val state get() = model.state.value
    protected val events get() = state.schedule.values.flatten()
    protected val password get() = "calendar test password".toCharArray()
    protected val orange = 0xffed8b40.toInt()
    protected val blue = 0xff3c74ab.toInt()

    @Before fun setup() {
        app = RuntimeEnvironment.getApplication() as LunaApplication
        shadowOf(app).denyPermissions(*calendarPermissions)
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
        model = CalendarViewModel(app)
        models.put("calendar", model)
        job = model.viewModelScope.coroutineContext.job
        model.resume()
        settle()
    }

    @After fun close() {
        models.clear()
        try {
            await { job.isCompleted }
        } finally {
            provider.db.close()
        }
    }

    protected fun backgroundAfterCommit(committed: (List<Event>) -> Boolean) {
        // Keep the main looper paused until the IO worker has published the vault change.
        val timeout = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!committed(app.graph.vault.events())) {
            if (System.nanoTime() > timeout) fail("Vault commit timed out")
            Thread.sleep(5)
        }
        assertTrue(state.editor?.busy == true || state.calendarBusy)
        model.background()
        await { job.children.none() }
        assertVaultStateCleared()
    }

    protected fun previewFamilySchedule() {
        model.select(state.today.plusDays(2))
        val uri = Uri.parse("content://test.files/private.ics")
        val date = state.date.format(DateTimeFormatter.BASIC_ISO_DATE)
        val file = """
            BEGIN:VCALENDAR
            VERSION:2.0
            X-WR-CALNAME:Family schedule
            BEGIN:VEVENT
            DTSTART;VALUE=DATE:$date
            SUMMARY:Annual appointment
            RRULE:FREQ=YEARLY
            CATEGORIES:Family
            URL:https://example.org/annual
            BEGIN:VALARM
            ACTION:DISPLAY
            TRIGGER:PT9H
            END:VALARM
            END:VEVENT
            BEGIN:VEVENT
            DTSTART:${date}T130000
            DURATION:PT1H
            SUMMARY:Checkup
            CATEGORIES:Health
            COLOR:#ed8b40
            END:VEVENT
            BEGIN:VEVENT
            DTSTART;VALUE=DATE:$date
            SUMMARY:Skip this
            CATEGORIES:Excluded
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        shadowOf(app.contentResolver).registerInputStream(uri, file.byteInputStream())
        model.readCalendar(uri)
        await { !state.calendarBusy }
        assertEquals(3, state.importing?.events?.size)
        assertEquals(CalendarImportOptions("Family schedule"), state.importOptions)
    }

    protected fun attachTo(event: Event, value: String): Attachment {
        val file = app.graph.attachments.store("note.txt", "text/plain", value.byteInputStream())
        model.open(event)
        await { state.editor != null }
        val edit = state.editor!!.draft.copy(attachments = listOf(file))
        model.draft(edit)
        model.save(edit)
        settle()
        assertNull(state.editor)
        return file
    }

    protected fun authenticate() {
        model.resume()
        settle()
        model.unlock()
        val secret = password
        model.authenticate(secret)
        settle()
        assertTrue(secret.all { it == '\u0000' })
        assertTrue(state.unlocked && app.graph.vault.isOpen)
        assertNull(state.prompt)
    }

    protected fun createEncryptedEvent(): Event {
        model.new(hour = 11)
        assertFalse(checkNotNull(state.editor).draft.encrypted)
        model.changeStorage(EventStorage.ENCRYPTED)
        val event = checkNotNull(state.editor).draft.copy(title = "Encrypted", notes = "Secret", color = blue)
        assertTrue(event.encrypted)
        model.draft(event)
        model.save(event)
        settle()
        assertNull(state.editor)
        return events.single { it.encrypted }
    }

    protected fun createOrdinaryEvent(): Event {
        shadowOf(app).grantPermissions(*calendarPermissions)
        model.accessResult(explicit = false)
        settle()
        assertTrue(state.calendarAccess)
        assertTrue(state.systemTarget > 0)
        model.new(hour = 9)
        assertNull(state.prompt)
        val event = checkNotNull(state.editor).draft.copy(title = "Ordinary", color = orange)
        assertEquals(state.systemTarget, event.calendarId)
        model.draft(event)
        model.save(event)
        settle()
        assertNull(state.editor)
        val zone = ZoneId.systemDefault()
        // The fixture delegates Android's instance expansion to the test.
        val id = provider.db.rawQuery("SELECT _id FROM events", null).use {
            assertTrue(it.moveToFirst())
            it.getLong(0)
        }
        provider.instance(id, event.start.atZone(zone).toInstant().toEpochMilli(),
            event.end.atZone(zone).toInstant().toEpochMilli())
        model.resume()
        settle()
        return events.single { !it.encrypted }
    }

    protected fun providerTitles() = provider.db.rawQuery("SELECT title FROM events", null).use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }

    protected fun assertVaultStateCleared() {
        assertFalse(app.graph.vault.isOpen)
        assertFalse(state.unlocked)
        assertNull(state.query)
        assertNull(state.editor)
        assertTrue(events.none { it.encrypted })
        assertTrue(state.encryptedCalendars.isEmpty())
        assertTrue(state.encryptedCategoryCounts.isEmpty())
    }

    protected fun settle() = await { !state.working && !state.loading && !state.calendarBusy && state.editor?.busy != true }

    protected fun await(done: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(2_000) {
            main.idleFor(50, TimeUnit.MILLISECONDS)
            if (done()) return
            Thread.sleep(5)
        }
        fail("Calendar operation timed out")
    }
}
