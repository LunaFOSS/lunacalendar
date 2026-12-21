package com.lunacalendar.app

import android.app.Application
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.Looper
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.RealObject
import org.robolectric.annotation.Resetter
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 35], application = Application::class, shadows = [DeviceAuthenticationTest.PromptShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class DeviceAuthenticationTest {
    private lateinit var controller: ActivityController<FragmentActivity>
    private lateinit var authentication: DeviceAuthentication
    private lateinit var keyguard: KeyguardManager
    private val main get() = shadowOf(Looper.getMainLooper())

    @Before fun create() {
        controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity = controller.get()
        keyguard = activity.getSystemService(KeyguardManager::class.java)
        shadowOf(keyguard).setIsDeviceSecure(true)
        shadowOf(keyguard).setIsDeviceLocked(false)
        authentication = DeviceAuthentication(activity)
    }

    @After fun destroy() = controller.close()

    private fun start(): Deferred<Boolean> {
        val result = controller.get().lifecycleScope.async { authentication.authenticate() }
        main.idleFor(1, TimeUnit.SECONDS)
        return result
    }

    private fun Deferred<Boolean>.outcome(): Boolean {
        main.idleFor(1, TimeUnit.SECONDS)
        assertTrue("Authentication did not finish", isCompleted)
        return runBlocking { await() }
    }

    @Test fun combinedPromptAcceptsStrongBiometric() {
        val result = start()
        val prompt = checkNotNull(PromptShadow.pending)
        assertEquals(BIOMETRIC_STRONG or DEVICE_CREDENTIAL, prompt.methods)
        assertFalse(result.isCompleted)
        prompt.success(BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC)
        assertTrue(result.outcome())
    }

    @Test fun combinedPromptAlsoAcceptsScreenCredential() {
        val result = start()
        val prompt = checkNotNull(PromptShadow.pending)
        assertEquals(BIOMETRIC_STRONG or DEVICE_CREDENTIAL, prompt.methods)
        prompt.success(BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL)
        assertTrue(result.outcome())
    }

    @Test fun userCancellationDoesNotLaunchAnotherPrompt() {
        val result = start()
        val prompt = checkNotNull(PromptShadow.pending)
        prompt.executor.execute {
            prompt.callback.onAuthenticationError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "Cancelled")
        }
        assertFalse(result.outcome())
        assertSame(prompt, PromptShadow.pending)
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    @Test fun cancellingTheCallerCancelsThePromptAndDiscardsLateSuccess() {
        val result = start()
        val prompt = checkNotNull(PromptShadow.pending)
        result.cancel()
        main.idle()
        assertTrue(prompt.signal.isCanceled)
        prompt.success(BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC)
        main.idle()
        assertTrue(result.isCancelled)
    }

    @Test fun aLockedDeviceCannotCompleteAuthentication() {
        val result = start()
        val prompt = checkNotNull(PromptShadow.pending)
        shadowOf(keyguard).setIsDeviceLocked(true)
        prompt.success(BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL)
        assertFalse(result.outcome())
    }

    // Let the real AndroidX prompt and its fragment run. Intercept only the platform sensor boundary.
    @Implements(BiometricPrompt::class)
    class PromptShadow {
        @RealObject lateinit var platform: BiometricPrompt

        @Implementation
        fun authenticate(signal: CancellationSignal, executor: Executor, callback: BiometricPrompt.AuthenticationCallback) {
            pending = Request(platform.allowedAuthenticators, signal, executor, callback)
        }

        companion object {
            var pending: Request? = null
            @JvmStatic @Resetter fun reset() { pending = null }
        }
    }

    class Request(val methods: Int, val signal: CancellationSignal, val executor: Executor,
        val callback: BiometricPrompt.AuthenticationCallback) {
        fun success(type: Int) {
            val result = ReflectionHelpers.callConstructor(BiometricPrompt.AuthenticationResult::class.java,
                ClassParameter.from(BiometricPrompt.CryptoObject::class.java, null),
                ClassParameter.from(Int::class.javaPrimitiveType, type))
            executor.execute { callback.onAuthenticationSucceeded(result) }
        }
    }
}
