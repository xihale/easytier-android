package com.easytier.android.core.backup

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Codec for EasyTier `.etbackup` full-app backup archives.
 *
 * Container layout:
 * - 4 bytes: ASCII magic `ETBK`
 * - 4 bytes: big-endian uint32 header length (bounded to [MAX_HEADER_BYTES])
 * - N bytes: UTF-8 JSON [BackupEnvelopeHeader]
 * - Remaining bytes: payload (either AES-256-GCM ciphertext+tag with the prefix+header
 *   authenticated as GCM AAD, or plaintext ZIP bytes when unencrypted).
 *
 * The inner ZIP contains [PAYLOAD_ENTRY_NAME] (`backup.json`) and is decoded with
 * strict zip-slip checks and bounded uncompressed memory limits ([MAX_ENTRY_BYTES] per
 * entry, [MAX_TOTAL_UNCOMPRESSED_BYTES] total).
 */
object BackupArchiveCodec {
    private val MAGIC = byteArrayOf('E'.code.toByte(), 'T'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())

    const val FILE_EXTENSION = ".etbackup"
    const val PAYLOAD_ENTRY_NAME = "backup.json"
    const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"

    const val AES_KEY_BITS = 256
    const val AES_KEY_BYTES = AES_KEY_BITS / 8
    const val SALT_BYTES = 16 // 128-bit random salt
    const val IV_BYTES = 12 // 96-bit random GCM IV
    const val GCM_TAG_BITS = 128

    const val DEFAULT_KDF_ITERATIONS = 120_000
    const val MIN_KDF_ITERATIONS = 1_000
    const val MAX_KDF_ITERATIONS = 2_000_000

    const val MAX_HEADER_BYTES = 16 * 1024 // 16 KiB
    const val MAX_ENTRY_BYTES = 1024 * 1024 // 1 MiB
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 10 * 1024 * 1024 // 10 MiB
    const val MAX_ARCHIVE_BYTES = 12 * 1024 * 1024 // 12 MiB
    const val MAX_ZIP_ENTRIES = 16

    private val secureRandom = SecureRandom()

    private val JSON =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    fun suggestedBackupFileName(nowMillis: Long = System.currentTimeMillis()): String {
        val formatter = SimpleDateFormat("yyyyMMdd", Locale.US)
        return "easytier-backup-${formatter.format(Date(nowMillis))}$FILE_EXTENSION"
    }

    /**
     * Reads up to [maxBytes] from [inputStream], rejecting oversized streams cleanly.
     */
    fun readBoundedArchiveBytes(
        inputStream: InputStream,
        maxBytes: Int = MAX_ARCHIVE_BYTES,
    ): ByteArray {
        require(maxBytes > 0) { "maxBytes must be positive" }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0
        while (true) {
            val read = inputStream.read(buffer)
            if (read == -1) break
            if (read > maxBytes - total) {
                throw BackupLimitExceededException("Backup archive exceeds maximum size of $maxBytes bytes")
            }
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    /**
     * Encodes [payload] into a `.etbackup` archive.
     *
     * When [passphrase] is non-null, encrypts the ZIP payload with AES-256-GCM using a key
     * derived via PBKDF2-HMAC-SHA256. The caller's [passphrase] `CharArray` is zeroed out
     * in a `finally` block.
     */
    fun encode(
        payload: BackupPayload,
        passphrase: CharArray?,
        kdfIterations: Int = DEFAULT_KDF_ITERATIONS,
    ): ByteArray {
        if (passphrase != null) {
            require(passphrase.isNotEmpty()) { "Passphrase must not be empty for encrypted backup" }
            require(kdfIterations in MIN_KDF_ITERATIONS..MAX_KDF_ITERATIONS) {
                "KDF iterations out of bounds: $kdfIterations"
            }
        }
        try {
            val normalizedPayload =
                payload.copy(
                    schemaVersion = BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION,
                    settings = payload.settings.normalized(),
                )
            val jsonBytes = JSON.encodeToString(normalizedPayload).toByteArray(Charsets.UTF_8)
            val zipBytes = compressSingleEntryZip(PAYLOAD_ENTRY_NAME, jsonBytes)

            val header: BackupEnvelopeHeader
            val salt: ByteArray?
            val iv: ByteArray?

            if (passphrase != null) {
                salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
                iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
                header =
                    BackupEnvelopeHeader(
                        schemaVersion = BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION,
                        encrypted = true,
                        cipher = CIPHER_TRANSFORMATION,
                        kdf = KDF_ALGORITHM,
                        kdfIterations = kdfIterations,
                        saltB64 = encodeBase64(salt),
                        ivB64 = encodeBase64(iv),
                        createdAt = normalizedPayload.createdAt,
                        appVersion = normalizedPayload.appVersion,
                    )
            } else {
                salt = null
                iv = null
                header =
                    BackupEnvelopeHeader(
                        schemaVersion = BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION,
                        encrypted = false,
                        createdAt = normalizedPayload.createdAt,
                        appVersion = normalizedPayload.appVersion,
                    )
            }

            val headerBytes = JSON.encodeToString(header).toByteArray(Charsets.UTF_8)
            val prefixAndHeader = buildPrefixAndHeader(headerBytes)

            val bodyBytes =
                if (passphrase != null && salt != null && iv != null) {
                    val keyBytes = deriveKeyPbkdf2HmacSha256(passphrase, salt, kdfIterations, AES_KEY_BYTES)
                    try {
                        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                        val keySpec = SecretKeySpec(keyBytes, "AES")
                        val gcmSpec = GCMParameterSpec(GCM_TAG_BITS, iv)
                        cipher.init(Cipher.ENCRYPT_MODE, keySpec, gcmSpec)
                        cipher.updateAAD(prefixAndHeader)
                        cipher.doFinal(zipBytes)
                    } finally {
                        Arrays.fill(keyBytes, 0.toByte())
                    }
                } else {
                    zipBytes
                }

            val out = ByteArrayOutputStream(prefixAndHeader.size + bodyBytes.size)
            out.write(prefixAndHeader)
            out.write(bodyBytes)
            return out.toByteArray()
        } finally {
            if (passphrase != null) {
                Arrays.fill(passphrase, '\u0000')
            }
        }
    }

    /**
     * Parses and validates the archive envelope header without decrypting the payload.
     */
    fun inspect(archiveBytes: ByteArray): Result<BackupInspection> =
        runCatching {
            val parsed = parseEnvelope(archiveBytes)
            BackupInspection(header = parsed.header, rawBytes = archiveBytes)
        }

    /**
     * Decrypts (when encrypted), decompresses, and validates a `.etbackup` archive.
     *
     * Always zeroes out [passphrase] in a `finally` block.
     */
    fun decode(
        archiveBytes: ByteArray,
        passphrase: CharArray? = null,
        maxEntryBytes: Int = MAX_ENTRY_BYTES,
        maxTotalBytes: Int = MAX_TOTAL_UNCOMPRESSED_BYTES,
    ): Result<Pair<BackupEnvelopeHeader, BackupPayload>> =
        try {
            runCatching {
                val envelope = parseEnvelope(archiveBytes)
                val header = envelope.header

                val zipBytes =
                    if (header.encrypted) {
                        if (passphrase == null || passphrase.isEmpty()) {
                            throw BackupAuthFailedException("Passphrase is required to decrypt this backup")
                        }
                        decryptBody(
                            header = header,
                            aad = envelope.prefixAndHeader,
                            ciphertext = envelope.bodyBytes,
                            passphrase = passphrase,
                        )
                    } else {
                        envelope.bodyBytes
                    }

                val payloadJson =
                    extractPayloadJsonFromZip(
                        zipBytes = zipBytes,
                        maxEntryBytes = maxEntryBytes,
                        maxTotalBytes = maxTotalBytes,
                    )

                val payload =
                    try {
                        JSON.decodeFromString<BackupPayload>(payloadJson)
                    } catch (e: Exception) {
                        throw BackupInvalidFormatException("Invalid backup payload JSON", e)
                    }

                if (payload.schemaVersion < 1 || payload.schemaVersion > BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION) {
                    throw BackupVersionUnsupportedException(payload.schemaVersion)
                }

                header to payload.copy(settings = payload.settings.normalized())
            }
        } finally {
            if (passphrase != null) {
                Arrays.fill(passphrase, '\u0000')
            }
        }

    private data class ParsedEnvelope(
        val header: BackupEnvelopeHeader,
        val prefixAndHeader: ByteArray,
        val bodyBytes: ByteArray,
    )

    private fun parseEnvelope(archiveBytes: ByteArray): ParsedEnvelope {
        if (archiveBytes.size > MAX_ARCHIVE_BYTES) {
            throw BackupLimitExceededException("Backup archive exceeds maximum size of $MAX_ARCHIVE_BYTES bytes")
        }
        val minSize = MAGIC.size + 4
        if (archiveBytes.size < minSize) {
            throw BackupInvalidFormatException("Backup archive is truncated or invalid")
        }
        for (i in MAGIC.indices) {
            if (archiveBytes[i] != MAGIC[i]) {
                throw BackupInvalidFormatException("Not a valid EasyTier backup archive")
            }
        }
        val headerLength =
            ByteBuffer
                .wrap(archiveBytes, MAGIC.size, 4)
                .order(ByteOrder.BIG_ENDIAN)
                .int
        if (headerLength <= 0 || headerLength > MAX_HEADER_BYTES) {
            throw BackupInvalidFormatException("Invalid backup header length: $headerLength")
        }
        val bodyOffset = minSize + headerLength
        if (bodyOffset >= archiveBytes.size) {
            throw BackupInvalidFormatException("Backup archive is truncated")
        }

        val headerBytes = archiveBytes.copyOfRange(minSize, bodyOffset)
        val header =
            try {
                JSON.decodeFromString<BackupEnvelopeHeader>(headerBytes.toString(Charsets.UTF_8))
            } catch (e: Exception) {
                throw BackupInvalidFormatException("Invalid backup header JSON", e)
            }

        if (header.schemaVersion < 1 || header.schemaVersion > BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION) {
            throw BackupVersionUnsupportedException(header.schemaVersion)
        }

        if (header.encrypted) {
            if (header.cipher != CIPHER_TRANSFORMATION) {
                throw BackupInvalidFormatException("Unsupported backup cipher: ${header.cipher}")
            }
            if (header.kdf != KDF_ALGORITHM) {
                throw BackupInvalidFormatException("Unsupported backup KDF: ${header.kdf}")
            }
            val iterations = header.kdfIterations
            if (iterations == null || iterations !in MIN_KDF_ITERATIONS..MAX_KDF_ITERATIONS) {
                throw BackupInvalidFormatException("Invalid backup KDF iteration count: $iterations")
            }
            if (header.saltB64.isNullOrBlank() || header.ivB64.isNullOrBlank()) {
                throw BackupInvalidFormatException("Missing salt or IV in encrypted backup header")
            }
        }

        val prefixAndHeader = archiveBytes.copyOfRange(0, bodyOffset)
        val bodyBytes = archiveBytes.copyOfRange(bodyOffset, archiveBytes.size)
        return ParsedEnvelope(
            header = header,
            prefixAndHeader = prefixAndHeader,
            bodyBytes = bodyBytes,
        )
    }

    private fun decryptBody(
        header: BackupEnvelopeHeader,
        aad: ByteArray,
        ciphertext: ByteArray,
        passphrase: CharArray,
    ): ByteArray {
        val salt = decodeBase64(header.saltB64!!)
        val iv = decodeBase64(header.ivB64!!)
        if (salt.size != SALT_BYTES || iv.size != IV_BYTES) {
            throw BackupInvalidFormatException("Invalid salt or IV size in backup header")
        }
        if (ciphertext.size < GCM_TAG_BITS / 8) {
            throw BackupInvalidFormatException("Encrypted backup payload is truncated")
        }
        val iterations = header.kdfIterations!!
        val keyBytes = deriveKeyPbkdf2HmacSha256(passphrase, salt, iterations, AES_KEY_BYTES)
        return try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            val keySpec = SecretKeySpec(keyBytes, "AES")
            val gcmSpec = GCMParameterSpec(GCM_TAG_BITS, iv)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, gcmSpec)
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (e: AEADBadTagException) {
            throw BackupAuthFailedException("Incorrect passphrase or tampered backup archive", e)
        } catch (e: GeneralSecurityException) {
            throw BackupAuthFailedException("Failed to decrypt backup archive", e)
        } finally {
            Arrays.fill(keyBytes, 0.toByte())
        }
    }

    private fun buildPrefixAndHeader(headerBytes: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocate(MAGIC.size + 4 + headerBytes.size).order(ByteOrder.BIG_ENDIAN)
        buffer.put(MAGIC)
        buffer.putInt(headerBytes.size)
        buffer.put(headerBytes)
        return buffer.array()
    }

    private fun compressSingleEntryZip(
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

    internal fun extractPayloadJsonFromZip(
        zipBytes: ByteArray,
        maxEntryBytes: Int = MAX_ENTRY_BYTES,
        maxTotalBytes: Int = MAX_TOTAL_UNCOMPRESSED_BYTES,
    ): String {
        require(maxEntryBytes > 0) { "maxEntryBytes must be positive" }
        require(maxTotalBytes > 0) { "maxTotalBytes must be positive" }

        var entryCount = 0
        var totalBytesRead = 0
        var payloadJson: String? = null

        try {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    try {
                        entryCount++
                        if (entryCount > MAX_ZIP_ENTRIES) {
                            throw BackupLimitExceededException("Backup archive exceeds maximum entry limit")
                        }
                        val rawName = entry.name
                        validateEntryName(rawName)
                        if (entry.isDirectory || rawName.endsWith("/")) {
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
                        if (rawName == PAYLOAD_ENTRY_NAME) {
                            payloadJson = bytes.toString(Charsets.UTF_8)
                        }
                    } finally {
                        zis.closeEntry()
                    }
                }
            }
        } catch (e: BackupArchiveException) {
            throw e
        } catch (e: Exception) {
            throw BackupInvalidFormatException("Invalid or corrupted backup ZIP payload", e)
        }

        return payloadJson ?: throw BackupInvalidFormatException("Backup archive is missing $PAYLOAD_ENTRY_NAME")
    }

    private fun validateEntryName(rawName: String) {
        if (rawName.isBlank()) {
            throw BackupSecurityException("Backup ZIP entry has an empty name")
        }
        if (rawName.startsWith("/") || rawName.startsWith("\\")) {
            throw BackupSecurityException("Backup ZIP entry path must be relative: $rawName")
        }
        if (rawName.contains("..") || rawName.contains("\\") || rawName.contains('\u0000')) {
            throw BackupSecurityException("Unsafe backup ZIP entry path rejected: $rawName")
        }
        var depth = 0
        for (segment in rawName.split('/')) {
            if (segment.isEmpty() || segment == ".") {
                continue
            }
            if (segment == "..") {
                depth--
                if (depth < 0) {
                    throw BackupSecurityException("Backup ZIP entry resolves outside archive root: $rawName")
                }
                continue
            }
            if (isWindowsDrivePrefix(segment)) {
                throw BackupSecurityException("Backup ZIP entry path must be relative: $rawName")
            }
            depth++
        }
    }

    private fun isWindowsDrivePrefix(segment: String): Boolean =
        segment.length >= 2 &&
            segment[1] == ':' &&
            (segment[0] in 'A'..'Z' || segment[0] in 'a'..'z')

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
                throw BackupLimitExceededException(
                    "Backup entry '$entryName' exceeds maximum size of $maxEntryBytes bytes",
                )
            }
            if (read > remainingTotalBytes - entryRead) {
                throw BackupLimitExceededException(
                    "Backup archive exceeds maximum total uncompressed size of $maxTotalBytes bytes",
                )
            }
            out.write(buffer, 0, read)
            entryRead += read
        }
        return out.toByteArray()
    }

    /**
     * Derives a key using JCA `PBKDF2WithHmacSHA256`, falling back to RFC 2898
     * PBKDF2 over JCA `HmacSHA256` on Android API 24–25 where `PBKDF2WithHmacSHA256`
     * is not registered in `SecretKeyFactory`.
     */
    internal fun deriveKeyPbkdf2HmacSha256(
        passphrase: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int,
    ): ByteArray =
        try {
            val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
            val spec = PBEKeySpec(passphrase, salt, iterations, keyLengthBytes * 8)
            try {
                factory.generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        } catch (_: NoSuchAlgorithmException) {
            deriveKeyPbkdf2HmacSha256Fallback(passphrase, salt, iterations, keyLengthBytes)
        }

    internal fun deriveKeyPbkdf2HmacSha256Fallback(
        passphrase: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int,
    ): ByteArray {
        val passwordBytes = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(passphrase))
        val keyBytes = ByteArray(passwordBytes.remaining())
        passwordBytes.get(keyBytes)
        if (passwordBytes.hasArray()) {
            Arrays.fill(passwordBytes.array(), 0.toByte())
        }
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
            val hashLen = mac.macLength
            val blocks = (keyLengthBytes + hashLen - 1) / hashLen
            val output = ByteArray(blocks * hashLen)
            val intBlock = ByteArray(4)
            for (blockIndex in 1..blocks) {
                intBlock[0] = (blockIndex ushr 24).toByte()
                intBlock[1] = (blockIndex ushr 16).toByte()
                intBlock[2] = (blockIndex ushr 8).toByte()
                intBlock[3] = blockIndex.toByte()

                mac.update(salt)
                mac.update(intBlock)
                var u = mac.doFinal()
                val t = u.copyOf()
                for (i in 1 until iterations) {
                    u = mac.doFinal(u)
                    for (j in t.indices) {
                        t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                    }
                }
                System.arraycopy(t, 0, output, (blockIndex - 1) * hashLen, hashLen)
            }
            output.copyOf(keyLengthBytes)
        } finally {
            Arrays.fill(keyBytes, 0.toByte())
        }
    }

    private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val BASE64_DECODE_TABLE =
        IntArray(128) { -1 }.apply {
            for (i in BASE64_ALPHABET.indices) {
                this[BASE64_ALPHABET[i].code] = i
            }
        }

    internal fun encodeBase64(data: ByteArray): String {
        val sb = StringBuilder(((data.size + 2) / 3) * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(BASE64_ALPHABET[(triple ushr 18) and 0x3F])
            sb.append(BASE64_ALPHABET[(triple ushr 12) and 0x3F])
            sb.append(if (i + 1 < data.size) BASE64_ALPHABET[(triple ushr 6) and 0x3F] else '=')
            sb.append(if (i + 2 < data.size) BASE64_ALPHABET[triple and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    internal fun decodeBase64(input: String): ByteArray {
        val clean = input.trim()
        if (clean.isEmpty() || clean.length % 4 != 0) {
            throw BackupInvalidFormatException("Invalid Base64 encoding in backup header")
        }
        var padding = 0
        if (clean.endsWith("==")) {
            padding = 2
        } else if (clean.endsWith("=")) {
            padding = 1
        }
        val outLen = (clean.length / 4) * 3 - padding
        val out = ByteArray(outLen)
        var outIdx = 0
        var i = 0
        while (i < clean.length) {
            val c0 = decodeBase64Char(clean[i])
            val c1 = decodeBase64Char(clean[i + 1])
            val c2 = if (clean[i + 2] == '=') 0 else decodeBase64Char(clean[i + 2])
            val c3 = if (clean[i + 3] == '=') 0 else decodeBase64Char(clean[i + 3])
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            if (outIdx < outLen) out[outIdx++] = ((triple ushr 16) and 0xFF).toByte()
            if (outIdx < outLen) out[outIdx++] = ((triple ushr 8) and 0xFF).toByte()
            if (outIdx < outLen) out[outIdx++] = (triple and 0xFF).toByte()
            i += 4
        }
        return out
    }

    private fun decodeBase64Char(ch: Char): Int {
        val code = ch.code
        if (code >= BASE64_DECODE_TABLE.size || BASE64_DECODE_TABLE[code] < 0) {
            throw BackupInvalidFormatException("Invalid Base64 character in backup header")
        }
        return BASE64_DECODE_TABLE[code]
    }
}
