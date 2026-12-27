package com.easytier.android.ui.screens.toml

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import com.easytier.android.R
import com.easytier.android.core.toml.TomlUtf8DecodeResult
import com.easytier.android.core.toml.TomlUtf8Decoder
import com.easytier.android.core.toml.TomlZipCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.Locale

internal val IMPORT_DOCUMENT_MIME_TYPES: Array<String> =
    arrayOf(
        "application/zip",
        "application/x-zip-compressed",
        "image/*",
        "text/*",
        "application/toml",
        "application/octet-stream",
        "*/*",
    )

private val IMAGE_IMPORT_EXTENSIONS = setOf(".png", ".jpg", ".jpeg", ".webp")

internal fun isImportImageFile(
    mimeType: String?,
    displayName: String?,
): Boolean {
    val normalizedMime = mimeType?.trim()?.lowercase(Locale.ROOT)
    if (normalizedMime != null && normalizedMime.startsWith("image/")) {
        return true
    }
    val normalizedName = displayName?.trim()?.lowercase(Locale.ROOT) ?: return false
    return IMAGE_IMPORT_EXTENSIONS.any { normalizedName.endsWith(it) }
}

internal class InvalidUtf8OrBinaryException : IllegalArgumentException("Selected file is not valid UTF-8 text")

internal sealed interface LocalConfigImportResult {
    data class DecodedToml(
        val rawToml: String,
    ) : LocalConfigImportResult

    data class ZipArchive(
        val archive: TomlZipCodec.ImportArchive,
        val archiveName: String,
    ) : LocalConfigImportResult

    data object EmptyFile : LocalConfigImportResult

    data object EmptyZipArchive : LocalConfigImportResult

    data object InvalidUtf8OrBinary : LocalConfigImportResult

    data object QrNotFound : LocalConfigImportResult

    data object QrPayloadTooLarge : LocalConfigImportResult

    data object QrInvalidPayload : LocalConfigImportResult

    data object QrImageReadFailed : LocalConfigImportResult

    data class ReadFailed(
        val cause: Throwable,
    ) : LocalConfigImportResult
}

internal fun localConfigImportErrorMessage(
    resources: Resources,
    result: LocalConfigImportResult,
): String? =
    when (result) {
        is LocalConfigImportResult.DecodedToml,
        is LocalConfigImportResult.ZipArchive,
        -> {
            null
        }

        LocalConfigImportResult.EmptyFile -> {
            resources.getString(R.string.toml_file_empty)
        }

        LocalConfigImportResult.EmptyZipArchive -> {
            resources.getString(R.string.toml_zip_no_configs)
        }

        LocalConfigImportResult.InvalidUtf8OrBinary -> {
            resources.getString(R.string.toml_file_invalid_utf8_or_binary)
        }

        LocalConfigImportResult.QrNotFound -> {
            resources.getString(R.string.toml_qr_image_not_found)
        }

        LocalConfigImportResult.QrPayloadTooLarge -> {
            resources.getString(R.string.toml_qr_payload_too_large)
        }

        LocalConfigImportResult.QrInvalidPayload -> {
            resources.getString(R.string.toml_qr_invalid_payload)
        }

        LocalConfigImportResult.QrImageReadFailed -> {
            resources.getString(R.string.toml_qr_image_read_failed)
        }

        is LocalConfigImportResult.ReadFailed -> {
            resources.getString(R.string.toml_file_read_failed, result.cause.message ?: "")
        }
    }

internal fun CoroutineScope.readBoundedBytes(
    input: InputStream,
    maxBytes: Int,
): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var totalRead = 0
    while (true) {
        ensureActive()
        val read = input.read(buffer)
        if (read == -1) break
        if (read > maxBytes - totalRead) {
            throw IllegalStateException("File exceeds maximum size of $maxBytes bytes")
        }
        out.write(buffer, 0, read)
        totalRead += read
    }
    return out.toByteArray()
}

internal object LocalConfigImportPipeline {
    suspend fun importFromUri(
        context: Context,
        uri: Uri,
        maxTomlBytes: Int = MAX_IMPORT_TOML_BYTES,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): LocalConfigImportResult =
        importSource(
            maxTomlBytes = maxTomlBytes,
            ioDispatcher = ioDispatcher,
            queryMetadata = { queryImportMetadata(context, uri, dispatcher = ioDispatcher) },
            decodeQrRaw = { TomlQrImageHelper.decodeQrFromUri(context, uri, dispatcher = ioDispatcher) },
            decodeQrPayload = { raw ->
                decodeGalleryQrPayload(
                    raw = raw,
                    maxBytes = maxTomlBytes,
                    dispatcher = decodeDispatcher,
                )
            },
            openInputStream = { context.contentResolver.openInputStream(uri) },
        )

    internal suspend fun importSource(
        maxTomlBytes: Int = MAX_IMPORT_TOML_BYTES,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        queryMetadata: suspend () -> Pair<String?, String?>,
        decodeQrRaw: suspend () -> Result<String?>,
        decodeQrPayload: suspend (String) -> QrDecodeOutcome = { raw ->
            decodeGalleryQrPayload(raw = raw, maxBytes = maxTomlBytes)
        },
        openInputStream: () -> InputStream?,
    ): LocalConfigImportResult {
        require(maxTomlBytes >= 0) { "maxTomlBytes must be non-negative" }
        val (mimeType, displayName) = queryMetadata()
        if (isImportImageFile(mimeType = mimeType, displayName = displayName)) {
            return decodeQrRaw().fold(
                onSuccess = { raw ->
                    if (raw.isNullOrBlank()) {
                        LocalConfigImportResult.QrNotFound
                    } else {
                        when (val outcome = decodeQrPayload(raw)) {
                            is QrDecodeOutcome.Success -> LocalConfigImportResult.DecodedToml(outcome.decodedToml)
                            QrDecodeOutcome.PayloadTooLarge -> LocalConfigImportResult.QrPayloadTooLarge
                            QrDecodeOutcome.InvalidPayload -> LocalConfigImportResult.QrInvalidPayload
                        }
                    }
                },
                onFailure = { LocalConfigImportResult.QrImageReadFailed },
            )
        }

        return withContext(ioDispatcher) {
            try {
                val rawStream = openInputStream() ?: return@withContext LocalConfigImportResult.EmptyFile
                PushbackInputStream(rawStream, 4).use { pushback ->
                    val header = ByteArray(4)
                    var headerRead = 0
                    while (headerRead < header.size) {
                        ensureActive()
                        val r = pushback.read(header, headerRead, header.size - headerRead)
                        if (r == -1) break
                        headerRead += r
                    }
                    if (headerRead > 0) {
                        pushback.unread(header, 0, headerRead)
                    }
                    val actualHeader = if (headerRead == header.size) header else header.copyOf(headerRead)
                    if (TomlZipCodec.isZipData(actualHeader, mimeType = mimeType, fileName = displayName)) {
                        val archive = TomlZipCodec.decode(pushback).getOrThrow()
                        if (archive.entries.isEmpty()) {
                            LocalConfigImportResult.EmptyZipArchive
                        } else {
                            val resolvedName =
                                displayName?.takeIf { it.isNotBlank() } ?: TomlZipCodec.suggestedZipFileName()
                            LocalConfigImportResult.ZipArchive(
                                archive = archive,
                                archiveName = resolvedName,
                            )
                        }
                    } else {
                        val bytes = readBoundedBytes(pushback, maxTomlBytes)
                        when (val decoded = TomlUtf8Decoder.decode(bytes)) {
                            is TomlUtf8DecodeResult.Success -> LocalConfigImportResult.DecodedToml(decoded.text)
                            TomlUtf8DecodeResult.Empty -> LocalConfigImportResult.EmptyFile
                            TomlUtf8DecodeResult.InvalidUtf8OrBinary -> LocalConfigImportResult.InvalidUtf8OrBinary
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LocalConfigImportResult.ReadFailed(e)
            }
        }
    }
}
