package com.easytier.android.util

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.compositionLocalOf
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * 敏感操作（查看密钥、导出 TOML / 二维码）身份验证边界，便于 Compose 单元测试注入替身。
 */
internal fun interface SecretAuthenticator {
    fun authenticate(
        context: Context,
        title: String,
        subtitle: String?,
        onAuthenticated: () -> Unit,
        onCancelledOrFailed: () -> Unit,
    )
}

internal val LocalSecretAuthenticator =
    compositionLocalOf<SecretAuthenticator> { BiometricSecretGuard }

/**
 * 共享的生物识别与设备锁屏凭据校验工具。
 *
 * - API 30+：优先使用 `BIOMETRIC_WEAK or DEVICE_CREDENTIAL`；
 * - API 24–29：通过系统生物识别或设备锁屏凭据回退验证；
 * - 未配置锁屏凭据（PIN / 图案 / 密码 / 生物识别）时优雅放行，不阻塞也不崩溃。
 */
object BiometricSecretGuard : SecretAuthenticator {
    private const val API30_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    override fun authenticate(
        context: Context,
        title: String,
        subtitle: String?,
        onAuthenticated: () -> Unit,
        onCancelledOrFailed: () -> Unit,
    ) {
        if (!isDeviceSecure(context)) {
            onAuthenticated()
            return
        }

        val activity = context.findFragmentActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            onCancelledOrFailed()
            return
        }

        val allowedAuthenticators = resolveAllowedAuthenticators(activity)
        if (allowedAuthenticators == null) {
            if (!isDeviceSecure(activity)) {
                onAuthenticated()
            } else {
                onCancelledOrFailed()
            }
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val callback =
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onAuthenticated()
                }

                override fun onAuthenticationError(
                    errorCode: Int,
                    errString: CharSequence,
                ) {
                    if (errorCode == BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL && !isDeviceSecure(activity)) {
                        onAuthenticated()
                    } else {
                        onCancelledOrFailed()
                    }
                }
            }

        val promptInfo =
            BiometricPrompt.PromptInfo
                .Builder()
                .setTitle(title)
                .apply {
                    if (!subtitle.isNullOrBlank()) {
                        setSubtitle(subtitle)
                    }
                }.setAllowedAuthenticators(allowedAuthenticators)
                .build()

        runCatching {
            BiometricPrompt(activity, executor, callback).authenticate(promptInfo)
        }.onFailure {
            if (!isDeviceSecure(activity)) {
                onAuthenticated()
            } else {
                onCancelledOrFailed()
            }
        }
    }

    internal fun isDeviceSecure(context: Context): Boolean {
        val keyguardManager = context.getSystemService(KeyguardManager::class.java)
        return keyguardManager?.isDeviceSecure == true
    }

    internal fun resolveAllowedAuthenticators(context: Context): Int? {
        if (!isDeviceSecure(context)) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val biometricManager = BiometricManager.from(context)
            when {
                biometricManager.canAuthenticate(API30_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS -> {
                    API30_AUTHENTICATORS
                }

                biometricManager.canAuthenticate(BiometricManager.Authenticators.DEVICE_CREDENTIAL) ==
                    BiometricManager.BIOMETRIC_SUCCESS -> {
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
                }

                else -> {
                    null
                }
            }
        } else {
            // API 24–29: androidx.biometric 1.1.0 supports BIOMETRIC_WEAK | DEVICE_CREDENTIAL
            // and automatically falls back to KeyguardManager device-credential confirmation
            // when biometric hardware is absent or unenrolled.
            API30_AUTHENTICATORS
        }
    }

    internal fun Context.findFragmentActivity(): FragmentActivity? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is FragmentActivity) return current
            current = current.baseContext
        }
        return current as? FragmentActivity
    }
}
