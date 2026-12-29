package com.easytier.android.util

import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.WeakHashMap

/**
 * 按 Window 维度引用计数的 `FLAG_SECURE` 控制器。
 *
 * 多个敏感界面同时开启（例如已解锁的 TOML 导出页 + 二维码弹窗）时，
 * 仅在最后一个持有者释放后才清除 `FLAG_SECURE`，避免误清防截屏标志。
 */
internal object SecureWindowController {
    private val activeTokens = WeakHashMap<Window, MutableSet<Any>>()

    fun acquire(
        window: Window,
        token: Any,
    ) {
        val tokens = activeTokens.getOrPut(window) { LinkedHashSet() }
        tokens.add(token)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun release(
        window: Window,
        token: Any,
    ) {
        val tokens = activeTokens[window] ?: return
        tokens.remove(token)
        if (tokens.isEmpty()) {
            activeTokens.remove(window)
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun activeCount(window: Window): Int = activeTokens[window]?.size ?: 0
}

/**
 * 生命周期感知的防截屏（`FLAG_SECURE`）副作用。
 *
 * - 当 [enabled] 为 true 时对宿主 Activity 窗口及当前 Dialog 窗口（如 ModalBottomSheet）启用 `FLAG_SECURE`；
 * - 在 [enabled] 变为 false、组件离开组合或收到 `ON_STOP`（退到后台）时释放标志；
 * - 收到 `ON_STOP` 时触发可选的 [onStop] 回调（用于自动重新隐藏密钥或锁定导出会话）。
 */
@Composable
internal fun SecureWindowEffect(
    enabled: Boolean,
    lifecycleOwner: LifecycleOwner = LocalLifecycleOwner.current,
    onStop: (() -> Unit)? = null,
) {
    val view = LocalView.current
    val activity = LocalActivity.current
    val currentOnStop by rememberUpdatedState(onStop)
    val token = remember { Any() }

    val windows =
        remember(view, activity) {
            buildList {
                (view.parent as? DialogWindowProvider)?.window?.let(::add)
                activity?.window?.let { activityWindow ->
                    if (activityWindow !in this) add(activityWindow)
                }
            }
        }

    DisposableEffect(lifecycleOwner, windows, enabled) {
        fun acquireAll() {
            windows.forEach { SecureWindowController.acquire(it, token) }
        }

        fun releaseAll() {
            windows.forEach { SecureWindowController.release(it, token) }
        }

        if (enabled) {
            acquireAll()
        }

        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> {
                        releaseAll()
                        currentOnStop?.invoke()
                    }

                    Lifecycle.Event.ON_START -> {
                        if (enabled) {
                            acquireAll()
                        }
                    }

                    else -> {}
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            releaseAll()
        }
    }
}

/**
 * 应用级全局防截屏（`FLAG_SECURE`）副作用，用于「防截屏保护」开关及应用锁锁定态。
 *
 * 与单页敏感界面的 [SecureWindowEffect] 不同：
 * - 不在 `ON_STOP` 释放标志，以确保系统最近任务（Recents）缩略图保持遮蔽；
 * - 使用独立引用计数 token，与局部敏感页互不干扰。
 */
@Composable
internal fun GlobalSecureWindowEffect(
    enabled: Boolean,
    token: Any = remember { Any() },
) {
    val activity = LocalActivity.current
    val window = activity?.window

    DisposableEffect(window, enabled, token) {
        if (window != null) {
            if (enabled) {
                SecureWindowController.acquire(window, token)
            } else {
                SecureWindowController.release(window, token)
            }
        }
        onDispose {
            if (window != null) {
                SecureWindowController.release(window, token)
            }
        }
    }
}
