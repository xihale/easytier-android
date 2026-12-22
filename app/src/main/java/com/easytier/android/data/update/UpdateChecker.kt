package com.easytier.android.data.update

import com.easytier.android.BuildConfig
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 从 GitHub Releases 检查最新版本。
 *
 * - 零额外依赖：复用已有的 kotlinx-serialization + java.net.HttpURLConnection。
 * - 自动检查在应用冷启动时静默运行，失败不上报。
 * - 更新源为本仓库的 GitHub 发布页：xihale/easytier-android。
 */
class UpdateChecker(
    private val settingsRepository: com.easytier.android.data.store.SettingsRepository,
) {

    /** 应用冷启动时调用：根据频率决定是否执行一次安静检查。 */
    suspend fun maybeAutoCheck() = withContext(Dispatchers.IO) {
        val s: AppSettings = settingsRepository.settings.first()

        // 覆盖安装不会清 DataStore，升级后旧的「待查看新版本」标记还在，会一直提示有新版本。
        // 这一步不依赖自动检查频率，且必须在下面的提前 return 之前做。
        if (s.pendingUpdateVersion.isNotBlank() && !isNewerVersion(s.pendingUpdateVersion, currentVersion())) {
            settingsRepository.clearPendingUpdate()
        }

        val interval = s.updateCheckInterval
        if (interval == Interval.OFF) return@withContext

        if (interval != Interval.STARTUP) {
            val periodMs = when (interval) {
                Interval.DAILY -> TimeUnit.DAYS.toMillis(1)
                Interval.WEEKLY -> TimeUnit.DAYS.toMillis(7)
                else -> return@withContext
            }
            // 距上次检查未满周期，跳过
            if (System.currentTimeMillis() - s.lastUpdateCheckAt < periodMs) return@withContext
        }

        val result = checkNow()
        val now = System.currentTimeMillis()
        when (result) {
            is UpdateCheckResult.Newer -> settingsRepository.recordUpdateCheck(
                checkedAt = now,
                pendingUpdate = result.info,
            )
            is UpdateCheckResult.UpToDate -> settingsRepository.recordUpdateCheck(
                checkedAt = now,
                clearPending = true,
            )
            UpdateCheckResult.Error, UpdateCheckResult.Checking, UpdateCheckResult.Idle ->
                settingsRepository.recordUpdateCheck(checkedAt = now)
        }
    }

    /** 手动点击「检查更新」时调用。 */
    suspend fun checkNow(): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val response = fetchLatestReleaseJson()
            json.decodeFromString<GithubRelease>(response)
                .takeIf { it.tagName.isNotBlank() }
                ?.let { release ->
                    val latest = release.tagName.removePrefix("v").removePrefix("V")
                    if (isNewerVersion(latest, currentVersion())) {
                        val apkAsset = selectApkAsset(release.assets)
                        UpdateCheckResult.Newer(
                            ReleaseInfo(
                                version = latest,
                                url = release.htmlUrl,
                                notes = release.body,
                                apkUrl = apkAsset?.browserDownloadUrl,
                                apkSize = apkAsset?.size ?: 0L,
                            ),
                        )
                    } else {
                        UpdateCheckResult.UpToDate
                    }
                } ?: UpdateCheckResult.Error
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 网络/解析/安全类异常一律降级为检查失败：
            // captive portal 返回的 HTML、GitHub 返回的畸形 JSON、SecurityException 等
            // 都不能让冷启动或手动检查崩溃。
            UpdateCheckResult.Error
        }
    }

    /** 当前安装包的版本号，去掉可能的 v 前缀（正式包是干净 semver，本地构建带 describe 尾巴）。 */
    private fun currentVersion(): String =
        BuildConfig.VERSION_NAME.removePrefix("v").removePrefix("V")

    private suspend fun fetchLatestReleaseJson(): String = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = URL("https://api.github.com/repos/$REPO/releases/latest")
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "easytier-android")
            // 非 2xx 时 errorStream 里的内容不是 release JSON，读 inputStream 只会再抛
            if (conn.responseCode !in 200..299) {
                runCatching { conn.errorStream?.close() }
                throw IOException("HTTP ${conn.responseCode}")
            }
            conn.inputStream.use { readUtf8Limited(it, MAX_RESPONSE_BYTES) }
        } finally {
            conn?.disconnect()
        }
    }

    private fun readUtf8Limited(input: InputStream, maxBytes: Int): String {
        val buffer = ByteArray(8 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("Response exceeds $maxBytes bytes")
            }
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** 自动检查频率选项键值。 */
    object Interval {
        const val OFF = "off"
        const val STARTUP = "startup"
        const val DAILY = "daily"
        const val WEEKLY = "weekly"
    }

    private companion object {
        const val REPO = "xihale/easytier-android"
        const val MAX_RESPONSE_BYTES = 256 * 1024
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}

/**
 * 比较两个 "x.y.z" 版本号，逐段比数字；任一侧某段取不出数字时视为不大于。
 *
 * 本地构建的 versionName 可能是 git describe 产物（如 "0.1.5-3-gcdf5651"），
 * 每段只取前导数字，所以它等价于 "0.1.5"——这类构建不会被判成比同 tag 的正式版更新。
 */
internal fun isNewerVersion(latest: String, current: String): Boolean {
    if (latest == current) return false
    val l = latest.split(".")
    val c = current.split(".")
    val n = maxOf(l.size, c.size)
    for (i in 0 until n) {
        val lv = l.getOrElse(i) { "0" }.takeWhile { it.isDigit() }.toIntOrNull()
            ?: return false
        val cv = c.getOrElse(i) { "0" }.takeWhile { it.isDigit() }.toIntOrNull()
            ?: return false
        if (lv != cv) return lv > cv
    }
    return false
}

/** 从 GitHub Release 资产中挑选最匹配的 APK（优先 arm64-v8a，否则回退首个 .apk）。 */
internal fun selectApkAsset(assets: List<GithubAsset>): GithubAsset? {
    val apks = assets.filter {
        it.name.endsWith(".apk", ignoreCase = true) && it.browserDownloadUrl.isNotBlank()
    }
    if (apks.isEmpty()) return null
    return apks.firstOrNull { it.name.contains("arm64-v8a", ignoreCase = true) }
        ?: apks.first()
}

/** GitHub Release 中的单个附件。 */
@Serializable
internal data class GithubAsset(
    val name: String,
    @SerialName("browser_download_url") val browserDownloadUrl: String,
    val size: Long = 0L,
)

/** 本仓库发布的某个 GitHub Release 条目（仅需的字段）。 */
@Serializable
private data class GithubRelease(
    @SerialName("tag_name") val tagName: String,
    @SerialName("html_url") val htmlUrl: String,
    val body: String? = null,
    val assets: List<GithubAsset> = emptyList(),
)

/** 一次版本检查的结果。 */
data class ReleaseInfo(
    val version: String,          // 去掉 v 前缀，如 "0.2.6"
    val url: String,              // GitHub 发布页（兜底回退用）
    val notes: String?,           // 发布说明
    val apkUrl: String? = null,   // 直链 APK 资产 URL（应用内下载用）
    val apkSize: Long = 0L,       // APK 字节数（可选，用于展示与缓存校验）
)

sealed interface UpdateCheckResult {
    data object Idle : UpdateCheckResult
    data object Checking : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data class Newer(val info: ReleaseInfo) : UpdateCheckResult
    data object Error : UpdateCheckResult
}
