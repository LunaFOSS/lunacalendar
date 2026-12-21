@file:Suppress("DEPRECATION")

package com.lunacalendar.app

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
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
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager
import org.robolectric.shadows.ShadowFingerprintManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 29], application = Application::class)
class LegacyAuthenticationTest {
    private val controller = Robolectric.buildActivity(FragmentActivity::class.java)
    private val activity = controller.get()
    private val main = shadowOf(Looper.getMainLooper())
    private lateinit var auth: DeviceAuthentication

    @Before fun setup() {
        activity.setTheme(R.style.Theme_LunaCalendar)
        controller.setup()
        shadowOf(activity.getSystemService(KeyguardManager::class.java)).apply {
            setIsDeviceSecure(true)
            setIsDeviceLocked(false)
        }
        auth = DeviceAuthentication(activity)
    }

    @After fun tearDown() {
        controller.pause().stop().destroy()
    }

    private fun request() = activity.lifecycleScope.async { auth.authenticate() }.also { main.idle() }

    @Test fun unavailableBiometricsUseSeparateCredentialsAndIgnoreAbandonedResults() {
        if (Build.VERSION.SDK_INT >= 29) {
            val service = activity.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
            Shadow.extract<ShadowBiometricManager>(service).setCanAuthenticate(false)
        }
        val first = request()
        val abandoned = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
        first.cancel()
        main.idle()
        val second = request()
        val current = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
        assertNotEquals(abandoned.requestCode, current.requestCode)
        activity.activityResultRegistry.dispatchResult(abandoned.requestCode, Activity.RESULT_OK, null)
        main.idle()
        assertFalse(second.isCompleted)
        activity.activityResultRegistry.dispatchResult(current.requestCode, Activity.RESULT_OK, null)
        main.idle()
        assertTrue(second.isCompleted)
        assertTrue(runBlocking { second.await() })
    }

    @Test @Config(sdk = [26])
    fun enrolledFingerprintCanSucceedAfterARetryAndOffersCredentialFallback() {
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_FINGERPRINT, true)
        val fingerprint = Shadow.extract<ShadowFingerprintManager>(activity.getSystemService("fingerprint"))
        fingerprint.setIsHardwareDetected(true)
        fingerprint.setDefaultFingerprints(1)
        val info = checkNotNull(auth.promptInfo())
        assertEquals(BIOMETRIC_STRONG, info.allowedAuthenticators)
        assertEquals("Use device credential", info.negativeButtonText)
        val result = request()
        fingerprint.authenticationFails()
        main.idle()
        assertFalse(result.isCompleted)
        fingerprint.authenticationSucceeds()
        main.idle()
        assertTrue(result.isCompleted)
        assertTrue(runBlocking { result.await() })
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test @Config(sdk = [29])
    fun cancellingTheBiometricPromptDoesNotLaunchAnotherPrompt() {
        assertFalse(useCredential(BiometricPrompt.ERROR_USER_CANCELED))
        assertFalse(useCredential(BiometricPrompt.ERROR_CANCELED))
        assertTrue(useCredential(BiometricPrompt.ERROR_NEGATIVE_BUTTON))
        assertTrue(useCredential(BiometricPrompt.ERROR_LOCKOUT))
        assertTrue(useCredential(BiometricPrompt.ERROR_NO_BIOMETRICS))
    }
}
