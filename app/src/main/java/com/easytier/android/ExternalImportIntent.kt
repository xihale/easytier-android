package com.easytier.android

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import androidx.annotation.VisibleForTesting
import androidx.core.content.IntentCompat
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.URI
import java.util.Locale

private val SUPPORTED_EXTERNAL_IMPORT_SCHEMES =
    setOf(
        ContentResolver.SCHEME_CONTENT,
        ContentResolver.SCHEME_FILE,
    )

internal fun isSupportedExternalImportScheme(uri: Uri): Boolean = uri.scheme?.lowercase(Locale.ROOT) in SUPPORTED_EXTERNAL_IMPORT_SCHEMES

internal sealed interface ExternalImportPayload {
    data class UriPayload(
        val uri: Uri,
    ) : ExternalImportPayload

    data class TextPayload(
        val text: String,
    ) : ExternalImportPayload

    data class UrlPayload(
        val url: String,
    ) : ExternalImportPayload
}

internal enum class ExternalImportRejectionReason {
    BlockedUri,
    UnsupportedScheme,
}

internal sealed interface ExternalImportResult {
    data object Ignored : ExternalImportResult

    data class Accepted(
        val payload: ExternalImportPayload,
    ) : ExternalImportResult

    data class Rejected(
        val reason: ExternalImportRejectionReason,
    ) : ExternalImportResult
}

/**
 * 校验外部导入 URI 的安全性，阻止读取应用私有目录、`/proc/self`（或 `/proc/<pid>`）
 * 以及当前应用自身注册的 `FileProvider` / `ContentProvider`。
 */
internal fun isSafeExternalImportUri(
    context: Context,
    uri: Uri,
): Boolean {
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
    return when (scheme) {
        ContentResolver.SCHEME_CONTENT -> isSafeContentImportUri(context, uri)
        ContentResolver.SCHEME_FILE -> isSafeFileImportUri(context, uri)
        else -> false
    }
}

private fun isSafeContentImportUri(
    context: Context,
    uri: Uri,
): Boolean {
    val rawAuthority = uri.authority?.takeIf { it.isNotBlank() } ?: return false
    // 兼容 Android 多用户 authority 语法（如 `0@com.example.fileprovider`），
    // 与 ContentProvider.getAuthorityWithoutUserId 保持一致，剥离最后一个 `@` 前的用户前缀。
    val normalizedAuthority = rawAuthority.substringAfterLast('@').lowercase(Locale.ROOT)
    if (normalizedAuthority.isBlank()) return false

    val packageName = context.packageName
    val selfFileProviderAuthority = "$packageName.fileprovider".lowercase(Locale.ROOT)
    if (normalizedAuthority == selfFileProviderAuthority) return false

    if (isAuthorityOwnedByCurrentPackage(context, packageName, normalizedAuthority)) {
        return false
    }
    return true
}

private class CachedDeclaredAuthorities(
    val contextRef: WeakReference<Context>,
    val packageName: String,
    val authorities: Set<String>,
)

private class CachedBlockedFileRoots(
    val contextRef: WeakReference<Context>,
    val pid: Int,
    val roots: List<File>,
)

private val externalImportCacheLock = Any()

@Volatile
private var cachedDeclaredAuthorities: CachedDeclaredAuthorities? = null

@Volatile
private var cachedBlockedFileRoots: CachedBlockedFileRoots? = null

@VisibleForTesting
internal var onPackageInfoLookupForTest: (() -> Unit)? = null

@VisibleForTesting
internal var packageInfoProviderForTest: ((PackageManager, String) -> PackageInfo?)? = null

@VisibleForTesting
internal var onResolveContentProviderFallbackForTest: (() -> Unit)? = null

@VisibleForTesting
internal var onCollectBlockedFileRootsForTest: (() -> Unit)? = null

@VisibleForTesting
internal fun resetExternalImportCachesForTest() {
    synchronized(externalImportCacheLock) {
        cachedDeclaredAuthorities = null
        cachedBlockedFileRoots = null
    }
}

internal fun isCandidateExternalImportIntent(intent: Intent?): Boolean {
    if (intent == null) return false
    if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return false
    return intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_SEND
}

private fun isAuthorityOwnedByCurrentPackage(
    context: Context,
    packageName: String,
    normalizedAuthority: String,
): Boolean {
    val cacheContext = context.applicationContext ?: context
    val declaredAuthorities = getDeclaredAuthorities(cacheContext, context, packageName)
    if (declaredAuthorities != null) {
        return normalizedAuthority in declaredAuthorities
    }

    val pm = cacheContext.packageManager ?: context.packageManager ?: return false
    onResolveContentProviderFallbackForTest?.invoke()
    val resolvedProvider =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveContentProvider(normalizedAuthority, PackageManager.ComponentInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.resolveContentProvider(normalizedAuthority, 0)
            }
        }.getOrNull()
    return resolvedProvider?.packageName?.equals(packageName, ignoreCase = true) == true
}

private fun getDeclaredAuthorities(
    cacheContext: Context,
    fallbackContext: Context,
    packageName: String,
): Set<String>? {
    val existing = cachedDeclaredAuthorities
    if (existing != null && existing.packageName == packageName && existing.contextRef.get() === cacheContext) {
        return existing.authorities
    }
    return synchronized(externalImportCacheLock) {
        val current = cachedDeclaredAuthorities
        if (current != null && current.packageName == packageName && current.contextRef.get() === cacheContext) {
            current.authorities
        } else {
            val pm = cacheContext.packageManager ?: fallbackContext.packageManager ?: return null
            val computed = loadDeclaredAuthorities(pm, packageName) ?: return null
            cachedDeclaredAuthorities =
                CachedDeclaredAuthorities(
                    contextRef = WeakReference(cacheContext),
                    packageName = packageName,
                    authorities = computed,
                )
            computed
        }
    }
}

private fun loadDeclaredAuthorities(
    pm: PackageManager,
    packageName: String,
): Set<String>? {
    onPackageInfoLookupForTest?.invoke()
    val packageInfo =
        packageInfoProviderForTest?.invoke(pm, packageName)
            ?: if (packageInfoProviderForTest != null) {
                null
            } else {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageInfo(
                            packageName,
                            PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()),
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(packageName, PackageManager.GET_PROVIDERS)
                    }
                }.getOrNull()
            }
            ?: return null
    val declaredProviders = packageInfo.providers ?: return emptySet()
    val result = HashSet<String>(declaredProviders.size)
    for (provider in declaredProviders) {
        val authorities = provider.authority ?: continue
        for (entry in authorities.split(';')) {
            val candidate = entry.trim().substringAfterLast('@').lowercase(Locale.ROOT)
            if (candidate.isNotEmpty()) {
                result.add(candidate)
            }
        }
    }
    return result
}

private fun isSafeFileImportUri(
    context: Context,
    uri: Uri,
): Boolean {
    val rawPath = uri.path
    if (rawPath.isNullOrBlank()) return false
    if (!rawPath.startsWith(File.separatorChar)) return false
    if (rawPath.indexOf('\u0000') >= 0) return false

    val lexicalTarget = normalizeLexicalPath(rawPath)
    val canonicalTarget =
        try {
            File(rawPath).canonicalFile
        } catch (_: IOException) {
            return false
        } catch (_: SecurityException) {
            return false
        }

    val blockedRoots = getBlockedFileRoots(context)
    return blockedRoots.none { root ->
        isPathInsideOrEqual(lexicalTarget, root) || isPathInsideOrEqual(canonicalTarget, root)
    }
}

private fun normalizeLexicalPath(rawPath: String): File {
    val segments = ArrayDeque<String>()
    for (segment in rawPath.split(File.separatorChar)) {
        when (segment) {
            "", "." -> {}

            ".." -> {
                if (segments.isNotEmpty()) segments.removeLast()
            }

            else -> {
                segments.addLast(segment)
            }
        }
    }
    return if (segments.isEmpty()) {
        File(File.separator)
    } else {
        File(File.separator + segments.joinToString(File.separator))
    }
}

private fun getBlockedFileRoots(context: Context): List<File> {
    val cacheContext = context.applicationContext ?: context
    val pid = Process.myPid()
    val existing = cachedBlockedFileRoots
    if (existing != null && existing.pid == pid && existing.contextRef.get() === cacheContext) {
        return existing.roots
    }
    return synchronized(externalImportCacheLock) {
        val current = cachedBlockedFileRoots
        if (current != null && current.pid == pid && current.contextRef.get() === cacheContext) {
            current.roots
        } else {
            val computed = collectBlockedFileRoots(cacheContext, pid)
            cachedBlockedFileRoots =
                CachedBlockedFileRoots(
                    contextRef = WeakReference(cacheContext),
                    pid = pid,
                    roots = computed,
                )
            computed
        }
    }
}

private fun collectBlockedFileRoots(
    context: Context,
    pid: Int = Process.myPid(),
): List<File> {
    onCollectBlockedFileRootsForTest?.invoke()
    val candidates = LinkedHashSet<File>()

    fun addDir(dir: File?) {
        if (dir == null) return
        candidates += dir.absoluteFile
        runCatching { dir.canonicalFile }.getOrNull()?.let { canonical ->
            candidates += canonical
        }
    }

    runCatching { context.dataDir }.getOrNull()?.let(::addDir)
    runCatching { context.filesDir }.getOrNull()?.let(::addDir)
    runCatching { context.cacheDir }.getOrNull()?.let(::addDir)
    runCatching { context.codeCacheDir }.getOrNull()?.let(::addDir)
    runCatching { context.noBackupFilesDir }.getOrNull()?.let(::addDir)
    runCatching { context.getDatabasePath("x")?.parentFile }.getOrNull()?.let(::addDir)
    runCatching {
        context.applicationInfo
            ?.dataDir
            ?.takeIf(String::isNotBlank)
            ?.let(::File)
    }.getOrNull()
        ?.let(::addDir)
    runCatching {
        context.applicationInfo
            ?.deviceProtectedDataDir
            ?.takeIf(String::isNotBlank)
            ?.let(::File)
    }.getOrNull()
        ?.let(::addDir)

    addDir(File("/proc/self"))
    addDir(File("/proc/thread-self"))
    if (pid > 0) {
        addDir(File("/proc/$pid"))
    }
    return candidates.toList()
}

private fun isPathInsideOrEqual(
    target: File,
    root: File,
): Boolean {
    val targetPath = target.path
    val rootPath = root.path.trimEnd(File.separatorChar)
    if (rootPath.isEmpty()) return false
    return targetPath == rootPath || targetPath.startsWith("$rootPath${File.separatorChar}")
}

private fun classifyExternalImportUri(
    context: Context,
    uri: Uri,
): ExternalImportResult =
    when {
        !isSupportedExternalImportScheme(uri) -> {
            ExternalImportResult.Rejected(ExternalImportRejectionReason.UnsupportedScheme)
        }

        !isSafeExternalImportUri(context, uri) -> {
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri)
        }

        else -> {
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(uri))
        }
    }

private fun extractSingleLineHttpUrl(rawText: String): String? {
    val trimmed = rawText.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.any { it.isWhitespace() }) return null
    val isHttpScheme =
        trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
    if (!isHttpScheme) return null
    val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val scheme = parsed.scheme ?: return null
    if (!scheme.equals("https", ignoreCase = true) && !scheme.equals("http", ignoreCase = true)) {
        return null
    }
    if (parsed.host.isNullOrBlank()) return null
    return trimmed
}

private fun classifyExternalImportText(rawText: String): ExternalImportResult.Accepted {
    val url = extractSingleLineHttpUrl(rawText)
    return if (url != null) {
        ExternalImportResult.Accepted(ExternalImportPayload.UrlPayload(url))
    } else {
        ExternalImportResult.Accepted(ExternalImportPayload.TextPayload(rawText))
    }
}

/**
 * 从外部 `ACTION_VIEW` / `ACTION_SEND` Intent 中提取安全且可导入的载荷（`content://` / `file://` URI、单行 HTTP(S) URL 或纯文本）。
 *
 * - 忽略从最近任务历史恢复的 Intent（[Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY]），避免重复导入。
 * - `ACTION_SEND` 优先读取 [Intent.EXTRA_STREAM] 与 [Intent.getClipData] 中受支持且安全的 URI，
 *   均缺失时回退到非空白的 [Intent.EXTRA_TEXT] 或 [Intent.getClipData] 文本项。
 * - 拒绝指向应用私有目录、`/proc/self`（或 `/proc/<pid>`）、应用自身 `FileProvider` 以及不受支持协议的 URI，
 *   并返回带原因的 [ExternalImportResult.Rejected]。
 */
internal fun extractExternalImportPayload(
    context: Context,
    intent: Intent?,
): ExternalImportResult {
    if (intent == null) return ExternalImportResult.Ignored
    if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
        return ExternalImportResult.Ignored
    }
    return when (intent.action) {
        Intent.ACTION_VIEW -> {
            val uri = intent.data ?: return ExternalImportResult.Ignored
            classifyExternalImportUri(context, uri)
        }

        Intent.ACTION_SEND -> {
            val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            if (streamUri != null) {
                return classifyExternalImportUri(context, streamUri)
            }
            val clipData = intent.clipData
            val clipUris =
                clipData
                    ?.let { data ->
                        (0 until data.itemCount)
                            .asSequence()
                            .mapNotNull { index -> data.getItemAt(index)?.uri }
                            .toList()
                    }.orEmpty()
            if (clipUris.isNotEmpty()) {
                val safeClipUri = clipUris.firstOrNull { isSafeExternalImportUri(context, it) }
                if (safeClipUri != null) {
                    return ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(safeClipUri))
                }
                val reason =
                    if (clipUris.any { isSupportedExternalImportScheme(it) }) {
                        ExternalImportRejectionReason.BlockedUri
                    } else {
                        ExternalImportRejectionReason.UnsupportedScheme
                    }
                return ExternalImportResult.Rejected(reason)
            }
            val extraText =
                intent
                    .getCharSequenceExtra(Intent.EXTRA_TEXT)
                    ?.toString()
                    ?.takeIf { it.isNotBlank() }
            if (extraText != null) {
                return classifyExternalImportText(extraText)
            }
            val clipText =
                clipData?.let { data ->
                    (0 until data.itemCount)
                        .asSequence()
                        .mapNotNull { index -> data.getItemAt(index)?.text?.toString() }
                        .firstOrNull { it.isNotBlank() }
                }
            if (clipText != null) {
                classifyExternalImportText(clipText)
            } else {
                ExternalImportResult.Ignored
            }
        }

        else -> {
            ExternalImportResult.Ignored
        }
    }
}

/**
 * 清除已消费的外部导入 Intent 载荷，防止同一 Intent 实例被重复解析。
 */
internal fun clearConsumedExternalImportIntent(intent: Intent?) {
    if (intent == null) return
    intent.action = null
    intent.data = null
    intent.clipData = null
    intent.removeExtra(Intent.EXTRA_STREAM)
    intent.removeExtra(Intent.EXTRA_TEXT)
}
