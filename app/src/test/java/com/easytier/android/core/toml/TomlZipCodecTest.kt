package com.easytier.android.core.toml

import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class TomlZipCodecTest {
    private fun makeNetwork(
        id: String,
        name: String,
        secret: String = "s3cr3t",
        enabled: Boolean = true,
    ): SavedNetwork =
        SavedNetwork(
            id = id,
            config =
                NetworkConfig(
                    instanceId = id,
                    networkName = name,
                    networkSecret = secret,
                    networkingMethod = NetworkingMethod.PublicServer,
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
            enabled = enabled,
        )

    private fun buildRawZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                if (!name.endsWith("/")) {
                    zos.write(data)
                }
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `encode and decode round trip preserves configs, enabled flags, and strips instance_id`() {
        val networks =
            listOf(
                makeNetwork("uuid-1", "office-mesh", secret = "sec-1", enabled = true),
                makeNetwork("uuid-2", "home-nas", secret = "sec-2", enabled = false),
                makeNetwork("uuid-3", "lab-cluster", secret = "sec-3", enabled = true),
            )

        val archive = TomlZipCodec.encode(networks)
        assertEquals(3, archive.networkCount)
        assertEquals(
            listOf("office-mesh.toml", "home-nas.toml", "lab-cluster.toml", TomlZipCodec.MANIFEST_FILE_NAME),
            archive.entries.map { it.fileName },
        )

        // Verify raw TOML entries omit instance_id to prevent peer collisions
        ZipInputStream(ByteArrayInputStream(archive.zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name.endsWith(".toml")) {
                    val content = zis.readBytes().toString(Charsets.UTF_8)
                    assertFalse(
                        "Exported TOML '${entry.name}' must not contain instance_id",
                        content.contains("instance_id"),
                    )
                }
                zis.closeEntry()
            }
        }

        val decoded = TomlZipCodec.decode(ByteArrayInputStream(archive.zipBytes)).getOrThrow()
        assertTrue(decoded.hasManifest)
        assertEquals(3, decoded.entries.size)

        val decodedByName =
            decoded.entries.associateBy {
                it.parseResult
                    .getOrThrow()
                    .config.networkName
            }
        assertEquals(true, decodedByName.getValue("office-mesh").enabled)
        assertEquals(false, decodedByName.getValue("home-nas").enabled)
        assertEquals(true, decodedByName.getValue("lab-cluster").enabled)
        assertEquals(
            "sec-2",
            decodedByName
                .getValue("home-nas")
                .parseResult
                .getOrThrow()
                .config.networkSecret,
        )
        assertNull(
            decodedByName
                .getValue("office-mesh")
                .parseResult
                .getOrThrow()
                .config.instanceId,
        )
    }

    @Test
    fun `encode deterministically suffixes colliding sanitized filenames`() {
        val networks =
            listOf(
                makeNetwork("1", "my/net"),
                makeNetwork("2", "my:net"),
                makeNetwork("3", "my net"),
            )

        val archive = TomlZipCodec.encode(networks)
        assertEquals(
            listOf("my_net.toml", "my_net-2.toml", "my_net-3.toml", TomlZipCodec.MANIFEST_FILE_NAME),
            archive.entries.map { it.fileName },
        )
    }

    @Test
    fun `decode without manifest defaults all entries enabled to true`() {
        val tomlA = "[network_identity]\nnetwork_name = \"cli-a\"\n"
        val tomlB = "[network_identity]\nnetwork_name = \"cli-b\"\n"
        val rawZip =
            buildRawZip(
                listOf(
                    "cli-a.toml" to tomlA.toByteArray(Charsets.UTF_8),
                    "cli-b.toml" to tomlB.toByteArray(Charsets.UTF_8),
                ),
            )

        val decoded = TomlZipCodec.decode(ByteArrayInputStream(rawZip)).getOrThrow()
        assertFalse(decoded.hasManifest)
        assertEquals(2, decoded.entries.size)
        assertTrue(decoded.entries.all { it.enabled })
        assertEquals(
            listOf("cli-a", "cli-b"),
            decoded.entries.map {
                it.parseResult
                    .getOrThrow()
                    .config.networkName
            },
        )
    }

    @Test
    fun `decode ignores directories and macOS resource fork entries`() {
        val validToml = "[network_identity]\nnetwork_name = \"clean-net\"\n"
        val rawZip =
            buildRawZip(
                listOf(
                    "configs/" to ByteArray(0),
                    "__MACOSX/" to ByteArray(0),
                    "__MACOSX/._clean-net.toml" to "garbage".toByteArray(Charsets.UTF_8),
                    "configs/._hidden.toml" to "garbage".toByteArray(Charsets.UTF_8),
                    "configs/clean-net.toml" to validToml.toByteArray(Charsets.UTF_8),
                    "README.txt" to "ignore me".toByteArray(Charsets.UTF_8),
                ),
            )

        val decoded = TomlZipCodec.decode(ByteArrayInputStream(rawZip)).getOrThrow()
        assertEquals(1, decoded.entries.size)
        assertEquals("configs/clean-net.toml", decoded.entries[0].entryName)
        assertEquals(
            "clean-net",
            decoded.entries[0]
                .parseResult
                .getOrThrow()
                .config.networkName,
        )
    }

    @Test
    fun `decode rejects zip-slip path traversal and absolute paths`() {
        val payload = "[network_identity]\nnetwork_name = \"evil\"\n".toByteArray(Charsets.UTF_8)
        val unsafePaths =
            listOf(
                "../evil.toml",
                "sub/../../evil.toml",
                "/etc/passwd.toml",
                "\\windows\\evil.toml",
                "sub\\evil.toml",
            )

        for (unsafePath in unsafePaths) {
            val zip = buildRawZip(listOf(unsafePath to payload))
            val result = TomlZipCodec.decode(ByteArrayInputStream(zip))
            assertTrue("Expected failure for unsafe path '$unsafePath'", result.isFailure)
            assertTrue(
                "Expected ZipSecurityException for '$unsafePath', got ${result.exceptionOrNull()}",
                result.exceptionOrNull() is TomlZipCodec.ZipSecurityException,
            )
        }
    }

    @Test
    fun `decode rejects single entry exceeding 1 MiB limit`() {
        val oversized = ByteArray(TomlZipCodec.MAX_ENTRY_BYTES + 1) { 'a'.code.toByte() }
        val zip = buildRawZip(listOf("huge.toml" to oversized))

        val result = TomlZipCodec.decode(ByteArrayInputStream(zip))
        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as? TomlZipCodec.ZipLimitExceededException
        assertTrue(
            "Expected ZipLimitExceededException, got ${result.exceptionOrNull()}",
            error != null,
        )
        assertEquals(TomlZipCodec.ZipLimitExceededException.LimitReason.ENTRY_SIZE, error?.reason)
    }

    @Test
    fun `decode rejects archive exceeding 10 MiB total uncompressed bytes`() {
        val chunk = ByteArray(TomlZipCodec.MAX_ENTRY_BYTES) { 'b'.code.toByte() }
        // 11 entries * 1 MiB = 11 MiB > 10 MiB total limit
        val entries = (1..11).map { idx -> "net-$idx.toml" to chunk }
        val zip = buildRawZip(entries)

        val result = TomlZipCodec.decode(ByteArrayInputStream(zip))
        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as? TomlZipCodec.ZipLimitExceededException
        assertTrue(
            "Expected ZipLimitExceededException, got ${result.exceptionOrNull()}",
            error != null,
        )
        assertEquals(TomlZipCodec.ZipLimitExceededException.LimitReason.TOTAL_SIZE, error?.reason)
    }

    @Test
    fun `decode rejects archive exceeding 100 entries cap`() {
        val smallToml = "[network_identity]\nnetwork_name = \"n\"\n".toByteArray(Charsets.UTF_8)
        val entries = (1..(TomlZipCodec.MAX_ENTRIES + 1)).map { idx -> "net-$idx.toml" to smallToml }
        val zip = buildRawZip(entries)

        val result = TomlZipCodec.decode(ByteArrayInputStream(zip))
        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as? TomlZipCodec.ZipLimitExceededException
        assertTrue(
            "Expected ZipLimitExceededException, got ${result.exceptionOrNull()}",
            error != null,
        )
        assertEquals(TomlZipCodec.ZipLimitExceededException.LimitReason.ENTRY_COUNT, error?.reason)
        assertNull(TomlZipCodec.ZipLimitExceededException("legacy caller").reason)
    }

    @Test
    fun `isZipData detects PK magic bytes, zip mime types, and zip extension`() {
        assertTrue(TomlZipCodec.isZipData(byteArrayOf(0x50, 0x4B, 0x03, 0x04)))
        assertTrue(TomlZipCodec.isZipData(ByteArray(0), mimeType = "application/zip"))
        assertTrue(TomlZipCodec.isZipData(ByteArray(0), fileName = "backup.ZIP"))
        assertFalse(
            TomlZipCodec.isZipData(
                "[network_identity]".toByteArray(Charsets.UTF_8),
                mimeType = "text/plain",
                fileName = "office.toml",
            ),
        )
    }

    @Test
    fun `suggestedZipFileName matches easytier-networks-YYYYMMDD zip pattern`() {
        val name = TomlZipCodec.suggestedZipFileName()
        assertTrue(
            "Unexpected zip filename format: $name",
            Regex("^easytier-networks-\\d{8}\\.zip$").matches(name),
        )
    }

    @Test
    fun `encode reports hasSecret accurately based on encoded network TOML`() {
        val noSecretNetworks =
            listOf(
                SavedNetwork(
                    id = "1",
                    config = NetworkConfig(networkName = "open-a", networkSecret = null),
                ),
                SavedNetwork(
                    id = "2",
                    config = NetworkConfig(networkName = "open-b", networkSecret = ""),
                ),
            )
        assertFalse(TomlZipCodec.encode(noSecretNetworks).hasSecret)

        val mixedNetworks =
            listOf(
                SavedNetwork(
                    id = "1",
                    config = NetworkConfig(networkName = "open-a", networkSecret = null),
                ),
                SavedNetwork(
                    id = "2",
                    config = NetworkConfig(networkName = "private-b", networkSecret = "mesh-secret"),
                ),
            )
        assertTrue(TomlZipCodec.encode(mixedNetworks).hasSecret)
    }

    @Test
    fun `decode rejects Windows drive prefixes, null bytes, and blank entry names`() {
        val payload = "[network_identity]\nnetwork_name = \"evil\"\n".toByteArray(Charsets.UTF_8)
        val unsafePaths =
            listOf(
                "",
                "   ",
                "C:evil.toml",
                "c:/evil.toml",
                "./C:evil.toml",
                "D:nested/config.toml",
                "evil\u0000.toml",
            )

        for (unsafePath in unsafePaths) {
            val zip = buildRawZip(listOf(unsafePath to payload))
            val result = TomlZipCodec.decode(ByteArrayInputStream(zip))
            assertTrue("Expected failure for unsafe path '$unsafePath'", result.isFailure)
            assertTrue(
                "Expected ZipSecurityException for '$unsafePath', got ${result.exceptionOrNull()}",
                result.exceptionOrNull() is TomlZipCodec.ZipSecurityException,
            )
        }
    }

    @Test
    fun `decode accepts valid nested paths and benign dot segments`() {
        val tomlA = "[network_identity]\nnetwork_name = \"dot-root\"\n"
        val tomlB = "[network_identity]\nnetwork_name = \"nested-dot\"\n"
        val rawZip =
            buildRawZip(
                listOf(
                    "./" to ByteArray(0),
                    "./config.toml" to tomlA.toByteArray(Charsets.UTF_8),
                    "configs/./nested/net.toml" to tomlB.toByteArray(Charsets.UTF_8),
                    "configs/sub/" to ByteArray(0),
                ),
            )

        val decoded = TomlZipCodec.decode(ByteArrayInputStream(rawZip)).getOrThrow()
        assertEquals(2, decoded.entries.size)
        assertEquals(listOf("./config.toml", "configs/./nested/net.toml"), decoded.entries.map { it.entryName })
        assertEquals(
            listOf("dot-root", "nested-dot"),
            decoded.entries.map {
                it.parseResult
                    .getOrThrow()
                    .config.networkName
            },
        )
    }

    @Test
    fun `decode buffers reads from underlying stream on 100-entry archive`() {
        val networks =
            (1 until TomlZipCodec.MAX_ENTRIES).map { idx ->
                makeNetwork(id = "id-$idx", name = "net-$idx", enabled = idx % 2 == 0)
            }
        val archive = TomlZipCodec.encode(networks)
        assertEquals(TomlZipCodec.MAX_ENTRIES, archive.entries.size)

        var readCalls = 0
        val countingStream =
            object : InputStream() {
                private val delegate = ByteArrayInputStream(archive.zipBytes)

                override fun read(): Int {
                    readCalls++
                    return delegate.read()
                }

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    readCalls++
                    return delegate.read(b, off, len)
                }
            }

        val decoded = TomlZipCodec.decode(PushbackInputStream(countingStream, 4)).getOrThrow()

        assertTrue(decoded.hasManifest)
        assertEquals(TomlZipCodec.MAX_ENTRIES - 1, decoded.entries.size)
        val maxExpectedReads = (archive.zipBytes.size / DEFAULT_BUFFER_SIZE) + 4
        assertTrue(
            "Expected buffered chunk reads (<= $maxExpectedReads), but observed $readCalls read calls",
            readCalls <= maxExpectedReads,
        )
    }
}
