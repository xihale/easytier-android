package com.easytier.android.util

import kotlinx.coroutines.CancellationException

/**
 * 执行最佳努力（best-effort）副作用块，忽略非取消类 [Exception]，同时确保 [CancellationException] 与 [Error] 正常传播。
 */
internal inline fun runIgnoringExceptions(block: () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Best-effort side effect; ignore non-cancellation exceptions.
    }
}
