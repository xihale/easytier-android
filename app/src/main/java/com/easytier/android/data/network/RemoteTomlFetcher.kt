package com.easytier.android.data.network

import com.easytier.android.ui.screens.toml.MAX_IMPORT_TOML_BYTES
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface RemoteTomlUrlValidationError {
    data object Empty : RemoteTomlUrlValidationError

    data object NotHttps : RemoteTomlUrlValidationError

    data object InvalidUrl : RemoteTomlUrlValidationError
}

internal sealed interface RemoteTomlUrlValidationResult {
    data class Valid(
        val url: URL,
    ) : RemoteTomlUrlValidationResult

    data class Invalid(
        val error: RemoteTomlUrlValidationError,
    ) : RemoteTomlUrlValidationResult
}

internal sealed interface RemoteTomlFetchError {
    data class InvalidUrl(
        val reason: RemoteTomlUrlValidationError,
    ) : RemoteTomlFetchError

    data object RedirectToNonHttps : RemoteTomlFetchError

    data object TooManyRedirects : RemoteTomlFetchError

    data class HttpError(
        val code: Int,
    ) : RemoteTomlFetchError

    data object Timeout : RemoteTomlFetchError

    data class ResponseTooLarge(
        val maxBytes: Int,
    ) : RemoteTomlFetchError

    data object EmptyResponse : RemoteTomlFetchError

    data object InvalidUtf8OrBinary : RemoteTomlFetchError

    data class NetworkError(
        val detail: String? = null,
    ) : RemoteTomlFetchError
}

internal sealed interface RemoteTomlFetchResult {
    data class Success(
        val tomlText: String,
    ) : RemoteTomlFetchResult

    data class Failure(
        val error: RemoteTomlFetchError,
    ) : RemoteTomlFetchResult
}

internal fun validateRemoteTomlUrl(raw: String?): RemoteTomlUrlValidationResult {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) {
        return RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.Empty)
    }
    if (trimmed.contains('\\')) {
        return RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.InvalidUrl)
    }
    val uri = runCatching { URI(trimmed) }.getOrNull()
    if (uri == null) {
        val schemePrefix = trimmed.substringBefore("://", missingDelimiterValue = "")
        if (schemePrefix.isNotEmpty() && !schemePrefix.equals("https", ignoreCase = true) && trimmed.contains("://")) {
            return RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.NotHttps)
        }
        return RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.InvalidUrl)
    }
    val scheme = uri.scheme
    if (scheme == null) {
        return RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.NotHttps)
    }
    if (!scheme.equals("https", ignoreCase = true)) {
        return RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.NotHttps)
    }
    if (uri.rawUserInfo != null || uri.userInfo != null) {
        return RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.InvalidUrl)
    }
    val host = uri.host?.takeIf { it.isNotBlank() }
    if (host == null || host.endsWith('.')) {
        return RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.InvalidUrl)
    }
    if (uri.port != -1 && uri.port !in 1..65535) {
        return RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.InvalidUrl)
    }
    val url =
        runCatching { URL(trimmed) }.getOrNull()
            ?: return RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.InvalidUrl)
    return RemoteTomlUrlValidationResult.Valid(url)
}

/**
 * 零外部依赖的 HTTPS TOML 远程拉取器：
 * - 强制初始 URL 与每一跳重定向均满足严格 HTTPS 校验；
 * - 显式连接/读取超时与协程取消时即时断开底层 `HttpURLConnection`；
 * - 硬上限 1 MiB（`MAX_IMPORT_TOML_BYTES`），拒绝空内容与非 UTF-8/二进制响应。
 */
internal class RemoteTomlFetcher(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val connectionFactory: (URL) -> HttpURLConnection = { url ->
        url.openConnection() as HttpURLConnection
    },
    private val maxBytes: Int = MAX_IMPORT_TOML_BYTES,
    private val maxRedirects: Int = DEFAULT_MAX_REDIRECTS,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
    suspend fun fetch(rawUrl: String): RemoteTomlFetchResult {
        val initialValidation = validateRemoteTomlUrl(rawUrl)
        val initialUrl =
            when (initialValidation) {
                is RemoteTomlUrlValidationResult.Valid -> {
                    initialValidation.url
                }

                is RemoteTomlUrlValidationResult.Invalid -> {
                    return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.InvalidUrl(initialValidation.error))
                }
            }
        return withContext(ioDispatcher) {
            try {
                fetchValidated(initialUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteTomlFetchException) {
                RemoteTomlFetchResult.Failure(e.error)
            } catch (_: SocketTimeoutException) {
                currentCoroutineContext().ensureActive()
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.Timeout)
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.NetworkError(e.message))
            }
        }
    }

    private suspend fun fetchValidated(initialUrl: URL): RemoteTomlFetchResult {
        var currentUrl = initialUrl
        var redirects = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val connection =
                connectionFactory(currentUrl).apply {
                    instanceFollowRedirects = false
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", ACCEPT_HEADER)
                }
            try {
                val code =
                    withCancellationDisconnect(connection) {
                        connection.responseCode
                    }
                if (code in REDIRECT_CODES) {
                    val location = connection.getHeaderField("Location")
                    runCatching { connection.errorStream?.close() }
                    if (location.isNullOrBlank()) {
                        return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.HttpError(code))
                    }
                    if (++redirects > maxRedirects) {
                        return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.TooManyRedirects)
                    }
                    if (location.contains('\\')) {
                        return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.RedirectToNonHttps)
                    }
                    val resolvedUrl =
                        runCatching { URL(currentUrl, location).toString() }.getOrNull()
                            ?: return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.RedirectToNonHttps)
                    val nextValidated = validateRemoteTomlUrl(resolvedUrl)
                    currentUrl =
                        when (nextValidated) {
                            is RemoteTomlUrlValidationResult.Valid -> {
                                nextValidated.url
                            }

                            is RemoteTomlUrlValidationResult.Invalid -> {
                                return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.RedirectToNonHttps)
                            }
                        }
                    continue
                }
                if (code !in 200..299) {
                    runCatching { connection.errorStream?.close() }
                    return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.HttpError(code))
                }
                val declaredLength = connection.contentLengthLong
                if (declaredLength > maxBytes.toLong()) {
                    return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.ResponseTooLarge(maxBytes))
                }
                val bytes =
                    withCancellationDisconnect(connection) {
                        connection.inputStream.use { input ->
                            readBytesLimited(input, maxBytes)
                        }
                    }
                return decodeAndValidateTomlBytes(bytes)
            } finally {
                runCatching { connection.disconnect() }
            }
        }
    }

    private suspend fun <T> withCancellationDisconnect(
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
                                runCatching { connection.disconnect() }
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

    private suspend fun readBytesLimited(
        input: InputStream,
        limit: Int,
    ): ByteArray {
        val buffer = ByteArray(8 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) {
                throw RemoteTomlFetchException(RemoteTomlFetchError.ResponseTooLarge(limit))
            }
            out.write(buffer, 0, read)
        }
        currentCoroutineContext().ensureActive()
        return out.toByteArray()
    }

    private fun decodeAndValidateTomlBytes(bytes: ByteArray): RemoteTomlFetchResult {
        if (bytes.isEmpty()) {
            return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.EmptyResponse)
        }
        if (bytes.any { it == 0.toByte() }) {
            return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.InvalidUtf8OrBinary)
        }
        val decoded =
            try {
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (_: CharacterCodingException) {
                return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.InvalidUtf8OrBinary)
            }
        val normalized = decoded.removePrefix("\uFEFF")
        if (normalized.isBlank()) {
            return RemoteTomlFetchResult.Failure(RemoteTomlFetchError.EmptyResponse)
        }
        return RemoteTomlFetchResult.Success(normalized)
    }

    private class RemoteTomlFetchException(
        val error: RemoteTomlFetchError,
    ) : IOException()

    companion object {
        const val DEFAULT_MAX_REDIRECTS = 5
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        const val DEFAULT_READ_TIMEOUT_MS = 15_000
        private const val USER_AGENT = "easytier-android"
        private const val ACCEPT_HEADER = "application/toml, text/plain;q=0.9, */*;q=0.1"
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
