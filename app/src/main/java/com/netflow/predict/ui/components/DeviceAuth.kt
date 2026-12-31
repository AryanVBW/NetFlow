package com.netflow.predict.ui.components

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

// ═════════════════════════════════════════════════════════════════════════════
//  Device-owner authentication for app lock and sensitive actions.
//  API 30+: BiometricPrompt with BIOMETRIC_STRONG or the screen lock.
//  API 28–29: BiometricPrompt with BIOMETRIC_WEAK or the screen lock.
//  API 26–27: KeyguardManager's confirm-credential screen.
// ═════════════════════════════════════════════════════════════════════════════

/** Outcome of an authentication request. */
sealed interface AuthOutcome {
    /** The device owner authenticated. */
    data object Success : AuthOutcome

    /** The device has no secure screen lock, so authentication is impossible. */
    data object Unavailable : AuthOutcome

    /** The user dismissed the prompt. */
    data object Cancelled : AuthOutcome

    /** Authentication failed for good (e.g. too many attempts); [message] is from the system. */
    data class Error(val message: String?) : AuthOutcome
}

/** Platform plumbing shared by the app lock (MainActivity) and in-app confirmations. */
object DeviceAuth {

    /** True when this API level uses KeyguardManager's confirm-credential activity. */
    val usesCredentialIntent: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.P

    /** True when the device has a PIN, pattern or password, so the owner can authenticate. */
    fun isDeviceSecure(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /**
     * Confirm-credential intent for API 26–27, or null when the device has no secure lock.
     * Launch it for a result: RESULT_OK means success.
     */
    @Suppress("DEPRECATION")
    fun credentialIntent(context: Context, title: String, description: String?): Intent? =
        context.getSystemService(KeyguardManager::class.java)
            ?.createConfirmDeviceCredentialIntent(title, description)

    /**
     * Shows BiometricPrompt (API 28+) allowing biometrics or the screen lock.
     * [onResult] runs on the main thread exactly once.
     */
    fun showBiometricPrompt(
        activity: FragmentActivity,
        title: String,
        subtitle: String?,
        onResult: (AuthOutcome) -> Unit,
    ) {
        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL
        } else {
            Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .apply { if (subtitle != null) setSubtitle(subtitle) }
            .setAllowedAuthenticators(authenticators)
            .setConfirmationRequired(false)
            .build()
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onResult(AuthOutcome.Success)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                onResult(errorOutcome(context = activity, errorCode = errorCode, message = errString))
            }
        }
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback).authenticate(info)
    }

    private fun errorOutcome(context: Context, errorCode: Int, message: CharSequence): AuthOutcome = when (errorCode) {
        BiometricPrompt.ERROR_USER_CANCELED,
        BiometricPrompt.ERROR_CANCELED,
        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
        -> AuthOutcome.Cancelled
        BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
        BiometricPrompt.ERROR_HW_NOT_PRESENT,
        BiometricPrompt.ERROR_NO_BIOMETRICS,
        BiometricPrompt.ERROR_HW_UNAVAILABLE,
        -> if (isDeviceSecure(context)) AuthOutcome.Error(message.toString()) else AuthOutcome.Unavailable
        else -> AuthOutcome.Error(message.toString())
    }
}

/** The [FragmentActivity] hosting this context, if any. */
tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}

/**
 * Returns a function that asks the device owner to authenticate and reports the outcome
 * to [onResult]. Devices without a secure lock report [AuthOutcome.Unavailable] at once.
 */
@Composable
fun rememberDeviceAuthenticator(
    title: String,
    subtitle: String?,
    onResult: (AuthOutcome) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val currentOnResult by rememberUpdatedState(onResult)
    val credentialLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        currentOnResult(if (result.resultCode == Activity.RESULT_OK) AuthOutcome.Success else AuthOutcome.Cancelled)
    }
    return remember(context, credentialLauncher, title, subtitle) {
        {
            val activity = context.findFragmentActivity()
            when {
                !DeviceAuth.isDeviceSecure(context) -> currentOnResult(AuthOutcome.Unavailable)
                DeviceAuth.usesCredentialIntent -> {
                    val intent = DeviceAuth.credentialIntent(context = context, title = title, description = subtitle)
                    if (intent != null) credentialLauncher.launch(intent) else currentOnResult(AuthOutcome.Unavailable)
                }
                activity != null -> DeviceAuth.showBiometricPrompt(
                    activity = activity,
                    title = title,
                    subtitle = subtitle,
                    onResult = { currentOnResult(it) },
                )
                else -> currentOnResult(AuthOutcome.Error(message = null))
            }
        }
    }
}
