package com.example.openwebuichat

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * The optional app lock: fingerprint, face, or the phone's PIN / pattern / password.
 * Android shows its own prompt; the app never sees your fingerprint or PIN.
 */
class AppLock(private val activity: FragmentActivity) {

    private var onSuccess: (() -> Unit)? = null

    // Created up front (in onCreate), as BiometricPrompt requires.
    private val prompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onSuccess?.invoke()
                onSuccess = null
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                onSuccess = null
            }
        },
    )

    /** Whether the phone has a fingerprint, face or screen lock set up. */
    fun available(): Boolean =
        BiometricManager.from(activity).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    fun authenticate(title: String, then: () -> Unit) {
        onSuccess = then
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle("Use your fingerprint, face or screen lock")
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()
        try {
            prompt.authenticate(info)
        } catch (e: Exception) {
            onSuccess = null // e.g. called while the app was closing; the Unlock button tries again
        }
    }

    companion object {
        private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

        /** How long the app can be away before it locks again. */
        const val GRACE_MS = 30_000L

        /**
         * Set just before the app opens the camera, photo picker or file picker, so coming
         * back from them doesn't ask to unlock.
         */
        @Volatile
        var returningFromPicker = false
    }
}
