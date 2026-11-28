package com.mysoftwares.todo

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Optional app lock: fingerprint / face, or the phone's PIN, pattern or password.
 * Alarms and notifications keep working while the app is locked.
 */
object AppLock {
    /** Locked again after the app was in the background this long. */
    private const val RELOCK_MS = 60_000L
    private var unlocked = false
    private var leftAt = 0L

    private fun prefs(c: Context) = try {
        c.applicationContext.getSharedPreferences("lock", Context.MODE_PRIVATE)
    } catch (_: Exception) { null }

    fun enabled(c: Context) = prefs(c)?.getBoolean("on", false) ?: false
    fun setEnabled(c: Context, on: Boolean) { prefs(c)?.edit()?.putBoolean("on", on)?.apply(); if (on) unlocked = true }

    private val authenticators get() =
        if (Build.VERSION.SDK_INT >= 30) BIOMETRIC_WEAK or DEVICE_CREDENTIAL else BIOMETRIC_WEAK

    /** True if the phone has a screen lock or fingerprint we can use. */
    fun available(c: Context): Boolean {
        val bm = BiometricManager.from(c)
        return bm.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS ||
            (Build.VERSION.SDK_INT < 30 && (c.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure == true))
    }

    fun needsUnlock(c: Context): Boolean =
        enabled(c) && (!unlocked || (leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > RELOCK_MS))

    private var started = 0

    /** Counts visible screens; when the last one goes to the background the 1-minute timer starts. */
    fun register(app: android.app.Application) {
        app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) { started++ }
            override fun onActivityStopped(a: android.app.Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0 && !a.isChangingConfigurations) leftAt = SystemClock.elapsedRealtime()
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
    }

    fun prompt(activity: FragmentActivity, onSuccess: () -> Unit, onCancel: () -> Unit = {}) {
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(activity.getString(R.string.lock_title))
            .setSubtitle(activity.getString(R.string.lock_subtitle))
            .apply {
                if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(authenticators)
                else @Suppress("DEPRECATION") setDeviceCredentialAllowed(true)
            }
            .build()
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                unlocked = true; leftAt = 0; onSuccess()
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { onCancel() }
        }).authenticate(info)
    }
}
