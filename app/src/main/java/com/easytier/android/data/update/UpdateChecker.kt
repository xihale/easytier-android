package com.easytier.android.data.update

import com.easytier.android.BuildConfig
import com.easytier.android.data.network.readUtf8Limited
import com.easytier.android.data.network.withCancellationDisconnect
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.UpdateCheckSettingsStore
import com.easytier.android.util.runIgnoringExceptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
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
class UpdateChecker internal constructor(
    private val settingsRepository: UpdateCheckSettingsStore?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val currentVersionProvider: () -> String = {
        BuildConfig.VERSION_NAME.removePrefix("v").removePrefix("V")
    },
) {
    constructor(
        settingsRepository: com.easytier.android.data.store.SettingsRepository,
    ) : this(
        settingsRepository = settingsRepository,
        ioDispatcher = Dispatchers.IO,
        connectionFactory = { it.openConnection() as HttpURLConnection },
    )

    /** 应用冷启动时调用：根据频率决定是否执行一次安静检查。 */
    suspend fun maybeAutoCheck() =
        withContext(ioDispatcher) {
            val repo = requireNotNull(settingsRepository) { "SettingsRepository is required for maybeAutoCheck" }
            val s: AppSettings = repo.settings.first()

            // 覆盖安装不会清 DataStore，升级后旧的「待查看新版本」标记还在，会一直提示有新版本。
            // 这一步不依赖自动检查频率，且必须在下面的提前 return 之前做。
            if (s.pendingUpdateVersion.isNotBlank() && !isNewerVersion(s.pendingUpdateVersion, currentVersion())) {
                repo.clearPendingUpdate()
            }

            val interval = s.updateCheckInterval
            if (interval == Interval.OFF) return@withContext

            if (interval != Interval.STARTUP) {
                val periodMs =
                    when (interval) {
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
                is UpdateCheckResult.Newer -> {
                    repo.recordUpdateCheck(
                        checkedAt = now,
                        pendingUpdate = result.info,
                    )
                }

                is UpdateCheckResult.UpToDate -> {
                    repo.recordUpdateCheck(
                        checkedAt = now,
                        clearPending = true,
                    )
                }

                UpdateCheckResult.Error, UpdateCheckResult.Checking, UpdateCheckResult.Idle -> {
                    repo.recordUpdateCheck(checkedAt = now)
                }
            }
        }

    /** 手动点击「检查更新」时调用。 */
    suspend fun checkNow(): UpdateCheckResult =
        withContext(ioDispatcher) {
            try {
                val cachedSettings = readSettingsOrNull()
                val current = currentVersion()
                val cachedEtag = cachedSettings?.updateCheckEtag?.trim()?.takeIf { it.isNotEmpty() }
                val hasUsableCache =
                    cachedSettings != null && resolveCachedResult(cachedSettings, current) != null
                val ifNoneMatch = if (hasUsableCache) cachedEtag else null

                when (val fetched = fetchLatestRelease(ifNoneMatch = ifNoneMatch)) {
                    is FetchReleaseResult.Ok -> {
                        handleOkResponse(
                            response = fetched,
                            currentVersion = current,
                            previousSettings = cachedSettings,
                        )
                    }

                    FetchReleaseResult.NotModified -> {
                        val latestSettings = readSettingsOrNull() ?: cachedSettings
                        val resolved =
                            latestSettings?.let { resolveCachedResult(it, currentVersion()) }
                        if (resolved != null) {
                            resolved
                        } else if (ifNoneMatch != null) {
                            // 缓存元数据缺失/失效（如并发清空了 pending 字段），清除旧 ETag 并回退一次无条件 GET。
                            clearEtagCacheBestEffort()
                            when (val fallback = fetchLatestRelease(ifNoneMatch = null)) {
                                is FetchReleaseResult.Ok -> {
                                    handleOkResponse(
                                        response = fallback,
                                        currentVersion = currentVersion(),
                                        previousSettings = null,
                                    )
                                }

                                FetchReleaseResult.NotModified -> {
                                    UpdateCheckResult.Error
                                }
                            }
                        } else {
                            UpdateCheckResult.Error
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                // 网络/解析/安全类异常一律降级为检查失败：
                // captive portal 返回的 HTML、GitHub 返回的畸形 JSON、SecurityException 等
                // 都不能让冷启动或手动检查崩溃。
                UpdateCheckResult.Error
            }
        }

    private suspend fun readSettingsOrNull(): AppSettings? {
        val repo = settingsRepository ?: return null
        return try {
            repo.settings.first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun handleOkResponse(
        response: FetchReleaseResult.Ok,
        currentVersion: String,
        previousSettings: AppSettings?,
    ): UpdateCheckResult {
        val parsed = parseReleaseResponseWithVersion(response.body, currentVersion)
        val releaseVersion = parsed.releaseVersion
        if (
            releaseVersion != null &&
            (parsed.result is UpdateCheckResult.UpToDate || parsed.result is UpdateCheckResult.Newer)
        ) {
            val etag = response.etag
            if (etag != null) {
                saveEtagCacheBestEffort(etag = etag, cachedVersion = releaseVersion)
            } else if (
                previousSettings != null &&
                (previousSettings.updateCheckEtag.isNotBlank() || previousSettings.updateCheckCachedVersion.isNotBlank())
            ) {
                clearEtagCacheBestEffort()
            }
        }
        return parsed.result
    }

    private suspend fun saveEtagCacheBestEffort(
        etag: String,
        cachedVersion: String,
    ) {
        val repo = settingsRepository ?: return
        runIgnoringExceptions {
            repo.saveUpdateCheckEtagCache(etag = etag, cachedVersion = cachedVersion)
        }
    }

    private suspend fun clearEtagCacheBestEffort() {
        val repo = settingsRepository ?: return
        runIgnoringExceptions {
            repo.clearUpdateCheckEtagCache()
        }
    }

    /** 当前安装包的版本号，去掉可能的 v 前缀（正式包是干净 semver，本地构建带 describe 尾巴）。 */
    private fun currentVersion(): String = currentVersionProvider()

    private suspend fun fetchLatestRelease(ifNoneMatch: String?): FetchReleaseResult =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val connection =
                connectionFactory(URL("https://api.github.com/repos/$REPO/releases/latest"))
            try {
                withCancellationDisconnect(connection) {
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 15_000
                    connection.setRequestProperty("Accept", "application/vnd.github+json")
                    connection.setRequestProperty("User-Agent", "easytier-android")
                    if (!ifNoneMatch.isNullOrBlank()) {
                        connection.setRequestProperty("If-None-Match", ifNoneMatch)
                    }
                    // 非 2xx 且非 304 时 errorStream 里的内容不是 release JSON，读 inputStream 只会再抛
                    val responseCode = connection.responseCode
                    currentCoroutineContext().ensureActive()
                    if (responseCode == HttpURLConnection.HTTP_NOT_MODIFIED) {
                        return@withCancellationDisconnect FetchReleaseResult.NotModified
                    }
                    if (responseCode !in 200..299) {
                        runIgnoringExceptions { connection.errorStream?.close() }
                        throw IOException("HTTP $responseCode")
                    }
                    val etag = connection.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                    val body = connection.inputStream.use { readUtf8Limited(it, MAX_RESPONSE_BYTES) }
                    FetchReleaseResult.Ok(body = body, etag = etag)
                }
            } finally {
                runIgnoringExceptions { connection.disconnect() }
            }
        }

    private sealed interface FetchReleaseResult {
        data class Ok(
            val body: String,
            val etag: String?,
        ) : FetchReleaseResult

        data object NotModified : FetchReleaseResult
    }

    /** 自动检查频率选项键值。 */
    object Interval {
        const val OFF = "off"
        const val STARTUP = "startup"
        const val DAILY = "daily"
        const val WEEKLY = "weekly"
    }

    internal companion object {
        const val REPO = "xihale/easytier-android"
        const val MAX_RESPONSE_BYTES = 256 * 1024
        val json =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
            }
    }
}

/**
 * 比较两个 "x.y.z" 版本号，逐段比数字；任一侧某段取不出数字时视为不大于。
 *
 * 本地构建的 versionName 可能是 git describe 产物（如 "0.1.5-3-gcdf5651"），
 * 每段只取前导数字，所以它等价于 "0.1.5"——这类构建不会被判成比同 tag 的正式版更新。
 */
internal fun isNewerVersion(
    latest: String,
    current: String,
): Boolean {
    if (latest == current) return false
    val l = latest.split(".")
    val c = current.split(".")
    val n = maxOf(l.size, c.size)
    for (i in 0 until n) {
        val lv =
            l.getOrElse(i) { "0" }.takeWhile { it.isDigit() }.toIntOrNull()
                ?: return false
        val cv =
            c.getOrElse(i) { "0" }.takeWhile { it.isDigit() }.toIntOrNull()
                ?: return false
        if (lv != cv) return lv > cv
    }
    return false
}

internal data class ParsedReleaseResponse(
    val result: UpdateCheckResult,
    val releaseVersion: String? = null,
)

/** 根据持久化缓存与当前版本号解析 HTTP 304 复用结果；元数据缺失或无效时返回 null。 */
internal fun resolveCachedResult(
    settings: AppSettings,
    currentVersion: String,
): UpdateCheckResult? {
    val cachedVersion =
        settings.updateCheckCachedVersion
            .trim()
            .removePrefix("v")
            .removePrefix("V")
    if (cachedVersion.isEmpty()) return null
    if (!isNewerVersion(cachedVersion, currentVersion)) {
        return UpdateCheckResult.UpToDate
    }
    val pendingVersion =
        settings.pendingUpdateVersion
            .trim()
            .removePrefix("v")
            .removePrefix("V")
    if (pendingVersion != cachedVersion) return null
    val releaseUrl = settings.pendingUpdateUrl.trim()
    if (!UpdateUrlValidator.isValidReleasePageUrl(releaseUrl)) return null
    val apkUrl = settings.pendingUpdateApkUrl.trim().takeIf { it.isNotEmpty() }
    if (apkUrl != null && !UpdateUrlValidator.isValidDownloadUrl(apkUrl)) return null
    val apkChecksumUrl = settings.pendingUpdateApkChecksumUrl.trim().takeIf { it.isNotEmpty() }
    if (apkChecksumUrl != null && !UpdateUrlValidator.isValidDownloadUrl(apkChecksumUrl)) return null
    return UpdateCheckResult.Newer(
        ReleaseInfo(
            version = pendingVersion,
            url = releaseUrl,
            notes = settings.pendingUpdateNotes.ifBlank { null },
            apkUrl = apkUrl,
            apkSize = settings.pendingUpdateApkSize.coerceAtLeast(0L),
            apkSha256 = parseSha256Digest(settings.pendingUpdateApkSha256),
            apkChecksumUrl = apkChecksumUrl,
        ),
    )
}

/** 解析 GitHub Release JSON 并校验 release.htmlUrl 与附件 URL 白名单。 */
internal fun parseReleaseResponse(
    response: String,
    currentVersion: String,
): UpdateCheckResult = parseReleaseResponseWithVersion(response, currentVersion).result

internal fun parseReleaseResponseWithVersion(
    response: String,
    currentVersion: String,
): ParsedReleaseResponse {
    val release =
        UpdateChecker.json
            .decodeFromString<GithubRelease>(response)
            .takeIf { it.tagName.isNotBlank() }
            ?: return ParsedReleaseResponse(UpdateCheckResult.Error)
    if (!UpdateUrlValidator.isValidReleasePageUrl(release.htmlUrl)) {
        return ParsedReleaseResponse(UpdateCheckResult.Error)
    }
    val latest = release.tagName.removePrefix("v").removePrefix("V")
    if (!isNewerVersion(latest, currentVersion)) {
        return ParsedReleaseResponse(
            result = UpdateCheckResult.UpToDate,
            releaseVersion = latest,
        )
    }
    val apkAsset = selectApkAsset(release.assets)
    val checksumAsset = apkAsset?.let { selectChecksumAsset(release.assets, it) }
    return ParsedReleaseResponse(
        result =
            UpdateCheckResult.Newer(
                ReleaseInfo(
                    version = latest,
                    url = release.htmlUrl,
                    notes = release.body,
                    apkUrl = apkAsset?.browserDownloadUrl,
                    apkSize = apkAsset?.size ?: 0L,
                    apkSha256 = parseSha256Digest(apkAsset?.digest),
                    apkChecksumUrl = checksumAsset?.browserDownloadUrl,
                ),
            ),
        releaseVersion = latest,
    )
}

/** 从 GitHub Release 资产中挑选最匹配的 APK（优先 arm64-v8a，否则回退首个 .apk；仅允许白名单 HTTPS 源）。 */
internal fun selectApkAsset(assets: List<GithubAsset>): GithubAsset? {
    val apks =
        assets.filter {
            it.name.endsWith(".apk", ignoreCase = true) &&
                UpdateUrlValidator.isValidDownloadUrl(it.browserDownloadUrl)
        }
    if (apks.isEmpty()) return null
    return apks.firstOrNull { it.name.contains("arm64-v8a", ignoreCase = true) }
        ?: apks.first()
}

/** 从 GitHub Release 资产中挑选对应的 SHA-256 校验和文件（优先 `<apk>.sha256`，否则回退 `SHA256SUMS`）。 */
internal fun selectChecksumAsset(
    assets: List<GithubAsset>,
    apkAsset: GithubAsset,
): GithubAsset? {
    val valid = assets.filter { UpdateUrlValidator.isValidDownloadUrl(it.browserDownloadUrl) }
    val exactName = "${apkAsset.name}.sha256"
    return valid.firstOrNull { it.name.equals(exactName, ignoreCase = true) }
        ?: valid.firstOrNull {
            it.name.equals("SHA256SUMS", ignoreCase = true) ||
                it.name.equals("SHA256SUMS.txt", ignoreCase = true) ||
                it.name.equals("checksums.sha256", ignoreCase = true)
        }
}

/** GitHub Release 中的单个附件。 */
@Serializable
internal data class GithubAsset
    @JvmOverloads
    constructor(
        val name: String,
        @SerialName("browser_download_url") val browserDownloadUrl: String,
        val size: Long = 0L,
        val digest: String? = null,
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
data class ReleaseInfo
    @JvmOverloads
    constructor(
        val version: String, // 去掉 v 前缀，如 "0.2.6"
        val url: String, // GitHub 发布页（兜底回退用）
        val notes: String?, // 发布说明
        val apkUrl: String? = null, // 直链 APK 资产 URL（应用内下载用）
        val apkSize: Long = 0L, // APK 字节数（可选，用于展示与缓存校验）
        val apkSha256: String? = null, // 期望的 APK SHA-256 十六进制摘要（优先来自 GitHub asset digest）
        val apkChecksumUrl: String? = null, // 备选 .sha256 / SHA256SUMS 资产直链
    )

sealed interface UpdateCheckResult {
    data object Idle : UpdateCheckResult

    data object Checking : UpdateCheckResult

    data object UpToDate : UpdateCheckResult

    data class Newer(
        val info: ReleaseInfo,
    ) : UpdateCheckResult

    data object Error : UpdateCheckResult
}
