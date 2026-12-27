package com.easytier.android.core.toml

import com.easytier.android.data.model.SavedNetwork
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * EasyTier 多网络配置 ZIP 批量编解码器。
 *
 * - 导出：将每个 [SavedNetwork] 生成为 `<sanitized-name>.toml`（始终 `includeInstanceId = false`，
 *   避免导入端与本机同 peer_id 互踢），重名时按确定性 `-2` / `-3` 后缀去重，并附带 `manifest.json`
 *   记录各条目的 `enabled` 状态。
 * - 导入：支持任意手写或导出的 `.zip` 归档（缺失 `manifest.json` 时默认 `enabled = true`），
 *   严格执行 zip-slip 路径穿越防护、macOS 元数据过滤，以及单条目 1 MiB / 总量 10 MiB / 100 条目上限。
 */
object TomlZipCodec {
    const val MANIFEST_FILE_NAME = "manifest.json"

    /** 单条目解压上限（与 TomlQrCodec.DEFAULT_MAX_DECODED_BYTES 一致，1 MiB）。 */
    const val MAX_ENTRY_BYTES = 1024 * 1024

    /** 归档总解压上限（10 MiB）。 */
    const val MAX_TOTAL_BYTES = 10 * 1024 * 1024

    /** 归档条目总数上限。 */
    const val MAX_ENTRIES = 100

    private val ZIP_LOCAL_FILE_HEADER_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private val FILE_NAME_SANITIZE_REGEX = Regex("[\\\\/:*?\"<>|\\s]+")
    private val ZIP_MIME_TYPES =
        setOf(
            "application/zip",
            "application/x-zip-compressed",
            "multipart/x-zip",
        )

    private val MANIFEST_JSON =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

    @Serializable
    internal data class ZipArchiveManifest(
        val version: Int = 1,
        val entries: List<ManifestEntry> = emptyList(),
    )

    @Serializable
    internal data class ManifestEntry(
        val file: String,
        val enabled: Boolean = true,
    )

    data class ExportedEntry(
        val fileName: String,
        val networkName: String?,
        val enabled: Boolean?,
        val byteSize: Int,
        val isManifest: Boolean = false,
    )

    data class ExportArchive(
        val zipBytes: ByteArray,
        val entries: List<ExportedEntry>,
        val networkCount: Int,
        val hasSecret: Boolean = false,
    )

    data class ImportedEntry(
        val entryName: String,
        val enabled: Boolean,
        val parseResult: Result<TomlParseOutput>,
    )

    data class ImportArchive(
        val entries: List<ImportedEntry>,
        val hasManifest: Boolean,
    )

    class ZipSecurityException(
        message: String,
    ) : IllegalArgumentException(message)

    class ZipLimitExceededException(
        message: String,
        val reason: LimitReason? = null,
    ) : IllegalArgumentException(message) {
        enum class LimitReason {
            ENTRY_COUNT,
            ENTRY_SIZE,
            TOTAL_SIZE,
        }
    }

    class InvalidZipArchiveException(
        message: String,
        cause: Throwable? = null,
    ) : IllegalArgumentException(message, cause)

    /** 生成默认归档文件名：`easytier-networks-YYYYMMDD.zip`。 */
    fun suggestedZipFileName(nowMillis: Long = System.currentTimeMillis()): String {
        val formatter = SimpleDateFormat("yyyyMMdd", Locale.US)
        return "easytier-networks-${formatter.format(Date(nowMillis))}.zip"
    }

    /**
     * 判断输入是否为 ZIP 归档：优先检查 `PK\x03\x04` 魔数，其次回退 MIME 类型或 `.zip` 扩展名。
     */
    fun isZipData(
        headerBytes: ByteArray,
        mimeType: String? = null,
        fileName: String? = null,
    ): Boolean {
        if (headerBytes.size >= ZIP_LOCAL_FILE_HEADER_MAGIC.size &&
            headerBytes[0] == ZIP_LOCAL_FILE_HEADER_MAGIC[0] &&
            headerBytes[1] == ZIP_LOCAL_FILE_HEADER_MAGIC[1] &&
            headerBytes[2] == ZIP_LOCAL_FILE_HEADER_MAGIC[2] &&
            headerBytes[3] == ZIP_LOCAL_FILE_HEADER_MAGIC[3]
        ) {
            return true
        }
        val normalizedMime = mimeType?.trim()?.lowercase(Locale.US)
        if (normalizedMime != null && normalizedMime in ZIP_MIME_TYPES) {
            return true
        }
        val normalizedName = fileName?.trim()?.lowercase(Locale.US)
        return normalizedName != null && normalizedName.endsWith(".zip")
    }

    /** 将多个 [SavedNetwork] 打包为 ZIP 字节数组及预览条目清单。 */
    fun encode(networks: List<SavedNetwork>): ExportArchive {
        val usedNames = HashSet<String>(networks.size)
        val rawEntries = ArrayList<Pair<ExportedEntry, ByteArray>>(networks.size + 1)
        val manifestEntries = ArrayList<ManifestEntry>(networks.size)
        var hasSecret = false

        for (network in networks) {
            val baseName = sanitizeBaseName(network.config.networkName)
            val fileName = allocateUniqueTomlName(baseName, usedNames)
            val tomlText = TomlGenerator.generate(network.config, includeInstanceId = false)
            if (!hasSecret && TomlGenerator.hasSecret(tomlText)) {
                hasSecret = true
            }
            val tomlBytes = tomlText.toByteArray(Charsets.UTF_8)
            rawEntries.add(
                ExportedEntry(
                    fileName = fileName,
                    networkName = network.config.networkName.ifBlank { "default" },
                    enabled = network.enabled,
                    byteSize = tomlBytes.size,
                    isManifest = false,
                ) to tomlBytes,
            )
            manifestEntries.add(ManifestEntry(file = fileName, enabled = network.enabled))
        }

        val manifestText =
            MANIFEST_JSON.encodeToString(
                ZipArchiveManifest(version = 1, entries = manifestEntries),
            ) + "\n"
        val manifestBytes = manifestText.toByteArray(Charsets.UTF_8)
        rawEntries.add(
            ExportedEntry(
                fileName = MANIFEST_FILE_NAME,
                networkName = null,
                enabled = null,
                byteSize = manifestBytes.size,
                isManifest = true,
            ) to manifestBytes,
        )

        val out = ByteArrayOutputStream()
        writeEntries(rawEntries, out)
        return ExportArchive(
            zipBytes = out.toByteArray(),
            entries = rawEntries.map { it.first },
            networkCount = networks.size,
            hasSecret = hasSecret,
        )
    }

    /**
     * 解析 ZIP 归档中的所有 `.toml` 配置文件，并应用可选 `manifest.json` 的 `enabled` 标志。
     */
    fun decode(
        inputStream: InputStream,
        maxEntryBytes: Int = MAX_ENTRY_BYTES,
        maxTotalBytes: Int = MAX_TOTAL_BYTES,
        maxEntries: Int = MAX_ENTRIES,
    ): Result<ImportArchive> =
        runCatching {
            require(maxEntryBytes > 0) { "maxEntryBytes must be positive" }
            require(maxTotalBytes > 0) { "maxTotalBytes must be positive" }
            require(maxEntries > 0) { "maxEntries must be positive" }

            var entryCount = 0
            var totalBytesRead = 0
            var hasManifest = false
            val manifestEnabledByFile = HashMap<String, Boolean>()
            val tomlContents = ArrayList<Pair<String, String>>()

            val bufferedInputStream =
                if (inputStream is BufferedInputStream) {
                    inputStream
                } else {
                    BufferedInputStream(inputStream)
                }

            try {
                ZipInputStream(bufferedInputStream).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        try {
                            entryCount++
                            if (entryCount > maxEntries) {
                                throw ZipLimitExceededException(
                                    message = "ZIP archive exceeds maximum entry limit of $maxEntries",
                                    reason = ZipLimitExceededException.LimitReason.ENTRY_COUNT,
                                )
                            }

                            val rawName = entry.name
                            validateEntryName(rawName)

                            if (entry.isDirectory || rawName.endsWith("/") || isMacOsMetadata(rawName)) {
                                continue
                            }

                            val bytes =
                                readBoundedEntryBytes(
                                    zis = zis,
                                    entryName = rawName,
                                    maxEntryBytes = maxEntryBytes,
                                    remainingTotalBytes = maxTotalBytes - totalBytesRead,
                                    maxTotalBytes = maxTotalBytes,
                                )
                            totalBytesRead += bytes.size

                            when {
                                rawName.equals(MANIFEST_FILE_NAME, ignoreCase = true) -> {
                                    hasManifest = true
                                    parseManifestInto(bytes.toString(Charsets.UTF_8), manifestEnabledByFile)
                                }

                                rawName.endsWith(".toml", ignoreCase = true) -> {
                                    tomlContents.add(rawName to bytes.toString(Charsets.UTF_8))
                                }
                            }
                        } finally {
                            zis.closeEntry()
                        }
                    }
                }
            } catch (e: ZipSecurityException) {
                throw e
            } catch (e: ZipLimitExceededException) {
                throw e
            } catch (e: Exception) {
                throw InvalidZipArchiveException("Invalid or corrupted ZIP archive", e)
            }

            val importedEntries =
                tomlContents.map { (entryName, content) ->
                    val baseName = entryName.substringAfterLast('/')
                    val enabled =
                        manifestEnabledByFile[entryName]
                            ?: manifestEnabledByFile[baseName]
                            ?: true
                    ImportedEntry(
                        entryName = entryName,
                        enabled = enabled,
                        parseResult = TomlImporter.parseWithWarnings(content.trim()),
                    )
                }

            ImportArchive(
                entries = importedEntries,
                hasManifest = hasManifest,
            )
        }

    internal fun sanitizeBaseName(networkName: String): String =
        networkName
            .replace(FILE_NAME_SANITIZE_REGEX, "_")
            .trim('_', '.')
            .ifBlank { "easytier" }

    private fun allocateUniqueTomlName(
        baseName: String,
        usedLowerNames: MutableSet<String>,
    ): String {
        var suffix = 1
        while (true) {
            val candidate = if (suffix == 1) "$baseName.toml" else "$baseName-$suffix.toml"
            val key = candidate.lowercase(Locale.US)
            if (usedLowerNames.add(key)) {
                return candidate
            }
            suffix++
        }
    }

    private fun writeEntries(
        entries: List<Pair<ExportedEntry, ByteArray>>,
        outputStream: OutputStream,
    ) {
        ZipOutputStream(outputStream).use { zos ->
            for ((meta, data) in entries) {
                zos.putNextEntry(ZipEntry(meta.fileName))
                zos.write(data)
                zos.closeEntry()
            }
        }
    }

    private fun validateEntryName(rawName: String) {
        if (rawName.isBlank()) {
            throw ZipSecurityException("ZIP entry has an empty name")
        }
        if (rawName.startsWith("/") || rawName.startsWith("\\")) {
            throw ZipSecurityException("ZIP entry path must be relative: $rawName")
        }
        if (rawName.contains("..") || rawName.contains("\\") || rawName.contains('\u0000')) {
            throw ZipSecurityException("Unsafe ZIP entry path rejected: $rawName")
        }
        var depth = 0
        for (segment in rawName.split('/')) {
            if (segment.isEmpty() || segment == ".") {
                continue
            }
            if (segment == "..") {
                depth--
                if (depth < 0) {
                    throw ZipSecurityException("ZIP entry resolves outside archive root: $rawName")
                }
                continue
            }
            if (isWindowsDrivePrefix(segment)) {
                throw ZipSecurityException("ZIP entry path must be relative: $rawName")
            }
            depth++
        }
    }

    private fun isWindowsDrivePrefix(segment: String): Boolean =
        segment.length >= 2 &&
            segment[1] == ':' &&
            (segment[0] in 'A'..'Z' || segment[0] in 'a'..'z')

    private fun isMacOsMetadata(rawName: String): Boolean {
        if (rawName.startsWith("__MACOSX/")) return true
        val fileName = rawName.substringAfterLast('/')
        return fileName.startsWith("._")
    }

    private fun readBoundedEntryBytes(
        zis: ZipInputStream,
        entryName: String,
        maxEntryBytes: Int,
        remainingTotalBytes: Int,
        maxTotalBytes: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var entryRead = 0
        while (true) {
            val read = zis.read(buffer)
            if (read == -1) break
            if (read > maxEntryBytes - entryRead) {
                throw ZipLimitExceededException(
                    message = "ZIP entry '$entryName' exceeds maximum size of $maxEntryBytes bytes",
                    reason = ZipLimitExceededException.LimitReason.ENTRY_SIZE,
                )
            }
            if (read > remainingTotalBytes - entryRead) {
                throw ZipLimitExceededException(
                    message = "ZIP archive exceeds maximum total uncompressed size of $maxTotalBytes bytes",
                    reason = ZipLimitExceededException.LimitReason.TOTAL_SIZE,
                )
            }
            out.write(buffer, 0, read)
            entryRead += read
        }
        return out.toByteArray()
    }

    private fun parseManifestInto(
        rawJson: String,
        target: MutableMap<String, Boolean>,
    ) {
        val manifest = runCatching { MANIFEST_JSON.decodeFromString<ZipArchiveManifest>(rawJson) }.getOrNull() ?: return
        for (entry in manifest.entries) {
            if (entry.file.isNotBlank()) {
                target[entry.file] = entry.enabled
            }
        }
    }
}
