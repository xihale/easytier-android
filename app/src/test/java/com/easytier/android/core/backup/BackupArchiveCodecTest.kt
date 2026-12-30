package com.easytier.android.core.backup

import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.SplitTunnelOverride
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.NetworkSortMode
import com.easytier.android.data.store.SplitTunnelMode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

class BackupArchiveCodecTest {
    private fun samplePayload(): BackupPayload {
        val net1 =
            SavedNetwork(
                id = "old-instance-id-1",
                config =
                    NetworkConfig(
                        instanceId = "old-instance-id-1",
                        networkName = "home-mesh",
                        networkSecret = "super-secret-mesh-token-98765",
                        virtualIpv4 = "10.144.0.2",
                    ),
                enabled = true,
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_100_000L,
                lastUsedAt = 1_700_000_200_000L,
                splitTunnelOverride = SplitTunnelOverride(SplitTunnelMode.Exclude, setOf("com.example.local")),
                lastUsedExitNode = "10.144.0.1",
            )
        val net2 =
            SavedNetwork(
                id = "old-instance-id-2",
                config =
                    NetworkConfig(
                        instanceId = "old-instance-id-2",
                        networkName = "office-lab",
                        networkSecret = "office-secret-xyz",
                    ),
                enabled = false,
            )
        val settings =
            AppSettings(
                themeMode = "dark",
                networksSortMode = NetworkSortMode.RecentlyUsed,
                enableVpn = true,
                splitTunnelMode = SplitTunnelMode.Exclude,
                splitTunnelApps = setOf("com.bank.app", "com.video.app"),
                pinnedPeers = setOf("peer-alpha", "peer-beta"),
                allowLanAccess = true,
                autoStartOnBoot = true,
                allowAutomationIntents = true,
                autoTunnelEnabled = true,
                trustedWifiSsids = setOf("HomeFiber5G", "OfficeCorpWiFi"),
                autoTunnelOnUntrustedWifi = true,
                autoTunnelOnMobileData = false,
                autoTunnelOnEthernet = true,
                autoTunnelStopOnNoInternet = false,
                autoTunnelPauseOnCaptivePortal = true,
                autoTunnelWifiStopDelaySec = 15,
                idleSleepMinutes = 20,
                sleepScheduleEnabled = true,
                sleepScheduleStartMinutes = 22 * 60,
                sleepScheduleEndMinutes = 6 * 60 + 30,
                keepAwakeWhileCharging = false,
                keepAwakeOnWirelessDebugging = true,
                enableSocks5 = true,
                socks5Port = 10808,
                dnsServers = listOf("tls://1.1.1.1", "https://dns.quad9.net/dns-query"),
                customHosts = listOf("10.144.0.10 nas.internal", "10.144.0.11 git.internal"),
                updateCheckInterval = "weekly",
            )
        return BackupPayload(
            schemaVersion = BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION,
            createdAt = 1_750_000_000_000L,
            appVersion = "0.5.0",
            networks = listOf(net1, net2).map(BackupNetworkEntry::fromSavedNetwork),
            settings = PortableAppSettings.fromAppSettings(settings),
        )
    }

    @Test
    fun `encrypted archive round-trip preserves data, hides plaintext secrets, and zeroes passphrase`() {
        val payload = samplePayload()
        val encodePass = "correct-horse-battery-staple".toCharArray()
        val archiveBytes =
            BackupArchiveCodec.encode(
                payload = payload,
                passphrase = encodePass,
                kdfIterations = 2_000,
            )

        // Passphrase buffer must be zeroed after encode.
        assertTrue(encodePass.all { it == '\u0000' })

        // Raw archive bytes must not contain plaintext secrets, SSIDs, or custom hosts.
        val rawLatin1 = String(archiveBytes, Charsets.ISO_8859_1)
        assertFalse(rawLatin1.contains("super-secret-mesh-token-98765"))
        assertFalse(rawLatin1.contains("office-secret-xyz"))
        assertFalse(rawLatin1.contains("HomeFiber5G"))
        assertFalse(rawLatin1.contains("OfficeCorpWiFi"))
        assertFalse(rawLatin1.contains("nas.internal"))
        assertFalse(rawLatin1.contains("git.internal"))

        val inspection = BackupArchiveCodec.inspect(archiveBytes).getOrThrow()
        assertTrue(inspection.header.encrypted)
        assertEquals(BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION, inspection.header.schemaVersion)
        assertEquals(BackupArchiveCodec.CIPHER_TRANSFORMATION, inspection.header.cipher)
        assertEquals(BackupArchiveCodec.KDF_ALGORITHM, inspection.header.kdf)
        assertEquals(2_000, inspection.header.kdfIterations)

        val decodePass = "correct-horse-battery-staple".toCharArray()
        val (header, decoded) = BackupArchiveCodec.decode(archiveBytes, decodePass).getOrThrow()
        assertTrue(decodePass.all { it == '\u0000' })
        assertTrue(header.encrypted)
        assertEquals(2, decoded.networks.size)
        assertEquals("old-instance-id-1", decoded.networks[0].backupRefId)
        assertEquals("old-instance-id-2", decoded.networks[1].backupRefId)
        assertNull(decoded.networks[0].config.instanceId)
        assertEquals("super-secret-mesh-token-98765", decoded.networks[0].config.networkSecret)
        assertTrue(decoded.networks[0].enabled)
        assertFalse(decoded.networks[1].enabled)
        assertEquals(setOf("HomeFiber5G", "OfficeCorpWiFi"), decoded.settings.trustedWifiSsids)
        assertEquals(setOf("com.bank.app", "com.video.app"), decoded.settings.splitTunnelApps)
        assertEquals(setOf("peer-alpha", "peer-beta"), decoded.settings.pinnedPeers)
        assertEquals(10808, decoded.settings.socks5Port)
        assertEquals(listOf("10.144.0.10 nas.internal", "10.144.0.11 git.internal"), decoded.settings.customHosts)
        assertEquals(20, decoded.settings.idleSleepMinutes)
    }

    @Test
    fun `unencrypted archive round-trip succeeds without passphrase`() {
        val payload = samplePayload()
        val archiveBytes = BackupArchiveCodec.encode(payload, passphrase = null)

        val inspection = BackupArchiveCodec.inspect(archiveBytes).getOrThrow()
        assertFalse(inspection.header.encrypted)

        val (header, decoded) = BackupArchiveCodec.decode(archiveBytes, passphrase = null).getOrThrow()
        assertFalse(header.encrypted)
        assertEquals(2, decoded.networks.size)
        assertEquals(payload.settings, decoded.settings)
    }

    @Test
    fun `wrong passphrase fails GCM tag verification with BackupAuthFailedException`() {
        val archiveBytes =
            BackupArchiveCodec.encode(
                payload = samplePayload(),
                passphrase = "right-passphrase".toCharArray(),
                kdfIterations = 2_000,
            )

        val wrongPass = "wrong-passphrase".toCharArray()
        val result = BackupArchiveCodec.decode(archiveBytes, wrongPass)
        assertTrue(wrongPass.all { it == '\u0000' })
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is BackupAuthFailedException)
    }

    @Test
    fun `tampered ciphertext or header AAD fails GCM tag verification`() {
        val archiveBytes =
            BackupArchiveCodec.encode(
                payload = samplePayload(),
                passphrase = "test-pass".toCharArray(),
                kdfIterations = 2_000,
            )

        // Flip a byte in the ciphertext/tag tail
        val tamperedBody = archiveBytes.copyOf()
        tamperedBody[tamperedBody.lastIndex] = (tamperedBody[tamperedBody.lastIndex].toInt() xor 0xFF).toByte()
        val bodyResult = BackupArchiveCodec.decode(tamperedBody, "test-pass".toCharArray())
        assertTrue(bodyResult.exceptionOrNull() is BackupAuthFailedException)

        // Tamper with a metadata byte inside the JSON header (e.g. app_version "0.5.0" -> "0.5.1")
        val headerStr = String(archiveBytes, Charsets.ISO_8859_1)
        val idx = headerStr.indexOf("0.5.0")
        assertTrue(idx > 0)
        val tamperedHeader = archiveBytes.copyOf()
        tamperedHeader[idx + 4] = '1'.code.toByte()
        val headerResult = BackupArchiveCodec.decode(tamperedHeader, "test-pass".toCharArray())
        assertTrue(headerResult.exceptionOrNull() is BackupAuthFailedException)
    }

    @Test
    fun `truncated archive fails with BackupInvalidFormatException`() {
        val archiveBytes =
            BackupArchiveCodec.encode(
                payload = samplePayload(),
                passphrase = "test-pass".toCharArray(),
                kdfIterations = 2_000,
            )
        val truncated = archiveBytes.copyOf(12)
        val result = BackupArchiveCodec.decode(truncated, "test-pass".toCharArray())
        assertTrue(result.exceptionOrNull() is BackupInvalidFormatException)
    }

    @Test
    fun `unsupported future schema version fails with BackupVersionUnsupportedException`() {
        val futureHeaderJson = """{"schema_version":99,"encrypted":false}""".toByteArray(Charsets.UTF_8)
        val buf =
            ByteBuffer
                .allocate(4 + 4 + futureHeaderJson.size + 4)
                .order(ByteOrder.BIG_ENDIAN)
                .put("ETBK".toByteArray(Charsets.US_ASCII))
                .putInt(futureHeaderJson.size)
                .put(futureHeaderJson)
                .put(byteArrayOf(1, 2, 3, 4))
                .array()

        val inspectResult = BackupArchiveCodec.inspect(buf)
        val err = inspectResult.exceptionOrNull()
        assertTrue(err is BackupVersionUnsupportedException)
        assertEquals(99, (err as BackupVersionUnsupportedException).archiveVersion)
    }

    @Test
    fun `zip slip entry is rejected with BackupSecurityException`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("../evil.json"))
            zos.write("{}".toByteArray())
            zos.closeEntry()
        }
        val err =
            runCatching {
                BackupArchiveCodec.extractPayloadJsonFromZip(out.toByteArray())
            }.exceptionOrNull()
        assertTrue(err is BackupSecurityException)
    }

    @Test
    fun `entry size limit is enforced with BackupLimitExceededException`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry(BackupArchiveCodec.PAYLOAD_ENTRY_NAME))
            zos.write(ByteArray(2048) { 'a'.code.toByte() })
            zos.closeEntry()
        }
        val err =
            runCatching {
                BackupArchiveCodec.extractPayloadJsonFromZip(
                    zipBytes = out.toByteArray(),
                    maxEntryBytes = 512,
                    maxTotalBytes = 4096,
                )
            }.exceptionOrNull()
        assertTrue(err is BackupLimitExceededException)
    }

    @Test
    fun `pbkdf2 fallback matches JCA SecretKeyFactory output identically`() {
        val pass = "s3cr3t-p@ssphrase-测试".toCharArray()
        val salt = ByteArray(16) { (it * 7 + 3).toByte() }
        val jcaKey = BackupArchiveCodec.deriveKeyPbkdf2HmacSha256(pass, salt, 1_500, 32)
        val fallbackKey = BackupArchiveCodec.deriveKeyPbkdf2HmacSha256Fallback(pass, salt, 1_500, 32)
        assertArrayEquals(jcaKey, fallbackKey)
    }

    @Test
    fun `legacy v1 archive without backup_ref_id decodes cleanly with null backupRefId`() {
        val legacyJson =
            """
            {
              "schema_version": 1,
              "created_at": 1750000000000,
              "app_version": "0.4.0",
              "networks": [
                {
                  "config": {
                    "network_name": "legacy-mesh"
                  },
                  "enabled": true
                }
              ],
              "settings": {
                "auto_tunnel_enabled": true,
                "wifi_ssid_network_mappings": {
                  "OfficeWiFi": "stale-uuid-1"
                },
                "auto_tunnel_mobile_data_network_id": "stale-uuid-1"
              }
            }
            """.trimIndent()
        val zipOut = ByteArrayOutputStream()
        ZipOutputStream(zipOut).use { zos ->
            zos.putNextEntry(ZipEntry(BackupArchiveCodec.PAYLOAD_ENTRY_NAME))
            zos.write(legacyJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        val zipBytes = zipOut.toByteArray()
        val headerJson = """{"schema_version":1,"encrypted":false}""".toByteArray(Charsets.UTF_8)
        val archiveBytes =
            ByteBuffer
                .allocate(4 + 4 + headerJson.size + zipBytes.size)
                .order(ByteOrder.BIG_ENDIAN)
                .put("ETBK".toByteArray(Charsets.US_ASCII))
                .putInt(headerJson.size)
                .put(headerJson)
                .put(zipBytes)
                .array()

        val (header, decoded) = BackupArchiveCodec.decode(archiveBytes, passphrase = null).getOrThrow()
        assertEquals(1, header.schemaVersion)
        assertEquals(1, decoded.networks.size)
        assertNull(decoded.networks[0].backupRefId)
        assertEquals("legacy-mesh", decoded.networks[0].config.networkName)
        assertTrue(decoded.hasUnresolvableAutoTunnelMappings())
    }

    private fun buildEncryptedEnvelope(
        saltB64: String,
        ivB64: String,
        bodyBytes: ByteArray = ByteArray(BackupArchiveCodec.GCM_TAG_BITS / 8),
        kdfIterations: Int = 2_000,
    ): ByteArray {
        val header =
            BackupEnvelopeHeader(
                schemaVersion = BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION,
                encrypted = true,
                cipher = BackupArchiveCodec.CIPHER_TRANSFORMATION,
                kdf = BackupArchiveCodec.KDF_ALGORITHM,
                kdfIterations = kdfIterations,
                saltB64 = saltB64,
                ivB64 = ivB64,
                createdAt = 1_750_000_000_000L,
                appVersion = "0.5.0",
            )
        val headerBytes = Json { encodeDefaults = true }.encodeToString(header).toByteArray(Charsets.UTF_8)
        return ByteBuffer
            .allocate(4 + 4 + headerBytes.size + bodyBytes.size)
            .order(ByteOrder.BIG_ENDIAN)
            .put("ETBK".toByteArray(Charsets.US_ASCII))
            .putInt(headerBytes.size)
            .put(headerBytes)
            .put(bodyBytes)
            .array()
    }

    @Test
    fun `malformed salt_b64 or iv_b64 fails with BackupInvalidFormatException`() {
        val validSaltB64 = Base64.encode(ByteArray(BackupArchiveCodec.SALT_BYTES) { it.toByte() })
        val validIvB64 = Base64.encode(ByteArray(BackupArchiveCodec.IV_BYTES) { (it + 1).toByte() })

        val badSaltArchive = buildEncryptedEnvelope(saltB64 = "not!valid@base64=====", ivB64 = validIvB64)
        val badSaltResult = BackupArchiveCodec.decode(badSaltArchive, "test-pass".toCharArray())
        assertTrue(badSaltResult.exceptionOrNull() is BackupInvalidFormatException)

        val badIvArchive = buildEncryptedEnvelope(saltB64 = validSaltB64, ivB64 = "bad*iv*chars====")
        val badIvResult = BackupArchiveCodec.decode(badIvArchive, "test-pass".toCharArray())
        assertTrue(badIvResult.exceptionOrNull() is BackupInvalidFormatException)
    }

    @Test
    fun `invalid base64 padding in header fails with BackupInvalidFormatException`() {
        val validSaltB64 = Base64.encode(ByteArray(BackupArchiveCodec.SALT_BYTES) { it.toByte() })
        val validIvB64 = Base64.encode(ByteArray(BackupArchiveCodec.IV_BYTES) { (it + 1).toByte() })

        val invalidPaddingSamples =
            listOf(
                validSaltB64.trimEnd('='),
                "AAAA=AAA",
                "================",
                "AAAAAAAAAAAAAAAA===",
            )

        for (invalidB64 in invalidPaddingSamples) {
            val badSaltResult =
                BackupArchiveCodec.decode(
                    buildEncryptedEnvelope(saltB64 = invalidB64, ivB64 = validIvB64),
                    "test-pass".toCharArray(),
                )
            assertTrue(
                "Expected BackupInvalidFormatException for salt_b64='$invalidB64'",
                badSaltResult.exceptionOrNull() is BackupInvalidFormatException,
            )

            val badIvResult =
                BackupArchiveCodec.decode(
                    buildEncryptedEnvelope(saltB64 = validSaltB64, ivB64 = invalidB64),
                    "test-pass".toCharArray(),
                )
            assertTrue(
                "Expected BackupInvalidFormatException for iv_b64='$invalidB64'",
                badIvResult.exceptionOrNull() is BackupInvalidFormatException,
            )
        }
    }

    @Test
    fun `whitespace-padded salt_b64 and iv_b64 in encrypted header decode cleanly`() {
        val payload = samplePayload()
        val salt = ByteArray(BackupArchiveCodec.SALT_BYTES) { (it * 3 + 1).toByte() }
        val iv = ByteArray(BackupArchiveCodec.IV_BYTES) { (it * 5 + 2).toByte() }
        val kdfIterations = 2_000
        val passphrase = "whitespace-header-pass"

        val jsonCodec = Json { encodeDefaults = true }
        val normalizedPayload =
            payload.copy(
                schemaVersion = BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION,
                settings = payload.settings.normalized(),
            )
        val zipOut = ByteArrayOutputStream()
        ZipOutputStream(zipOut).use { zos ->
            zos.putNextEntry(ZipEntry(BackupArchiveCodec.PAYLOAD_ENTRY_NAME))
            zos.write(jsonCodec.encodeToString(normalizedPayload).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        val zipBytes = zipOut.toByteArray()

        val header =
            BackupEnvelopeHeader(
                schemaVersion = BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION,
                encrypted = true,
                cipher = BackupArchiveCodec.CIPHER_TRANSFORMATION,
                kdf = BackupArchiveCodec.KDF_ALGORITHM,
                kdfIterations = kdfIterations,
                saltB64 = "  ${Base64.encode(salt)}\n",
                ivB64 = "\t${Base64.encode(iv)}  ",
                createdAt = normalizedPayload.createdAt,
                appVersion = normalizedPayload.appVersion,
            )
        val headerBytes = jsonCodec.encodeToString(header).toByteArray(Charsets.UTF_8)
        val prefixAndHeader =
            ByteBuffer
                .allocate(4 + 4 + headerBytes.size)
                .order(ByteOrder.BIG_ENDIAN)
                .put("ETBK".toByteArray(Charsets.US_ASCII))
                .putInt(headerBytes.size)
                .put(headerBytes)
                .array()

        val keyBytes =
            BackupArchiveCodec.deriveKeyPbkdf2HmacSha256(
                passphrase = passphrase.toCharArray(),
                salt = salt,
                iterations = kdfIterations,
                keyLengthBytes = BackupArchiveCodec.AES_KEY_BYTES,
            )
        val cipher = Cipher.getInstance(BackupArchiveCodec.CIPHER_TRANSFORMATION)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(keyBytes, "AES"),
            GCMParameterSpec(BackupArchiveCodec.GCM_TAG_BITS, iv),
        )
        cipher.updateAAD(prefixAndHeader)
        val ciphertext = cipher.doFinal(zipBytes)

        val archiveBytes = ByteArray(prefixAndHeader.size + ciphertext.size)
        System.arraycopy(prefixAndHeader, 0, archiveBytes, 0, prefixAndHeader.size)
        System.arraycopy(ciphertext, 0, archiveBytes, prefixAndHeader.size, ciphertext.size)

        val (decodedHeader, decodedPayload) =
            BackupArchiveCodec.decode(archiveBytes, passphrase.toCharArray()).getOrThrow()
        assertTrue(decodedHeader.encrypted)
        assertEquals(2, decodedPayload.networks.size)
        assertEquals("super-secret-mesh-token-98765", decodedPayload.networks[0].config.networkSecret)
        assertEquals(normalizedPayload.settings, decodedPayload.settings)
    }
}
