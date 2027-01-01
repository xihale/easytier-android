package com.easytier.android.core.archive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ZipEntrySafetyTest {
    private class PathViolationException(
        val violation: ZipEntrySafety.PathViolation,
    ) : RuntimeException(violation.name)

    private class SizeViolationException(
        val violation: ZipEntrySafety.SizeViolation,
    ) : RuntimeException(violation.name)

    private fun validate(rawName: String): ZipEntrySafety.PathViolation? =
        try {
            ZipEntrySafety.validateEntryName(rawName) { violation ->
                throw PathViolationException(violation)
            }
            null
        } catch (e: PathViolationException) {
            e.violation
        }

    private fun buildSingleEntryZip(
        entryName: String,
        content: ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry(entryName))
            zos.write(content)
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun `validateEntryName accepts valid relative and nested paths`() {
        val validPaths =
            listOf(
                "backup.json",
                "configs/network.toml",
                "./config.toml",
                "configs/./nested/net.toml",
                "configs/sub/",
                "file.with.dots.toml",
                "1:not-a-drive.toml",
                "ab:not-a-drive.toml",
            )

        for (path in validPaths) {
            assertNull("Expected valid path '$path' to pass", validate(path))
        }
    }

    @Test
    fun `validateEntryName rejects blank and empty names with EMPTY_NAME`() {
        for (blank in listOf("", " ", "   ", "\t\n")) {
            assertEquals(
                "Expected EMPTY_NAME for '$blank'",
                ZipEntrySafety.PathViolation.EMPTY_NAME,
                validate(blank),
            )
        }
    }

    @Test
    fun `validateEntryName rejects leading slash or backslash with NOT_RELATIVE`() {
        for (absolute in listOf("/etc/passwd", "/backup.json", "\\windows\\system32", "\\evil.toml")) {
            assertEquals(
                "Expected NOT_RELATIVE for '$absolute'",
                ZipEntrySafety.PathViolation.NOT_RELATIVE,
                validate(absolute),
            )
        }
    }

    @Test
    fun `validateEntryName rejects traversal segments, backslashes, and NUL bytes with UNSAFE_CHARACTERS`() {
        val unsafePaths =
            listOf(
                "../evil.toml",
                "sub/../../evil.toml",
                "a/b/../c.toml",
                "foo..bar.toml",
                "sub\\evil.toml",
                "evil\u0000.toml",
                "dir/name\u0000",
            )

        for (path in unsafePaths) {
            assertEquals(
                "Expected UNSAFE_CHARACTERS for '$path'",
                ZipEntrySafety.PathViolation.UNSAFE_CHARACTERS,
                validate(path),
            )
        }
    }

    @Test
    fun `validateEntryName rejects Windows drive prefixes with NOT_RELATIVE`() {
        val drivePaths =
            listOf(
                "C:evil.toml",
                "c:/evil.toml",
                "Z:nested/config.toml",
                "./C:evil.toml",
                "dir/D:evil.toml",
            )

        for (path in drivePaths) {
            assertEquals(
                "Expected NOT_RELATIVE for '$path'",
                ZipEntrySafety.PathViolation.NOT_RELATIVE,
                validate(path),
            )
        }
    }

    @Test
    fun `isWindowsDrivePrefix matches only ASCII drive letters followed by colon`() {
        assertTrue(ZipEntrySafety.isWindowsDrivePrefix("C:"))
        assertTrue(ZipEntrySafety.isWindowsDrivePrefix("c:file"))
        assertTrue(ZipEntrySafety.isWindowsDrivePrefix("A:/path"))
        assertTrue(ZipEntrySafety.isWindowsDrivePrefix("z:something"))

        assertFalse(ZipEntrySafety.isWindowsDrivePrefix(""))
        assertFalse(ZipEntrySafety.isWindowsDrivePrefix("C"))
        assertFalse(ZipEntrySafety.isWindowsDrivePrefix(":"))
        assertFalse(ZipEntrySafety.isWindowsDrivePrefix("1:file"))
        assertFalse(ZipEntrySafety.isWindowsDrivePrefix("AB:file"))
        assertFalse(ZipEntrySafety.isWindowsDrivePrefix("C/file"))
        assertFalse(ZipEntrySafety.isWindowsDrivePrefix("Ä:file"))
    }

    @Test
    fun `readBoundedEntryBytes reads entries within limits including multi-chunk payloads`() {
        val payload = ByteArray(DEFAULT_BUFFER_SIZE * 2 + 123) { (it % 251).toByte() }
        val zipBytes = buildSingleEntryZip("data.bin", payload)

        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            zis.nextEntry
            val read =
                ZipEntrySafety.readBoundedEntryBytes(
                    zis = zis,
                    maxEntryBytes = payload.size,
                    remainingTotalBytes = payload.size,
                ) { violation ->
                    throw SizeViolationException(violation)
                }
            assertArrayEquals(payload, read)
        }
    }

    @Test
    fun `readBoundedEntryBytes reports ENTRY_SIZE when entry exceeds maxEntryBytes`() {
        val payload = ByteArray(1024) { 'a'.code.toByte() }
        val zipBytes = buildSingleEntryZip("oversized.bin", payload)

        val err =
            runCatching {
                ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                    zis.nextEntry
                    ZipEntrySafety.readBoundedEntryBytes(
                        zis = zis,
                        maxEntryBytes = 512,
                        remainingTotalBytes = 4096,
                    ) { violation ->
                        throw SizeViolationException(violation)
                    }
                }
            }.exceptionOrNull() as? SizeViolationException

        assertEquals(ZipEntrySafety.SizeViolation.ENTRY_SIZE, err?.violation)
    }

    @Test
    fun `readBoundedEntryBytes reports TOTAL_SIZE when entry exceeds remainingTotalBytes`() {
        val payload = ByteArray(1024) { 'b'.code.toByte() }
        val zipBytes = buildSingleEntryZip("total.bin", payload)

        val err =
            runCatching {
                ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                    zis.nextEntry
                    ZipEntrySafety.readBoundedEntryBytes(
                        zis = zis,
                        maxEntryBytes = 4096,
                        remainingTotalBytes = 512,
                    ) { violation ->
                        throw SizeViolationException(violation)
                    }
                }
            }.exceptionOrNull() as? SizeViolationException

        assertEquals(ZipEntrySafety.SizeViolation.TOTAL_SIZE, err?.violation)
    }

    @Test
    fun `readBoundedEntryBytes checks ENTRY_SIZE before TOTAL_SIZE when both are exceeded`() {
        val payload = ByteArray(1024) { 'c'.code.toByte() }
        val zipBytes = buildSingleEntryZip("both.bin", payload)

        val err =
            runCatching {
                ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                    zis.nextEntry
                    ZipEntrySafety.readBoundedEntryBytes(
                        zis = zis,
                        maxEntryBytes = 256,
                        remainingTotalBytes = 128,
                    ) { violation ->
                        throw SizeViolationException(violation)
                    }
                }
            }.exceptionOrNull() as? SizeViolationException

        assertEquals(ZipEntrySafety.SizeViolation.ENTRY_SIZE, err?.violation)
    }
}
