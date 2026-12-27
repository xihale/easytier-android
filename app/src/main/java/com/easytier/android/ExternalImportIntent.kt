package com.easytier.android

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import androidx.core.content.IntentCompat
import java.io.File
import java.io.IOException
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

private fun isAuthorityOwnedByCurrentPackage(
    context: Context,
    packageName: String,
    normalizedAuthority: String,
): Boolean {
    val pm = context.packageManager ?: return false
    val resolvedProvider =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveContentProvider(normalizedAuthority, PackageManager.ComponentInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.resolveContentProvider(normalizedAuthority, 0)
            }
        }.getOrNull()
    if (resolvedProvider?.packageName?.equals(packageName, ignoreCase = true) == true) {
        return true
    }

    val packageInfo =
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
    val declaredProviders = packageInfo?.providers ?: return false
    for (provider in declaredProviders) {
        val authorities = provider.authority ?: continue
        for (entry in authorities.split(';')) {
            val candidate = entry.trim().substringAfterLast('@').lowercase(Locale.ROOT)
            if (candidate.isNotEmpty() && candidate == normalizedAuthority) {
                return true
            }
        }
    }
    return false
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

    val blockedRoots = collectBlockedFileRoots(context)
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

private fun collectBlockedFileRoots(context: Context): List<File> {
    val candidates = mutableListOf<File>()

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
    val pid = Process.myPid()
    if (pid > 0) {
        addDir(File("/proc/$pid"))
    }
    return candidates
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

/**
 * 从外部 `ACTION_VIEW` / `ACTION_SEND` Intent 中提取安全且可导入的载荷（`content://` / `file://` URI 或纯文本）。
 *
 * - 忽略从最近任务历史恢复的 Intent（[Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY]），避免重复导入。
 * - `ACTION_SEND` 优先读取 [Intent.EXTRA_STREAM] 与 [Intent.getClipData] 中受支持且安全的 URI，
 *   均缺失时回退到非空白的 [Intent.EXTRA_TEXT] 或 [Intent.getClipData] 文本项。
 * - 拒绝指向应用私有目录、`/proc/self`（或 `/proc/<pid>`）以及应用自身 `FileProvider` 的 URI。
 */
internal fun extractExternalImportPayload(
    context: Context,
    intent: Intent?,
): ExternalImportPayload? {
    if (intent == null) return null
    if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
    return when (intent.action) {
        Intent.ACTION_VIEW -> {
            intent.data
                ?.takeIf { isSafeExternalImportUri(context, it) }
                ?.let(ExternalImportPayload::UriPayload)
        }

        Intent.ACTION_SEND -> {
            val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            if (streamUri != null) {
                return streamUri
                    .takeIf { isSafeExternalImportUri(context, it) }
                    ?.let(ExternalImportPayload::UriPayload)
            }
            val clipData = intent.clipData
            val clipUri =
                clipData?.let { data ->
                    (0 until data.itemCount)
                        .asSequence()
                        .mapNotNull { index -> data.getItemAt(index)?.uri }
                        .firstOrNull { isSafeExternalImportUri(context, it) }
                }
            if (clipUri != null) {
                return ExternalImportPayload.UriPayload(clipUri)
            }
            val extraText =
                intent
                    .getCharSequenceExtra(Intent.EXTRA_TEXT)
                    ?.toString()
                    ?.takeIf { it.isNotBlank() }
            if (extraText != null) {
                return ExternalImportPayload.TextPayload(extraText)
            }
            val clipText =
                clipData?.let { data ->
                    (0 until data.itemCount)
                        .asSequence()
                        .mapNotNull { index -> data.getItemAt(index)?.text?.toString() }
                        .firstOrNull { it.isNotBlank() }
                }
            clipText?.let(ExternalImportPayload::TextPayload)
        }

        else -> {
            null
        }
    }
}

/**
 * 从外部 `ACTION_VIEW` / `ACTION_SEND` Intent 中提取可导入的 `content://` 或 `file://` URI。
 *
 * - 忽略从最近任务历史恢复的 Intent（[Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY]），避免重复导入。
 * - `ACTION_SEND` 优先读取 [Intent.EXTRA_STREAM]，缺失时回退到 [Intent.getClipData] 中首个受支持的 URI。
 */
internal fun extractExternalImportUri(
    context: Context,
    intent: Intent?,
): Uri? = (extractExternalImportPayload(context, intent) as? ExternalImportPayload.UriPayload)?.uri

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
