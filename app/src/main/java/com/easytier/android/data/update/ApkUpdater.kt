package com.easytier.android.data.update

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.easytier.android.util.runIgnoringExceptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** 应用内 APK 下载/校验失败的类型化错误。 */
sealed interface ApkUpdateError {
    data class HttpError(
        val code: Int,
    ) : ApkUpdateError

    data object NetworkError : ApkUpdateError

    data object TooManyRedirects : ApkUpdateError

    data object UntrustedUrl : ApkUpdateError

    data object ChecksumMissing : ApkUpdateError

    data object ChecksumMismatch : ApkUpdateError

    data object EmptyFile : ApkUpdateError

    data object SignatureMismatch : ApkUpdateError

    data object Unknown : ApkUpdateError
}

internal class ApkUpdateException(
    val error: ApkUpdateError,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

internal fun mapUpdateError(e: Throwable): ApkUpdateError =
    when (e) {
        is ApkUpdateException -> e.error
        is SecurityException -> ApkUpdateError.SignatureMismatch
        is IOException -> ApkUpdateError.NetworkError
        else -> ApkUpdateError.Unknown
    }

/** 应用内 APK 下载状态。 */
sealed interface ApkDownloadState {
    data object Idle : ApkDownloadState

    data class Downloading(
        val version: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : ApkDownloadState {
        /** 0f..1f；总大小未知时为 null（UI 展示不确定进度条）。 */
        val progress: Float?
            get() =
                if (totalBytes > 0L) {
                    (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    null
                }
    }

    data class Ready(
        val version: String,
        val file: File,
    ) : ApkDownloadState

    data class Failed(
        val version: String,
        val error: ApkUpdateError,
    ) : ApkDownloadState
}

/**
 * 应用内 APK 下载与安装管理器（零额外依赖）。
 *
 * - 挂在应用级 [com.easytier.android.AppContainer] 中：关闭弹窗或切换页面后下载继续进行。
 * - 仅允许白名单 HTTPS 域名（含所有 3xx 重定向跳转目标）。
 * - 先写 `.part` 临时文件，校验 SHA-256 摘要以及 APK 包名/签名证书通过后才原子重命名。
 * - 复用同版本缓存前同样重新校验完整性与签名，并自动清理旧版本或未通过校验的残留缓存。
 */
class ApkUpdater internal constructor(
    private val cacheDirProvider: () -> File,
    private val scope: CoroutineScope,
    private val isMainThreadCheck: () -> Boolean = {
        runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onDiskProbe: () -> Unit = {},
    private val appContext: Context? = null,
    private val connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val apkVerifier: (Context?, File) -> Unit = { ctx, file ->
        ApkVerifier.verifyApk(requireNotNull(ctx) { "Context is required for APK verification" }, file)
    },
    private val outputStreamFactory: (File) -> OutputStream = { FileOutputStream(it) },
    private val monotonicMillisProvider: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    constructor(appContext: Context, scope: CoroutineScope) : this(
        cacheDirProvider = { appContext.cacheDir },
        scope = scope,
        appContext = appContext,
        connectionFactory = { it.openConnection() as HttpURLConnection },
        apkVerifier = { ctx, file -> ApkVerifier.verifyApk(requireNotNull(ctx), file) },
    )

    private val _state = MutableStateFlow<ApkDownloadState>(ApkDownloadState.Idle)
    val state: StateFlow<ApkDownloadState> = _state.asStateFlow()

    private data class CachedApk(
        val version: String,
        val size: Long,
        val sha256: String?,
        val file: File,
    )

    private data class ProbeKey(
        val version: String,
        val expectedSize: Long,
        val expectedSha256: String?,
    )

    private val downloadLock = Any()
    private var downloadJob: Job? = null
    private val activeDownloadJobs = mutableListOf<Job>()

    @Volatile
    private var cachedApkRef: CachedApk? = null

    private val probeLock = Any()
    private var probeJob: Job? = null
    private var probeKey: ProbeKey? = null

    private fun isMainThread(): Boolean = isMainThreadCheck()

    internal fun setStateForTest(state: ApkDownloadState) {
        _state.value = state
    }

    private fun clearProbeTracking() {
        val active: Job?
        synchronized(probeLock) {
            active = probeJob
            probeJob = null
            probeKey = null
        }
        active?.cancel()
    }

    private fun matchingCachedApk(
        version: String,
        expectedSize: Long,
        normalizedExpectedSha256: String?,
    ): File? {
        val cached = cachedApkRef ?: return null
        return if (
            cached.version == version &&
            (expectedSize <= 0L || cached.size == expectedSize) &&
            (normalizedExpectedSha256 == null || cached.sha256 == normalizedExpectedSha256)
        ) {
            cached.file
        } else {
            null
        }
    }

    private fun launchMainThreadProbe(
        version: String,
        expectedSize: Long,
        expectedSha256: String?,
    ): File? {
        val key = ProbeKey(version, expectedSize, expectedSha256)
        var previousJob: Job? = null
        val newJob: Job
        synchronized(probeLock) {
            matchingCachedApk(version, expectedSize, expectedSha256)?.let { return it }
            val active = probeJob
            if (probeKey == key && active != null && !active.isCompleted && !active.isCancelled) {
                return null
            }
            if (probeKey != key) {
                previousJob = active
            }
            probeKey = key
            var jobRef: Job? = null
            newJob =
                scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
                    try {
                        val file = cachedApkOnDisk(version, expectedSize, expectedSha256)
                        ensureActive()
                        file?.let {
                            cachedApkRef = CachedApk(version, it.length(), expectedSha256, it)
                        }
                    } finally {
                        synchronized(probeLock) {
                            if (probeJob === jobRef) {
                                probeJob = null
                                probeKey = null
                            }
                        }
                    }
                }
            jobRef = newJob
            probeJob = newJob
        }
        previousJob?.cancel()
        newJob.start()
        return null
    }

    private fun monotonicMillis(): Long = monotonicMillisProvider()

    private fun updatesDir(create: Boolean = true): File =
        File(cacheDirProvider(), UPDATES_DIR_NAME).apply {
            if (create) mkdirs()
        }

    private fun targetApkFile(
        version: String,
        createDir: Boolean = true,
    ): File {
        val safe = version.replace(SAFE_VERSION_REGEX, "_")
        return File(updatesDir(create = createDir), "easytier-v$safe.apk")
    }

    internal fun cachedApkOnDisk(
        version: String,
        expectedSize: Long = 0L,
        expectedSha256: String? = null,
    ): File? {
        onDiskProbe()
        val file = targetApkFile(version, createDir = false)
        if (!file.isFile) return null
        val size = file.length()
        if (size <= 0L || (expectedSize > 0L && size != expectedSize)) {
            deleteUnverifiedCache(file)
            return null
        }
        val normalizedExpectedSha256 = parseSha256Digest(expectedSha256)
        if (normalizedExpectedSha256 != null) {
            val actualSha256 = runCatching { sha256Hex(file) }.getOrNull()
            if (actualSha256 == null || !constantTimeHexEquals(actualSha256, normalizedExpectedSha256)) {
                deleteUnverifiedCache(file)
                return null
            }
        }
        val verified = runCatching { apkVerifier(appContext, file) }.isSuccess
        if (!verified) {
            deleteUnverifiedCache(file)
            return null
        }
        return file
    }

    private fun deleteUnverifiedCache(file: File) {
        if (cachedApkRef?.file?.absolutePath == file.absolutePath) {
            cachedApkRef = null
        }
        runIgnoringExceptions { file.delete() }
    }

    /** 检查是否已有同版本已下载好且通过校验的完整 APK 缓存（主线程不执行同步磁盘 IO）。 */
    fun cachedApk(
        version: String,
        expectedSize: Long = 0L,
        expectedSha256: String? = null,
    ): File? {
        val normalizedExpectedSha256 = parseSha256Digest(expectedSha256)
        matchingCachedApk(version, expectedSize, normalizedExpectedSha256)?.let { return it }
        val current = _state.value
        if (current is ApkDownloadState.Downloading && current.version == version) {
            return null
        }
        if (isMainThread()) {
            return launchMainThreadProbe(version, expectedSize, normalizedExpectedSha256)
        }
        return cachedApkOnDisk(version, expectedSize, normalizedExpectedSha256)?.also { file ->
            cachedApkRef = CachedApk(version, file.length(), normalizedExpectedSha256, file)
        }
    }

    /** 开始应用内下载指定版本 APK；若正在下载同版本则忽略重复调用。 */
    fun startDownload(info: ReleaseInfo) {
        val apkUrl = info.apkUrl?.takeIf { it.isNotBlank() } ?: return
        val jobsToAwait: List<Job>
        val newJob: Job
        synchronized(downloadLock) {
            val current = _state.value
            if (current is ApkDownloadState.Downloading && current.version == info.version) {
                return
            }
            activeDownloadJobs.removeAll { it.isCompleted }
            jobsToAwait = activeDownloadJobs.toList()
            var jobRef: Job? = null
            newJob =
                scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
                    var part: File? = null
                    try {
                        withContext(NonCancellable) {
                            jobsToAwait.forEach { it.cancelAndJoin() }
                        }
                        ensureActive()

                        // 先校验初始 APK URL 白名单，拒绝明文 HTTP 或非 GitHub 域名，避免写盘或发起连接
                        requireTrustedDownloadUrl(apkUrl)

                        val expectedSha256 = resolveExpectedSha256(info, apkUrl)

                        // 已缓存且通过 SHA-256 与签名校验的完整包直接就绪，无需重复下载
                        cachedApkOnDisk(info.version, info.apkSize, expectedSha256)?.let { existing ->
                            cachedApkRef = CachedApk(info.version, existing.length(), expectedSha256, existing)
                            _state.value = ApkDownloadState.Ready(info.version, existing)
                            return@launch
                        }

                        val target = targetApkFile(info.version)
                        val partFile = File(target.parentFile, "${target.name}.part")
                        part = partFile
                        cleanupOldFiles(keepName = target.name)
                        partFile.delete()
                        _state.value =
                            ApkDownloadState.Downloading(
                                version = info.version,
                                downloadedBytes = 0L,
                                totalBytes = info.apkSize,
                            )

                        val computedSha256 =
                            downloadWithRedirects(
                                urlString = apkUrl,
                                dest = partFile,
                                fallbackTotal = info.apkSize,
                            ) { downloaded, total ->
                                _state.value =
                                    ApkDownloadState.Downloading(
                                        version = info.version,
                                        downloadedBytes = downloaded,
                                        totalBytes = total,
                                    )
                            }

                        ensureActive()
                        if (!constantTimeHexEquals(computedSha256, expectedSha256)) {
                            throw ApkUpdateException(
                                ApkUpdateError.ChecksumMismatch,
                                "APK SHA-256 checksum mismatch",
                            )
                        }
                        apkVerifier(appContext, partFile)

                        if (target.exists()) target.delete()
                        if (!partFile.renameTo(target)) {
                            partFile.copyTo(target, overwrite = true)
                            partFile.delete()
                        }
                        cachedApkRef = CachedApk(info.version, target.length(), expectedSha256, target)
                        _state.value = ApkDownloadState.Ready(info.version, target)
                    } catch (e: CancellationException) {
                        part?.delete()
                        if ((_state.value as? ApkDownloadState.Downloading)?.version == info.version) {
                            _state.value = ApkDownloadState.Idle
                        }
                        throw e
                    } catch (e: Exception) {
                        part?.delete()
                        if (!currentCoroutineContext().isActive) {
                            if ((_state.value as? ApkDownloadState.Downloading)?.version == info.version) {
                                _state.value = ApkDownloadState.Idle
                            }
                            currentCoroutineContext().ensureActive()
                        }
                        _state.value =
                            ApkDownloadState.Failed(
                                version = info.version,
                                error = mapUpdateError(e),
                            )
                    } finally {
                        synchronized(downloadLock) {
                            activeDownloadJobs.remove(jobRef)
                            if (downloadJob === jobRef) {
                                downloadJob = null
                            }
                        }
                    }
                }
            jobRef = newJob
            downloadJob = newJob
            activeDownloadJobs.add(newJob)
        }
        clearProbeTracking()
        jobsToAwait.forEach { it.cancel() }
        newJob.start()
    }

    /** 取消当前下载并异步清理临时文件。 */
    fun cancel() {
        clearProbeTracking()
        val jobsToAwait: List<Job>
        val cleanupJob: Job
        synchronized(downloadLock) {
            activeDownloadJobs.removeAll { it.isCompleted }
            jobsToAwait = activeDownloadJobs.toList()
            _state.value = ApkDownloadState.Idle
            var jobRef: Job? = null
            cleanupJob =
                scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
                    try {
                        withContext(NonCancellable) {
                            jobsToAwait.forEach { it.cancelAndJoin() }
                        }
                        ensureActive()
                        updatesDir(create = false)
                            .listFiles { f -> f.name.endsWith(".part") }
                            ?.forEach {
                                ensureActive()
                                it.delete()
                            }
                    } finally {
                        synchronized(downloadLock) {
                            activeDownloadJobs.remove(jobRef)
                            if (downloadJob === jobRef) {
                                downloadJob = null
                            }
                        }
                    }
                }
            jobRef = cleanupJob
            downloadJob = cleanupJob
            activeDownloadJobs.add(cleanupJob)
        }
        jobsToAwait.forEach { it.cancel() }
        cleanupJob.start()
    }

    /** 清理非当前版本的历史缓存文件。 */
    private fun cleanupOldFiles(keepName: String) {
        val cached = cachedApkRef
        if (cached != null && cached.file.name != keepName) {
            cachedApkRef = null
        }
        updatesDir(create = false).listFiles()?.forEach { f ->
            if (f.name != keepName) {
                runIgnoringExceptions { f.delete() }
            }
        }
    }

    private fun requireTrustedDownloadUrl(url: String?): URL =
        try {
            UpdateUrlValidator.requireValidDownloadUrl(url)
        } catch (e: IOException) {
            throw ApkUpdateException(
                ApkUpdateError.UntrustedUrl,
                e.message ?: "Untrusted update download URL rejected",
                e,
            )
        }

    private suspend fun resolveExpectedSha256(
        info: ReleaseInfo,
        apkUrl: String,
    ): String {
        parseSha256Digest(info.apkSha256)?.let { return it }
        val checksumUrl =
            info.apkChecksumUrl?.takeIf { it.isNotBlank() }
                ?: throw ApkUpdateException(ApkUpdateError.ChecksumMissing, "Missing APK SHA-256 checksum")
        val checksumText = downloadTextWithRedirects(checksumUrl, MAX_CHECKSUM_BYTES)
        val expectedFileName =
            runCatching {
                URL(apkUrl).path.substringAfterLast('/').takeIf { it.isNotBlank() }
            }.getOrNull()
        return parseSha256ChecksumFile(checksumText, expectedFileName)
            ?: throw ApkUpdateException(ApkUpdateError.ChecksumMissing, "Invalid APK SHA-256 checksum file")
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

    private suspend fun openValidatedConnectionWithRedirects(
        urlString: String,
        accept: String,
    ): HttpURLConnection {
        var currentUrl = urlString
        var redirects = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val validatedUrl = requireTrustedDownloadUrl(currentUrl)
            val connection =
                connectionFactory(validatedUrl).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "easytier-android")
                    setRequestProperty("Accept", accept)
                }
            val code =
                try {
                    withCancellationDisconnect(connection) {
                        connection.responseCode
                    }
                } catch (e: Exception) {
                    runIgnoringExceptions { connection.disconnect() }
                    throw e
                }
            if (code in REDIRECT_CODES) {
                val location = connection.getHeaderField("Location")
                runIgnoringExceptions { connection.disconnect() }
                if (location.isNullOrBlank()) {
                    throw ApkUpdateException(ApkUpdateError.HttpError(code), "HTTP $code without Location")
                }
                if (++redirects > MAX_REDIRECTS) {
                    throw ApkUpdateException(ApkUpdateError.TooManyRedirects, "Too many redirects")
                }
                val resolvedUrl =
                    try {
                        URL(validatedUrl, location).toString()
                    } catch (e: IOException) {
                        throw ApkUpdateException(ApkUpdateError.UntrustedUrl, "Invalid redirect URL", e)
                    }
                requireTrustedDownloadUrl(resolvedUrl)
                currentUrl = resolvedUrl
                continue
            }
            if (code !in 200..299) {
                runIgnoringExceptions { connection.disconnect() }
                throw ApkUpdateException(ApkUpdateError.HttpError(code), "HTTP $code")
            }
            return connection
        }
    }

    private suspend fun downloadTextWithRedirects(
        urlString: String,
        maxBytes: Int,
    ): String {
        val conn = openValidatedConnectionWithRedirects(urlString, accept = "text/plain, */*")
        try {
            return withCancellationDisconnect(conn) {
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4 * 1024)
                var total = 0
                conn.inputStream.use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) {
                            throw ApkUpdateException(
                                ApkUpdateError.ChecksumMissing,
                                "Checksum file exceeds $maxBytes bytes",
                            )
                        }
                        out.write(buf, 0, read)
                    }
                }
                currentCoroutineContext().ensureActive()
                out.toString(Charsets.UTF_8.name())
            }
        } finally {
            runIgnoringExceptions { conn.disconnect() }
        }
    }

    internal suspend fun downloadWithRedirects(
        urlString: String,
        dest: File,
        fallbackTotal: Long,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): String {
        val activeConn =
            openValidatedConnectionWithRedirects(
                urlString = urlString,
                accept = "application/octet-stream",
            )
        try {
            return withCancellationDisconnect(activeConn) {
                val contentLength = activeConn.contentLengthLong
                val total = if (contentLength > 0L) contentLength else fallbackTotal

                var downloaded = 0L
                var bytesSinceClockCheck = 0L
                var lastEmitAt = monotonicMillis() - PROGRESS_THROTTLE_MS
                val buf = ByteArray(DOWNLOAD_BUFFER_SIZE)
                val digest = MessageDigest.getInstance("SHA-256")
                activeConn.inputStream.use { input ->
                    BufferedOutputStream(outputStreamFactory(dest), DOWNLOAD_BUFFER_SIZE).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buf)
                            if (read < 0) break
                            output.write(buf, 0, read)
                            digest.update(buf, 0, read)
                            downloaded += read
                            bytesSinceClockCheck += read
                            if (bytesSinceClockCheck >= PROGRESS_CLOCK_CHECK_BYTES) {
                                bytesSinceClockCheck = 0L
                                val now = monotonicMillis()
                                if (now - lastEmitAt >= PROGRESS_THROTTLE_MS) {
                                    lastEmitAt = now
                                    onProgress(downloaded, total)
                                }
                            }
                        }
                        output.flush()
                    }
                }
                currentCoroutineContext().ensureActive()
                if (downloaded <= 0L) {
                    throw ApkUpdateException(ApkUpdateError.EmptyFile, "Empty APK file")
                }
                onProgress(downloaded, total)
                digest.digest().toHexString()
            }
        } finally {
            runIgnoringExceptions { activeConn.disconnect() }
        }
    }

    companion object {
        private const val UPDATES_DIR_NAME = "updates"
        private const val MAX_REDIRECTS = 5
        private const val MAX_CHECKSUM_BYTES = 16 * 1024
        private const val PROGRESS_THROTTLE_MS = 100L
        private const val PROGRESS_CLOCK_CHECK_BYTES = 16 * 1024L
        private const val DOWNLOAD_BUFFER_SIZE = 64 * 1024
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val SAFE_VERSION_REGEX = Regex("[^A-Za-z0-9._-]")

        /** Android 8.0+ 是否已授予本应用「安装未知应用」权限。 */
        fun canInstallPackages(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.packageManager.canRequestPackageInstalls()
            } else {
                true
            }

        /** 在 IO 线程异步检查 Android 8.0+ 是否已授予本应用「安装未知应用」权限。 */
        suspend fun canInstallPackagesAsync(
            context: Context,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): Boolean =
            canInstallPackagesAsync(
                ioDispatcher = ioDispatcher,
                checkPermission = { canInstallPackages(context) },
            )

        internal suspend fun canInstallPackagesAsync(
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            checkPermission: () -> Boolean,
        ): Boolean = withContext(ioDispatcher) { checkPermission() }

        /** 跳转到系统「允许安装未知应用」授权页。 */
        @RequiresApi(Build.VERSION_CODES.O)
        fun manageInstallPermissionIntent(context: Context): Intent =
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                "package:${context.packageName}".toUri(),
            )

        private fun createInstallIntent(
            context: Context,
            file: File,
        ): Intent {
            val uri =
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
            return Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        /** 在 IO 线程校验 APK 包名与签名证书并构造安装 Intent，再切回主线程调起系统原生 APK 安装器。 */
        suspend fun installApkAsync(
            context: Context,
            file: File,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        ): Result<Unit> =
            installApkAsync(
                file = file,
                ioDispatcher = ioDispatcher,
                mainDispatcher = mainDispatcher,
                verifyApk = { target -> ApkVerifier.verifyApk(context, target) },
                prepareIntent = { target -> createInstallIntent(context, target) },
                startActivity = { intent -> context.startActivity(intent) },
            )

        internal suspend fun installApkAsync(
            file: File,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
            verifyApk: (File) -> Unit,
            prepareIntent: (File) -> Intent,
            startActivity: (Intent) -> Unit,
        ): Result<Unit> =
            try {
                val intent =
                    withContext(ioDispatcher) {
                        verifyApk(file)
                        currentCoroutineContext().ensureActive()
                        prepareIntent(file)
                    }
                withContext(mainDispatcher) {
                    startActivity(intent)
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            }
    }
}
