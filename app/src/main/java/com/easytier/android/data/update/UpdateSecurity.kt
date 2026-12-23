package com.easytier.android.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * 更新模块的 URL 白名单校验器。
 *
 * - 强制 HTTPS 协议，拒绝 userinfo、反斜杠、非标准端口及路径穿越。
 * - 发布页 URL 限定在 `https://github.com/xihale/easytier-android/...`。
 * - APK 与校验和下载/重定向 URL 限定在 GitHub Release 官方白名单域名内。
 */
internal object UpdateUrlValidator {
    private const val GITHUB_HOST = "github.com"
    private const val REPO_PATH_PREFIX = "/xihale/easytier-android/"

    private val ALLOWED_DOWNLOAD_HOSTS =
        setOf(
            GITHUB_HOST,
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com",
        )

    fun isValidReleasePageUrl(url: String?): Boolean {
        val uri = parseStrictHttpsUri(url) ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        if (host != GITHUB_HOST) return false
        return isUnderAllowedRepoPath(uri)
    }

    fun isValidDownloadUrl(url: String?): Boolean {
        val uri = parseStrictHttpsUri(url) ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        if (host !in ALLOWED_DOWNLOAD_HOSTS) return false
        if (host == GITHUB_HOST && !isUnderAllowedRepoPath(uri)) return false
        return true
    }

    @Throws(IOException::class)
    fun requireValidDownloadUrl(url: String?): URL {
        if (!isValidDownloadUrl(url)) {
            throw IOException("Untrusted update download URL rejected")
        }
        return URL(url!!.trim())
    }

    private fun parseStrictHttpsUri(raw: String?): URI? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.contains('\\')) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.rawUserInfo != null || uri.userInfo != null) return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        if (host.endsWith('.')) return null
        if (uri.port != -1 && uri.port != 443) return null
        return uri
    }

    private fun isUnderAllowedRepoPath(uri: URI): Boolean {
        val rawPath = uri.rawPath ?: return false
        val decodedPath = uri.path ?: return false
        if (!rawPath.startsWith(REPO_PATH_PREFIX) || !decodedPath.startsWith(REPO_PATH_PREFIX)) {
            return false
        }
        if (hasParentTraversalSegment(rawPath) || hasParentTraversalSegment(decodedPath)) {
            return false
        }
        return true
    }

    private fun hasParentTraversalSegment(path: String): Boolean = path.split('/').any { it == ".." }
}

private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")

/** 解析 `sha256:<64位十六进制>` 或纯 `<64位十六进制>` 摘要，规范化为小写。 */
internal fun parseSha256Digest(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val candidate =
        if (trimmed.startsWith("sha256:", ignoreCase = true)) {
            trimmed.substring("sha256:".length).trim()
        } else {
            trimmed
        }
    return candidate.takeIf { SHA256_HEX_REGEX.matches(it) }?.lowercase(Locale.US)
}

/**
 * 解析 `sha256sum` / `SHA256SUMS` / `<apk>.sha256` 文本。
 *
 * 支持：
 * - `<64位十六进制>  <文件名>` 或 `<64位十六进制> *<文件名>`
 * - 单独一行 `<64位十六进制>`（仅单行文件时）
 */
internal fun parseSha256ChecksumFile(
    content: String,
    expectedFileName: String? = null,
): String? {
    val lines =
        content
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()
    if (lines.isEmpty()) return null

    val normalizedTarget = expectedFileName?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }

    for (line in lines) {
        val firstSpace = line.indexOfFirst { it.isWhitespace() }
        if (firstSpace < 0) {
            if (lines.size == 1) {
                return parseSha256Digest(line)
            }
            continue
        }
        val hashPart = line.substring(0, firstSpace)
        val digest = parseSha256Digest(hashPart) ?: continue
        val filePart =
            line
                .substring(firstSpace)
                .trim()
                .removePrefix("*")
                .removePrefix("./")
                .substringAfterLast('/')
        if (normalizedTarget == null) {
            if (lines.size == 1) return digest
        } else if (filePart.equals(normalizedTarget, ignoreCase = true)) {
            return digest
        }
    }
    return null
}

internal fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    return digest.toHexStringLower()
}

@Throws(IOException::class)
internal fun sha256Hex(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(64 * 1024)
    FileInputStream(file).use { input ->
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            md.update(buf, 0, read)
        }
    }
    return md.digest().toHexStringLower()
}

internal fun ByteArray.toHexStringLower(): String {
    val chars = CharArray(size * 2)
    val hex = "0123456789abcdef"
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        chars[i * 2] = hex[v ushr 4]
        chars[i * 2 + 1] = hex[v and 0x0F]
    }
    return String(chars)
}

internal fun constantTimeHexEquals(
    a: String,
    b: String,
): Boolean {
    val aBytes = a.lowercase(Locale.US).toByteArray(Charsets.US_ASCII)
    val bBytes = b.lowercase(Locale.US).toByteArray(Charsets.US_ASCII)
    return MessageDigest.isEqual(aBytes, bBytes)
}

/**
 * 安装前校验下载的 APK 与当前已安装应用具有相同的 packageName 与签名证书。
 *
 * 通过与运行中应用自身（`context.packageName` 及已安装签名）比对，
 * 既能防止任意包名/签名替换，也能保持 debug 变体（`.debug`）与正式版均可正常自更新。
 */
internal object ApkVerifier {
    @Throws(SecurityException::class)
    fun verifyApk(
        context: Context,
        apkFile: File,
    ) {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            throw SecurityException("APK file does not exist or is empty")
        }
        val pm = context.packageManager
        val expectedPackageName = context.packageName

        val archiveInfo =
            getPackageArchiveInfoCompat(pm, apkFile.absolutePath)
                ?: throw SecurityException("Failed to parse downloaded APK archive")

        val installedInfo =
            try {
                getInstalledPackageInfoCompat(pm, expectedPackageName)
            } catch (e: Exception) {
                throw SecurityException("Failed to inspect installed application signature", e)
            }

        val installedCerts = extractSignerDigests(installedInfo)
        val archiveCerts = extractSignerDigests(archiveInfo)

        verifyPackageAndSignerDigests(
            expectedPackageName = expectedPackageName,
            archivePackageName = archiveInfo.packageName,
            installedCertDigests = installedCerts,
            archiveCertDigests = archiveCerts,
        )
    }

    @Throws(SecurityException::class)
    internal fun verifyPackageAndSignerDigests(
        expectedPackageName: String,
        archivePackageName: String?,
        installedCertDigests: Set<String>,
        archiveCertDigests: Set<String>,
    ) {
        if (archivePackageName.isNullOrBlank() || archivePackageName != expectedPackageName) {
            throw SecurityException(
                "APK package name mismatch: expected $expectedPackageName, got $archivePackageName",
            )
        }
        if (installedCertDigests.isEmpty() || archiveCertDigests.isEmpty()) {
            throw SecurityException("Missing APK signing certificate")
        }
        if (installedCertDigests != archiveCertDigests) {
            throw SecurityException("APK signing certificate mismatch")
        }
    }

    private fun getPackageArchiveInfoCompat(
        pm: PackageManager,
        archivePath: String,
    ): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                archivePath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(archivePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(archivePath, PackageManager.GET_SIGNATURES)
        }

    private fun getInstalledPackageInfoCompat(
        pm: PackageManager,
        packageName: String,
    ): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }

    private fun extractSignerDigests(packageInfo: PackageInfo): Set<String> {
        val signatures =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo = packageInfo.signingInfo ?: return emptySet()
                val apkSigners = signingInfo.apkContentsSigners
                if (!apkSigners.isNullOrEmpty()) {
                    apkSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                @Suppress("DEPRECATION")
                packageInfo.signatures
            } ?: return emptySet()

        return signatures.map { sig -> sha256Hex(sig.toByteArray()) }.toSet()
    }
}
