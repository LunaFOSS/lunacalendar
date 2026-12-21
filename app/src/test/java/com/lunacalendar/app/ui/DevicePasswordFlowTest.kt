package com.lunacalendar.app.ui

import com.lunacalendar.core.EventStorage
import android.app.AlarmManager
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.lunacalendar.app.LunaApplication
import com.lunacalendar.app.calendarPermissions
import com.lunacalendar.app.data.PasswordStore
import com.lunacalendar.app.model.Prompt
import com.lunacalendar.core.Event
import java.security.InvalidKeyException
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LunaApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
class DevicePasswordFlowTest {
    private val models = ViewModelStore()
    private val passwords = TestPasswords()
    private lateinit var app: LunaApplication
    private lateinit var model: CalendarViewModel
    private val state get() = model.state.value
    private val password get() = "a calendar password".toCharArray()

    private fun obtainModel(): CalendarViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>) = CalendarViewModel(app, passwords) as T
        }
        return ViewModelProvider(models, factory)[CalendarViewModel::class.java]
    }

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication() as LunaApplication
        shadowOf(app).denyPermissions(*calendarPermissions)
        model = obtainModel()
        model.resume()
        settle()
    }

    @After fun tearDown() {
        val job = model.viewModelScope.coroutineContext.job
        models.clear()
        await { job.isCompleted }
    }

    @Test fun enrollmentAndUnlockEachRequireTheirOwnPositiveResultWithARetainedModel() {
        model.new()
        val draft = checkNotNull(state.editor).draft.copy(title = "Meeting")
        model.draft(draft)
        model.changeStorage(EventStorage.ENCRYPTED)
        assertEquals(Prompt.CREATE, state.prompt)
        val input = password
        model.authenticate(input, remember = true)
        val enrollment = checkNotNull(state.credentialRequest)
        model.credentialResult(enrollment + 1, true)
        assertFalse(app.graph.vault.exists())
        assertEquals(0, passwords.saves)
        model.background()
        assertSame(model, obtainModel())
        model.resume()
        assertEquals(enrollment, state.credentialRequest)
        model.credentialResult(enrollment, true)
        model.credentialResult(enrollment, true)
        settle()
        assertTrue(state.unlocked && state.passwordSaved)
        assertEquals(draft.copy(calendarId = 0), state.editor?.draft)
        assertEquals(1, passwords.saves)
        assertArrayEquals(password, passwords.stored)
        assertTrue(input.all { it == '\u0000' })
        assertTrue(checkNotNull(passwords.saveInput).all { it == '\u0000' })
        model.save(checkNotNull(state.editor).draft)
        settle()
        model.background()
        model.resume()
        model.unlock()
        val unlock = checkNotNull(state.credentialRequest)
        assertNotEquals(enrollment, unlock)
        model.credentialResult(enrollment, true)
        assertEquals(0, passwords.reads)
        assertFalse(state.unlocked)
        model.credentialResult(unlock, true)
        settle()
        assertTrue(state.unlocked)
        assertEquals("Meeting", state.schedule.values.flatten().single().title)
        assertEquals(1, passwords.reads)
        assertTrue(checkNotNull(passwords.lastRead).all { it == '\u0000' })
        model.new()
        assertFalse(checkNotNull(state.editor).draft.encrypted)
        model.closeEditor()
        model.forgetPassword()
        settle()
        assertFalse(state.passwordSaved)
        assertNull(passwords.stored)
        model.lock()
        model.unlock()
        assertEquals(Prompt.UNLOCK, state.prompt)
        assertNull(state.credentialRequest)
        model.authenticate(password)
        settle()
        assertTrue(state.unlocked)
    }

    @Test fun positiveResultsWhileBackgroundedCannotUnlockOrBeReplayedOnResume() {
        seedSavedPassword()
        model.unlock()
        val request = checkNotNull(state.credentialRequest)
        model.background()
        model.credentialResult(request, true)
        model.resume()
        model.credentialResult(request, true)
        settle()
        assertFalse(state.unlocked)
        assertFalse(app.graph.vault.isOpen)
        assertNull(state.credentialRequest)
        assertEquals(0, passwords.reads)
    }

    @Test fun cancelledExpiredOrRevokedRequestsCannotEnrollOrReplay() {
        model.new()
        model.changeStorage(EventStorage.ENCRYPTED)
        val cancelled = password
        model.authenticate(cancelled, remember = true)
        val first = checkNotNull(state.credentialRequest)
        model.credentialResult(first, false)
        model.credentialResult(first, true)
        assertTrue(cancelled.all { it == '\u0000' })
        assertEquals(Prompt.CREATE, state.prompt)
        assertFalse(state.working)
        val expired = password
        model.authenticate(expired, remember = true)
        val second = checkNotNull(state.credentialRequest)
        shadowOf(Looper.getMainLooper()).idleFor(121, TimeUnit.SECONDS)
        assertTrue(expired.all { it == '\u0000' })
        model.credentialResult(second, true)
        val revoked = password
        model.authenticate(revoked, remember = true)
        val third = checkNotNull(state.credentialRequest)
        model.lock()
        model.credentialResult(third, true)
        settle()
        assertTrue(revoked.all { it == '\u0000' })
        assertFalse(state.unlocked)
        assertFalse(app.graph.vault.exists())
        assertEquals(0, passwords.saves)
        assertEquals(0, passwords.reads)
    }

    @Test fun invalidatedKeyAllowsManualFallbackAndReEnrollmentOnlyAfterPasswordVerification() {
        seedSavedPassword()
        passwords.invalid = true
        model.unlock()
        model.credentialResult(checkNotNull(state.credentialRequest), false)
        assertEquals(0, passwords.reads)
        model.requestCredential()
        accept()
        assertEquals(1, passwords.reads)
        assertFalse(state.unlocked)
        assertEquals(Prompt.UNLOCK, state.prompt)
        assertNotNull(state.error)
        model.authenticate("wrong password".toCharArray(), remember = true)
        accept()
        assertFalse(state.unlocked)
        assertEquals(0, passwords.saves)
        model.authenticate(password, remember = true)
        accept()
        assertEquals(1, passwords.saves)
        assertTrue(state.unlocked && state.passwordSaved)
        model.lock()
        model.unlock()
        accept()
        assertTrue(state.unlocked)
        assertEquals(2, passwords.reads)
    }

    @Test fun failedEnrollmentStillAllowsPasswordOnlyUse() {
        passwords.failSave = true
        model.new()
        model.changeStorage(EventStorage.ENCRYPTED)
        model.authenticate(password, remember = true)
        accept()
        assertTrue(state.unlocked)
        assertTrue(checkNotNull(state.editor).draft.encrypted)
        assertNotNull(state.message)
        assertFalse(state.passwordSaved)
        assertTrue(checkNotNull(passwords.saveInput).all { it == '\u0000' })
        model.lock()
        model.unlock()
        assertNull(state.credentialRequest)
        model.authenticate(password)
        settle()
        assertTrue(state.unlocked)
        assertEquals(1, passwords.saves)
    }

    @Test fun enablingDeviceUnlockFromSettingsRequiresTheVaultPasswordAndFreshConfirmation() {
        model.unlock()
        model.authenticate(password)
        settle()
        assertTrue(state.unlocked)
        assertFalse(state.passwordSaved)
        model.useDeviceCredential(true)
        assertFalse(state.unlocked)
        assertFalse(app.graph.vault.isOpen)
        assertEquals(Prompt.SAVE_CREDENTIAL, state.prompt)
        assertNull(state.credentialRequest)

        model.authenticate("incorrect password".toCharArray(), remember = true)
        accept()
        assertNotNull(state.error)
        assertFalse(state.unlocked)
        assertEquals(0, passwords.saves)
        val cancelled = password
        model.authenticate(cancelled, remember = true)
        val request = checkNotNull(state.credentialRequest)
        model.credentialResult(request, false)
        assertTrue(cancelled.all { it == '\u0000' })
        assertEquals(Prompt.SAVE_CREDENTIAL, state.prompt)
        assertNull(passwords.stored)
        assertFalse(state.passwordSaved)

        model.authenticate(password, remember = true)
        assertNotEquals(request, state.credentialRequest)
        assertFalse(state.unlocked)
        assertEquals(0, passwords.saves)
        accept()
        assertTrue(state.unlocked && state.passwordSaved)
        assertEquals(1, passwords.saves)
        assertArrayEquals(password, passwords.stored)
        model.lock()
        model.unlock()
        accept()
        assertTrue(state.unlocked)
        assertEquals(1, passwords.reads)
    }

    @Test fun disablingDeviceUnlockWhileLockedKeepsPasswordAccessToTheVault() {
        seedSavedPassword()
        model.useDeviceCredential(false)
        settle()
        assertFalse(state.unlocked)
        assertTrue(state.vaultExists)
        assertFalse(state.passwordSaved)
        assertNull(passwords.stored)
        model.unlock()
        assertEquals(Prompt.UNLOCK, state.prompt)
        assertNull(state.credentialRequest)
        model.authenticate(password)
        settle()
        assertTrue(state.unlocked)
        assertEquals(0, passwords.reads)
        assertEquals(0, passwords.saves)
    }

    @Test fun deletingALockedVaultClearsDeviceAccessAndQueuedAlarmsAndAllowsANewPassword() {
        val graph = app.graph
        val queue = app.createDeviceProtectedStorageContext().noBackupFilesDir.resolve("reminders")
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        graph.vault.create(password)
        val start = LocalDate.now().plusDays(2).atTime(13, 0)
        val trigger = start.atZone(ZoneId.systemDefault()).minusMinutes(15).toInstant().toEpochMilli()
        val event = Event(title = "Appointment", start = start, end = start.plusHours(1), reminders = listOf(15))
        assertTrue(graph.reminders.replace { graph.vault.commitAndPlanReminders(event, false, it) })
        graph.vault.lock()
        passwords.stored = password
        model.resume()
        settle()
        assertTrue(state.vaultExists && state.passwordSaved && !state.unlocked)
        assertEquals(8L, queue.length())
        assertTrue(alarms.scheduledAlarms.any { it.triggerAtMs == trigger })

        model.deleteVault()
        await { !state.calendarBusy && !state.loading }
        assertFalse(graph.vault.exists())
        assertFalse(state.unlocked || state.vaultExists || state.passwordSaved)
        assertNull(state.prompt)
        assertNull(state.credentialRequest)
        assertNull(passwords.stored)
        assertEquals(0, passwords.reads)
        assertFalse(queue.exists())
        assertFalse(alarms.scheduledAlarms.any { it.triggerAtMs == trigger })

        model.unlock()
        assertEquals(Prompt.CREATE, state.prompt)
        assertNull(state.credentialRequest)
        model.authenticate("new calendar password".toCharArray())
        settle()
        assertTrue(state.unlocked && state.vaultExists)
        assertFalse(state.passwordSaved)
        assertTrue(graph.vault.events().isEmpty())
    }

    @Test fun unavailableDeviceLockSupportsManualEntryAndPasswordChangeRemovesOldCredential() {
        seedSavedPassword()
        passwords.secure = false
        model.resume()
        model.unlock()
        assertNull(state.credentialRequest)
        model.authenticate(password)
        settle()
        assertTrue(state.unlocked)
        assertEquals(0, passwords.reads)
        model.prompt(Prompt.CHANGE)
        model.authenticate(password, "new password".toCharArray())
        settle()
        assertNull(passwords.stored)
        assertFalse(state.passwordSaved)
        model.lock()
        model.unlock()
        model.authenticate("new password".toCharArray())
        settle()
        assertTrue(state.unlocked)
    }

    private fun seedSavedPassword() {
        app.graph.vault.create(password)
        app.graph.vault.lock()
        passwords.stored = password
        model.resume()
        settle()
    }

    @Test fun lockedDuringDevicePromptCannotUseTheLateConfirmation() {
        seedSavedPassword()
        model.unlock()
        val request = checkNotNull(state.credentialRequest)
        val job = model.viewModelScope.launch {
            model.confirmDevice(request) {
                model.lock()
                true
            }
        }
        await { job.isCompleted && !state.working }
        assertFalse(state.unlocked)
        assertNull(state.credentialRequest)
        assertEquals(0, passwords.reads)
        assertEquals(0, passwords.saves)
    }

    private fun accept() {
        model.credentialResult(checkNotNull(state.credentialRequest), true)
        settle()
    }

    private fun settle() = await { !state.loading && !state.working && state.editor?.busy != true }

    private fun await(done: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(2_000) {
            main.idleFor(15, TimeUnit.MILLISECONDS)
            if (done()) return
            Thread.sleep(5)
        }
        fail("Credential operation timed out")
    }

    private class TestPasswords : PasswordStore {
        var secure = true
        var invalid = false
        var failSave = false
        var reads = 0
        var saves = 0
        var stored: CharArray? = null
        var saveInput: CharArray? = null
        var lastRead: CharArray? = null

        override fun available() = secure
        override fun exists() = stored != null

        override fun save(password: CharArray, active: () -> Boolean) {
            check(active())
            saves++
            saveInput = password
            if (failSave) throw InvalidKeyException()
            stored = password.copyOf()
            invalid = false
        }

        override fun read(active: () -> Boolean): CharArray {
            check(active())
            reads++
            if (invalid) throw InvalidKeyException()
            return checkNotNull(stored).copyOf().also { lastRead = it }
        }

        override fun forget() {
            stored = null
        }
    }
}
