package com.lunacalendar.app

import android.app.Activity
import android.app.KeyguardManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.withResumed
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal class DeviceAuthentication(private val activity: FragmentActivity) {
    private enum class Result { SUCCESS, CANCEL, CREDENTIAL }

    // AndroidX keeps the prompt across rotation and forwards results to the newest callback.
    // Keep the original recipient until its terminal callback, even if the request was cancelled.
    private class Requests : ViewModel() {
        var biometric: CompletableDeferred<Result>? = null
        fun finish(result: Result) {
            val request = biometric ?: return
            biometric = null
            request.complete(result)
        }
    }

    private val requests = ViewModelProvider(activity, viewModelFactory { initializer { Requests() } })[Requests::class.java]
    private val keyguard = activity.getSystemService(KeyguardManager::class.java)
    private val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                requests.finish(Result.SUCCESS)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                requests.finish(if (Build.VERSION.SDK_INT < 30 && useCredential(errorCode)) Result.CREDENTIAL else Result.CANCEL)
            }
        })

    suspend fun authenticate(): Boolean {
        return try {
            val accepted = when (showPrompt()) {
                Result.SUCCESS -> true
                Result.CANCEL -> false
                Result.CREDENTIAL -> confirmCredential()
            }
            // A credential activity can deliver its result before onResume.
            accepted && activity.lifecycle.withResumed { !activity.isFinishing && !keyguard.isDeviceLocked }
        } catch (_: RuntimeException) {
            coroutineContext.ensureActive()
            false
        }
    }

    private suspend fun showPrompt(): Result {
        val ready = activity.lifecycle.withResumed {
            !activity.isFinishing && !activity.supportFragmentManager.isStateSaved && keyguard.isDeviceSecure
        }
        if (!ready || requests.biometric?.isActive == true) return Result.CANCEL
        // A cancelled prompt can still send a callback. Use an independently tracked activity result.
        if (requests.biometric != null) return Result.CREDENTIAL
        val info = promptInfo() ?: return Result.CREDENTIAL
        val request = CompletableDeferred<Result>()
        requests.biometric = request
        return try {
            prompt.authenticate(info)
            request.await()
        } finally {
            if (requests.biometric === request) {
                request.cancel()
                prompt.cancelAuthentication()
            }
        }
    }

    internal fun promptInfo(): BiometricPrompt.PromptInfo? {
        val builder = BiometricPrompt.PromptInfo.Builder().setTitle(activity.getString(R.string.app_name))
        if (Build.VERSION.SDK_INT >= 30) {
            return builder.setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build()
        }
        // Older Android releases need a separate route to the PIN, pattern or password.
        val available = BiometricManager.from(activity).canAuthenticate(BIOMETRIC_STRONG)
        if (available != BiometricManager.BIOMETRIC_SUCCESS && available != BiometricManager.BIOMETRIC_STATUS_UNKNOWN) return null
        return builder.setAllowedAuthenticators(BIOMETRIC_STRONG).setNegativeButtonText("Use device credential").build()
    }

    @Suppress("DEPRECATION")
    private suspend fun confirmCredential(): Boolean {
        val intent = keyguard.createConfirmDeviceCredentialIntent(activity.getString(R.string.app_name), null) ?: return false
        val result = CompletableDeferred<Boolean>()
        val launcher = activity.activityResultRegistry.register("credential-${UUID.randomUUID()}",
            ActivityResultContracts.StartActivityForResult()) { result.complete(it.resultCode == Activity.RESULT_OK) }
        return try {
            activity.lifecycle.withResumed { launcher.launch(intent) }
            result.await()
        } finally {
            launcher.unregister()
        }
    }
}

internal fun useCredential(error: Int) = when (error) {
    BiometricPrompt.ERROR_NEGATIVE_BUTTON, BiometricPrompt.ERROR_HW_NOT_PRESENT,
    BiometricPrompt.ERROR_HW_UNAVAILABLE, BiometricPrompt.ERROR_NO_BIOMETRICS,
    BiometricPrompt.ERROR_LOCKOUT, BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
    BiometricPrompt.ERROR_SECURITY_UPDATE_REQUIRED -> true
    else -> false
}
