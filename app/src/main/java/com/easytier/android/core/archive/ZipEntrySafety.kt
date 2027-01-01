package com.easytier.android.core.archive

import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * Shared ZIP entry path validation and bounded streaming read utilities
 * used by archive codecs to enforce consistent zip-slip and memory-limit protections.
 */
internal object ZipEntrySafety {
    enum class PathViolation {
        EMPTY_NAME,
        NOT_RELATIVE,
        UNSAFE_CHARACTERS,
        ESCAPES_ROOT,
    }

    enum class SizeViolation {
        ENTRY_SIZE,
        TOTAL_SIZE,
    }

    fun validateEntryName(
        rawName: String,
        onViolation: (PathViolation) -> Nothing,
    ) {
        if (rawName.isBlank()) {
            onViolation(PathViolation.EMPTY_NAME)
        }
        if (rawName.startsWith("/") || rawName.startsWith("\\")) {
            onViolation(PathViolation.NOT_RELATIVE)
        }
        if (rawName.contains("..") || rawName.contains("\\") || rawName.contains('\u0000')) {
            onViolation(PathViolation.UNSAFE_CHARACTERS)
        }
        var depth = 0
        for (segment in rawName.split('/')) {
            if (segment.isEmpty() || segment == ".") {
                continue
            }
            if (segment == "..") {
                depth--
                if (depth < 0) {
                    onViolation(PathViolation.ESCAPES_ROOT)
                }
                continue
            }
            if (isWindowsDrivePrefix(segment)) {
                onViolation(PathViolation.NOT_RELATIVE)
            }
            depth++
        }
    }

    fun isWindowsDrivePrefix(segment: String): Boolean =
        segment.length >= 2 &&
            segment[1] == ':' &&
            (segment[0] in 'A'..'Z' || segment[0] in 'a'..'z')

    fun readBoundedEntryBytes(
        zis: ZipInputStream,
        maxEntryBytes: Int,
        remainingTotalBytes: Int,
        onViolation: (SizeViolation) -> Nothing,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var entryRead = 0
        while (true) {
            val read = zis.read(buffer)
            if (read == -1) break
            if (read > maxEntryBytes - entryRead) {
                onViolation(SizeViolation.ENTRY_SIZE)
            }
            if (read > remainingTotalBytes - entryRead) {
                onViolation(SizeViolation.TOTAL_SIZE)
            }
            out.write(buffer, 0, read)
            entryRead += read
        }
        return out.toByteArray()
    }
}
