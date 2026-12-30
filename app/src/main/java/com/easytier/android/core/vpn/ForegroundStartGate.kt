package com.easytier.android.core.vpn

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * 前台服务启动/延后停止状态门控。
 *
 * 用于解决 Android 12+ 上 `startForegroundService` 已发出但 `onStartCommand` 尚未执行时
 * 立即调用 `stopService` 触发 `ForegroundServiceDidNotStartInTimeException` 的竞态：
 * 此时将停止请求延后，待 `onStartCommand` 切入前台后由 [consumePendingStop] 消费并自停。
 *
 * 每个服务应持有独立实例，避免停止一个服务影响另一个服务的待启动状态。
 */
internal class ForegroundStartGate {
    private val stateLock = Any()
    private var pendingStartForeground = false
    private var stopRequested = false

    fun hasPendingStart(): Boolean =
        synchronized(stateLock) {
            pendingStartForeground
        }

    fun markStartForegroundCalled() =
        synchronized(stateLock) {
            pendingStartForeground = false
        }

    fun consumePendingStop(): Boolean =
        synchronized(stateLock) {
            pendingStartForeground = false
            val shouldStop = stopRequested
            stopRequested = false
            shouldStop
        }

    fun clearPendingStart() =
        synchronized(stateLock) {
            pendingStartForeground = false
            stopRequested = false
        }

    fun startForegroundService(
        context: Context,
        intent: Intent,
        onFailure: (Throwable) -> Unit = {},
    ) = startForegroundService(onFailure = onFailure) {
        ContextCompat.startForegroundService(context, intent)
    }

    internal fun startForegroundService(
        onFailure: (Throwable) -> Unit = {},
        launcher: () -> Unit,
    ) {
        synchronized(stateLock) {
            stopRequested = false
            pendingStartForeground = true
        }
        runCatching {
            launcher()
        }.onFailure { err ->
            clearPendingStart()
            onFailure(err)
        }
    }

    fun stopOrDefer(
        context: Context,
        intent: Intent,
        onFailure: (Throwable) -> Unit = {},
    ) = stopOrDefer(onFailure = onFailure) {
        context.stopService(intent)
    }

    internal fun stopOrDefer(
        onFailure: (Throwable) -> Unit = {},
        stopper: () -> Unit,
    ) {
        val deferStop =
            synchronized(stateLock) {
                if (pendingStartForeground) {
                    stopRequested = true
                    true
                } else {
                    stopRequested = false
                    false
                }
            }
        // 若 startForegroundService 刚发出但 onStartCommand 尚未执行，
        // 直接 stopService 会导致 Android 12+ 抛 ForegroundServiceDidNotStartInTimeException 崩溃；
        // 标记延后停止，由 onStartCommand 在 startForeground 后立即 stopSelf。
        if (deferStop) return
        runCatching {
            stopper()
        }.onFailure(onFailure)
    }
}
