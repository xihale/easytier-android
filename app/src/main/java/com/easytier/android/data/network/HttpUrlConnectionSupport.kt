package com.easytier.android.data.network

import com.easytier.android.util.runIgnoringExceptions
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicBoolean

private const val DEFAULT_READ_BUFFER_SIZE = 8 * 1024

internal suspend fun <T> withCancellationDisconnect(
    connection: HttpURLConnection,
    block: suspend () -> T,
): T {
    val finished = AtomicBoolean(false)
    return coroutineScope {
        val watcher =
            launch(start = CoroutineStart.UNDISPATCHED) {
                suspendCancellableCoroutine<Unit> { cont ->
                    cont.invokeOnCancellation {
                        if (!finished.get()) {
                            runIgnoringExceptions { connection.disconnect() }
                        }
                    }
                }
            }
        try {
            currentCoroutineContext().ensureActive()
            block()
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            finished.set(true)
            watcher.cancel()
        }
    }
}

internal suspend fun readBytesLimited(
    input: InputStream,
    maxBytes: Int,
    bufferSize: Int = DEFAULT_READ_BUFFER_SIZE,
    onLimitExceeded: () -> Nothing = { throw IOException("Response exceeds $maxBytes bytes") },
): ByteArray {
    require(maxBytes >= 0) { "maxBytes must be non-negative" }
    require(bufferSize > 0) { "bufferSize must be positive" }
    val buffer = ByteArray(bufferSize)
    val out = ByteArrayOutputStream()
    var total = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) {
            onLimitExceeded()
        }
        out.write(buffer, 0, read)
    }
    currentCoroutineContext().ensureActive()
    return out.toByteArray()
}

internal suspend fun readUtf8Limited(
    input: InputStream,
    maxBytes: Int,
    bufferSize: Int = DEFAULT_READ_BUFFER_SIZE,
    onLimitExceeded: () -> Nothing = { throw IOException("Response exceeds $maxBytes bytes") },
): String =
    readBytesLimited(
        input = input,
        maxBytes = maxBytes,
        bufferSize = bufferSize,
        onLimitExceeded = onLimitExceeded,
    ).toString(Charsets.UTF_8)
