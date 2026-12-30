package com.easytier.android.util

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.compositionLocalOf
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.easytier.android.R
import java.util.concurrent.Executor

/**
 * 生物识别 / 设备凭据验证失败分类，区分用户主动取消与需要反馈/恢复指引的系统故障。
 */
sealed interface SecretAuthFailure {
    /** 用户主动取消（返回键、负向按钮或系统取消）。 */
    data object UserCancelled : SecretAuthFailure

    /** 多次尝试失败触发临时锁定（通常需等待片刻后重试或改用设备锁屏凭据）。 */
    data object TemporaryLockout : SecretAuthFailure

    /** 多次尝试失败触发永久锁定（需先使用设备锁屏凭据解锁后恢复生物识别）。 */
    data object PermanentLockout : SecretAuthFailure

    /** 当前环境无法使用生物识别或设备凭据（硬件不可用、未录入凭据或宿主 Activity 不可用）。 */
    data object AuthenticatorUnavailable : SecretAuthFailure

    /** 其他认证失败或提示框拉起异常；[detail] 为经清洗的单行系统提示文案（不含堆栈）。 */
    data class Error(
        val detail: String? = null,
    ) : SecretAuthFailure
}

internal fun SecretAuthFailure.toUserMessage(resources: Resources): String? =
    when (this) {
        SecretAuthFailure.UserCancelled -> {
            null
        }

        SecretAuthFailure.TemporaryLockout -> {
            resources.getString(R.string.biometric_auth_error_temporary_lockout)
        }

        SecretAuthFailure.PermanentLockout -> {
            resources.getString(R.string.biometric_auth_error_permanent_lockout)
        }

        SecretAuthFailure.AuthenticatorUnavailable -> {
            resources.getString(R.string.biometric_auth_error_unavailable)
        }

        is SecretAuthFailure.Error -> {
            val sanitized = BiometricSecretGuard.sanitizeErrorDetail(detail)
            if (sanitized != null) {
                resources.getString(R.string.biometric_auth_error_generic_with_detail, sanitized)
            } else {
                resources.getString(R.string.biometric_auth_error_generic)
            }
        }
    }

/**
 * 敏感操作（查看密钥、导出 TOML / 二维码、应用锁）身份验证边界，便于 Compose 单元测试注入替身。
 */
internal fun interface SecretAuthenticator {
    fun authenticate(
        context: Context,
        title: String,
        subtitle: String?,
        onAuthenticated: () -> Unit,
        onCancelledOrFailed: (SecretAuthFailure) -> Unit,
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

    private const val MAX_ERROR_DETAIL_LENGTH = 160

    override fun authenticate(
        context: Context,
        title: String,
        subtitle: String?,
        onAuthenticated: () -> Unit,
        onCancelledOrFailed: (SecretAuthFailure) -> Unit,
    ) {
        authenticateWithLauncher(
            context = context,
            title = title,
            subtitle = subtitle,
            onAuthenticated = onAuthenticated,
            onCancelledOrFailed = onCancelledOrFailed,
            promptLauncher = { activity, executor, callback, promptInfo ->
                BiometricPrompt(activity, executor, callback).authenticate(promptInfo)
            },
        )
    }

    internal fun authenticateWithLauncher(
        context: Context,
        title: String,
        subtitle: String?,
        onAuthenticated: () -> Unit,
        onCancelledOrFailed: (SecretAuthFailure) -> Unit,
        promptLauncher: (
            FragmentActivity,
            Executor,
            BiometricPrompt.AuthenticationCallback,
            BiometricPrompt.PromptInfo,
        ) -> Unit,
    ) {
        if (!isDeviceSecure(context)) {
            onAuthenticated()
            return
        }

        val activity = context.findFragmentActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            onCancelledOrFailed(SecretAuthFailure.AuthenticatorUnavailable)
            return
        }

        val allowedAuthenticators = resolveAllowedAuthenticators(activity)
        if (allowedAuthenticators == null) {
            if (!isDeviceSecure(activity)) {
                onAuthenticated()
            } else {
                onCancelledOrFailed(SecretAuthFailure.AuthenticatorUnavailable)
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
                        onCancelledOrFailed(classifyAuthenticationError(errorCode, errString))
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
            promptLauncher(activity, executor, callback, promptInfo)
        }.onFailure {
            if (!isDeviceSecure(activity)) {
                onAuthenticated()
            } else {
                onCancelledOrFailed(SecretAuthFailure.Error(detail = null))
            }
        }
    }

    internal fun classifyAuthenticationError(
        errorCode: Int,
        errString: CharSequence? = null,
    ): SecretAuthFailure =
        when (errorCode) {
            BiometricPrompt.ERROR_USER_CANCELED,
            BiometricPrompt.ERROR_NEGATIVE_BUTTON,
            BiometricPrompt.ERROR_CANCELED,
            -> {
                SecretAuthFailure.UserCancelled
            }

            BiometricPrompt.ERROR_LOCKOUT -> {
                SecretAuthFailure.TemporaryLockout
            }

            BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> {
                SecretAuthFailure.PermanentLockout
            }

            BiometricPrompt.ERROR_HW_UNAVAILABLE,
            BiometricPrompt.ERROR_HW_NOT_PRESENT,
            BiometricPrompt.ERROR_NO_BIOMETRICS,
            BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
            -> {
                SecretAuthFailure.AuthenticatorUnavailable
            }

            else -> {
                SecretAuthFailure.Error(detail = sanitizeErrorDetail(errString))
            }
        }

    internal fun sanitizeErrorDetail(raw: CharSequence?): String? {
        val text = raw?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (text.length > MAX_ERROR_DETAIL_LENGTH) return null
        if (text.contains('\n') || text.contains('\r')) return null
        if (text.contains("Exception") ||
            text.contains("java.") ||
            text.contains("android.") ||
            text.contains("androidx.") ||
            text.contains("kotlin.")
        ) {
            return null
        }
        return text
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
