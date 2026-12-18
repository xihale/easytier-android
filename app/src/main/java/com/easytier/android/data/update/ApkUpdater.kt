package com.easytier.android.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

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
            get() = if (totalBytes > 0L) {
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
        val message: String,
    ) : ApkDownloadState
}

/**
 * 应用内 APK 下载与安装管理器（零额外依赖）。
 *
 * - 挂在应用级 [com.easytier.android.AppContainer] 中：关闭弹窗或切换页面后下载继续进行。
 * - 支持复用同版本已缓存的完整 APK，避免重复消耗流量。
 * - 先写 `.part` 临时文件，完整落盘后原子重命名，并自动清理旧版本残留缓存。
 */
class ApkUpdater(
    private val appContext: Context,
    private val scope: CoroutineScope,
) {

    private val _state = MutableStateFlow<ApkDownloadState>(ApkDownloadState.Idle)
    val state: StateFlow<ApkDownloadState> = _state.asStateFlow()

    @Volatile
    private var downloadJob: Job? = null

    private fun updatesDir(): File =
        File(appContext.cacheDir, UPDATES_DIR_NAME).apply { mkdirs() }

    private fun targetApkFile(version: String): File {
        val safe = version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(updatesDir(), "easytier-v$safe.apk")
    }

    /** 检查是否已有同版本已下载好的完整 APK 缓存。 */
    fun cachedApk(version: String, expectedSize: Long = 0L): File? {
        val file = targetApkFile(version)
        if (!file.isFile || file.length() <= 0L) return null
        if (expectedSize > 0L && file.length() != expectedSize) return null
        return file
    }

    /** 开始应用内下载指定版本 APK；若正在下载同版本则忽略重复调用。 */
    fun startDownload(info: ReleaseInfo) {
        val apkUrl = info.apkUrl?.takeIf { it.isNotBlank() } ?: return
        val current = _state.value
        if (current is ApkDownloadState.Downloading && current.version == info.version) {
            return
        }

        // 已缓存完整包直接就绪，无需重复下载
        cachedApk(info.version, info.apkSize)?.let { existing ->
            _state.value = ApkDownloadState.Ready(info.version, existing)
            return
        }

        downloadJob?.cancel()
        downloadJob = scope.launch(Dispatchers.IO) {
            val target = targetApkFile(info.version)
            val part = File(target.parentFile, "${target.name}.part")
            cleanupOldFiles(keepName = target.name)
            part.delete()
            _state.value = ApkDownloadState.Downloading(
                version = info.version,
                downloadedBytes = 0L,
                totalBytes = info.apkSize,
            )

            try {
                downloadWithRedirects(
                    urlString = apkUrl,
                    dest = part,
                    fallbackTotal = info.apkSize,
                ) { downloaded, total ->
                    _state.value = ApkDownloadState.Downloading(
                        version = info.version,
                        downloadedBytes = downloaded,
                        totalBytes = total,
                    )
                }

                ensureActive()
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                    part.delete()
                }
                _state.value = ApkDownloadState.Ready(info.version, target)
            } catch (e: CancellationException) {
                part.delete()
                if ((_state.value as? ApkDownloadState.Downloading)?.version == info.version) {
                    _state.value = ApkDownloadState.Idle
                }
                throw e
            } catch (e: Exception) {
                part.delete()
                _state.value = ApkDownloadState.Failed(
                    version = info.version,
                    message = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName,
                )
            }
        }
    }

    /** 取消当前下载并清理临时文件。 */
    fun cancel() {
        downloadJob?.cancel()
        downloadJob = null
        updatesDir().listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() }
        _state.value = ApkDownloadState.Idle
    }

    /** 清理非当前版本的历史缓存文件。 */
    private fun cleanupOldFiles(keepName: String) {
        updatesDir().listFiles()?.forEach { f ->
            if (f.name != keepName) {
                runCatching { f.delete() }
            }
        }
    }

    private suspend fun downloadWithRedirects(
        urlString: String,
        dest: File,
        fallbackTotal: Long,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ) {
        var currentUrl = urlString
        var conn: HttpURLConnection? = null
        try {
            var redirects = 0
            while (true) {
                val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "easytier-android")
                    setRequestProperty("Accept", "application/octet-stream")
                }
                conn = connection
                val code = connection.responseCode
                if (code in REDIRECT_CODES) {
                    val location = connection.getHeaderField("Location")
                        ?: throw IOException("HTTP $code without Location")
                    connection.disconnect()
                    if (++redirects > MAX_REDIRECTS) {
                        throw IOException("Too many redirects")
                    }
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw IOException("HTTP $code")
                }
                break
            }

            val activeConn = conn ?: throw IOException("Connection unavailable")
            val contentLength = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                activeConn.contentLengthLong
            } else {
                activeConn.contentLength.toLong()
            }
            val total = if (contentLength > 0L) contentLength else fallbackTotal

            var downloaded = 0L
            var lastEmitAt = 0L
            val buf = ByteArray(16 * 1024)
            activeConn.inputStream.use { input ->
                FileOutputStream(dest).use { output ->
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastEmitAt >= PROGRESS_THROTTLE_MS) {
                            lastEmitAt = now
                            onProgress(downloaded, total)
                        }
                    }
                    output.flush()
                }
            }
            if (downloaded <= 0L) {
                throw IOException("Empty APK file")
            }
            onProgress(downloaded, total)
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        private const val UPDATES_DIR_NAME = "updates"
        private const val MAX_REDIRECTS = 5
        private const val PROGRESS_THROTTLE_MS = 100L
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        /** Android 8.0+ 是否已授予本应用「安装未知应用」权限。 */
        fun canInstallPackages(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.packageManager.canRequestPackageInstalls()
            } else {
                true
            }

        /** 跳转到系统「允许安装未知应用」授权页。 */
        fun manageInstallPermissionIntent(context: Context): Intent =
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            )

        /** 通过 FileProvider 调起系统原生 APK 安装器。 */
        fun installApk(context: Context, file: File): Result<Unit> = runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
