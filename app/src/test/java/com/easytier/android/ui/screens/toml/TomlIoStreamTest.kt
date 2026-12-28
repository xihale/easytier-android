package com.easytier.android.ui.screens.toml

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.os.StrictMode
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TomlIoStreamTest {
    private fun newBackgroundDispatcher(name: String) =
        Executors
            .newSingleThreadExecutor { runnable ->
                Thread(runnable, name).apply { isDaemon = true }
            }.asCoroutineDispatcher()

    @Test
    fun writeBytesToStreamRunsOnInjectedDispatcherAndWritesUtf8() =
        runBlocking {
            val callerThread = Thread.currentThread().name
            val workerThread = AtomicReference<String>()
            val dispatcher = newBackgroundDispatcher("toml-write-worker")
            try {
                val content = "# 中文注释\n[network_identity]\nnetwork_name = \"office-mesh\"\n"
                val output = ByteArrayOutputStream()

                val result =
                    writeBytesToStream(
                        bytes = content.toByteArray(Charsets.UTF_8),
                        nullStreamErrorMessage = "Cannot write",
                        dispatcher = dispatcher,
                    ) {
                        workerThread.set(Thread.currentThread().name)
                        output
                    }

                assertTrue(result.isSuccess)
                assertTrue(
                    "Expected worker thread prefix 'toml-write-worker', got '${workerThread.get()}'",
                    workerThread.get()?.startsWith("toml-write-worker") == true,
                )
                assertNotEquals(callerThread, workerThread.get())
                assertEquals(content, output.toString(Charsets.UTF_8.name()))
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun readImportFileFromStreamRunsOnInjectedDispatcherAndRoundTripsUtf8() =
        runBlocking {
            val callerThread = Thread.currentThread().name
            val workerThread = AtomicReference<String>()
            val dispatcher = newBackgroundDispatcher("toml-read-worker")
            try {
                val content = "# 配置导出\n[network_identity]\nnetwork_name = \"测试网络\"\n"
                val output = ByteArrayOutputStream()

                val writeResult =
                    writeBytesToStream(
                        bytes = content.toByteArray(Charsets.UTF_8),
                        nullStreamErrorMessage = "Cannot write",
                        dispatcher = dispatcher,
                    ) { output }
                assertTrue(writeResult.isSuccess)

                val readResult =
                    readImportFileFromStream(dispatcher = dispatcher) {
                        workerThread.set(Thread.currentThread().name)
                        ByteArrayInputStream(output.toByteArray())
                    }

                assertTrue(readResult.isSuccess)
                assertTrue(
                    "Expected worker thread prefix 'toml-read-worker', got '${workerThread.get()}'",
                    workerThread.get()?.startsWith("toml-read-worker") == true,
                )
                assertNotEquals(callerThread, workerThread.get())
                assertEquals(OpenedImportFile.SingleToml(content), readResult.getOrNull())
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun writeBytesToStreamFailsWhenStreamIsNull() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-write-null")
            try {
                val result =
                    writeBytesToStream(
                        bytes = "network_name = \"test\"".toByteArray(Charsets.UTF_8),
                        nullStreamErrorMessage = "Cannot write to selected location",
                        dispatcher = dispatcher,
                    ) { null }

                assertTrue(result.isFailure)
                assertEquals("Cannot write to selected location", result.exceptionOrNull()?.message)
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun readImportFileFromStreamReturnsNullTextWhenStreamIsNull() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-read-null")
            try {
                val result = readImportFileFromStream(dispatcher = dispatcher) { null }

                assertTrue(result.isSuccess)
                assertEquals(OpenedImportFile.SingleToml(null), result.getOrNull())
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun readImportFileFromStreamAcceptsExactLimitAndRejectsOversizedInput() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-read-limit")
            try {
                val exactBytes = ByteArray(MAX_IMPORT_TOML_BYTES) { 'a'.code.toByte() }
                val exactResult =
                    readImportFileFromStream(dispatcher = dispatcher) {
                        ByteArrayInputStream(exactBytes)
                    }
                assertTrue(exactResult.isSuccess)
                val exactToml = exactResult.getOrNull() as? OpenedImportFile.SingleToml
                assertEquals(MAX_IMPORT_TOML_BYTES, exactToml?.content?.length)

                val readCalls = AtomicInteger(0)
                val oversizedStream =
                    object : InputStream() {
                        private var remaining = MAX_IMPORT_TOML_BYTES + 65_536

                        override fun read(): Int = if (remaining-- > 0) 'x'.code else -1

                        override fun read(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ): Int {
                            readCalls.incrementAndGet()
                            if (remaining <= 0) return -1
                            val toRead = minOf(len, remaining)
                            b.fill('x'.code.toByte(), off, off + toRead)
                            remaining -= toRead
                            return toRead
                        }
                    }

                val oversizedResult = readImportFileFromStream(dispatcher = dispatcher) { oversizedStream }
                assertTrue(oversizedResult.isFailure)
                assertTrue(
                    "Expected size limit error message, got: ${oversizedResult.exceptionOrNull()?.message}",
                    oversizedResult.exceptionOrNull()?.message?.contains(MAX_IMPORT_TOML_BYTES.toString()) == true,
                )
                // Verify reading stopped promptly once limit was exceeded rather than draining the whole stream.
                assertTrue(readCalls.get() <= (MAX_IMPORT_TOML_BYTES / DEFAULT_BUFFER_SIZE) + 2)
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun writeBytesToStreamPropagatesCancellationException() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-write-cancel")
            try {
                try {
                    writeBytesToStream(
                        bytes = "network_name = \"test\"".toByteArray(Charsets.UTF_8),
                        nullStreamErrorMessage = "Cannot write",
                        dispatcher = dispatcher,
                    ) {
                        throw CancellationException("write cancelled")
                    }
                    fail("Expected CancellationException to be propagated")
                } catch (e: CancellationException) {
                    assertEquals("write cancelled", e.message)
                }
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun readImportFileFromStreamPropagatesCancellationException() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-read-cancel")
            try {
                try {
                    readImportFileFromStream(dispatcher = dispatcher) {
                        throw CancellationException("read cancelled")
                    }
                    fail("Expected CancellationException to be propagated")
                } catch (e: CancellationException) {
                    assertEquals("read cancelled", e.message)
                }
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun readImportFileFromStreamCancelsInFlightChunkedRead() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-read-inflight-cancel")
            try {
                val firstChunkRead = CountDownLatch(1)
                val allowSecondChunk = CountDownLatch(1)
                val completedNormally = AtomicReference<Boolean>(false)

                val job =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        readImportFileFromStream(dispatcher = dispatcher) {
                            object : InputStream() {
                                private var chunks = 0

                                override fun read(): Int = 'a'.code

                                override fun read(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ): Int {
                                    chunks++
                                    if (chunks == 1) {
                                        b[off] = 'a'.code.toByte()
                                        firstChunkRead.countDown()
                                        return 1
                                    }
                                    allowSecondChunk.await(5, TimeUnit.SECONDS)
                                    b[off] = 'b'.code.toByte()
                                    return 1
                                }
                            }
                        }
                        completedNormally.set(true)
                    }

                assertTrue(firstChunkRead.await(5, TimeUnit.SECONDS))
                job.cancel()
                allowSecondChunk.countDown()
                job.join()

                assertTrue(job.isCancelled)
                assertEquals(false, completedNormally.get())
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun blockingStreamsDoNotBlockCallerThread() {
        val blockingDelayMs = 250L
        val callerDispatcher = newBackgroundDispatcher("fake-main-thread")
        val ioDispatcher = newBackgroundDispatcher("toml-io-worker")
        val scope = CoroutineScope(callerDispatcher)
        try {
            val writeDone = CountDownLatch(1)
            val readDone = CountDownLatch(1)
            val writeReturnElapsedMs = AtomicReference<Long>()
            val readReturnElapsedMs = AtomicReference<Long>()

            val launchFinished = CountDownLatch(2)

            // Simulate main-thread callback launching writeBytesToStream
            scope.launch {
                val startNs = System.nanoTime()
                launch {
                    val result =
                        writeBytesToStream(
                            bytes = "network_name = \"slow-cloud\"".toByteArray(Charsets.UTF_8),
                            nullStreamErrorMessage = "Cannot write",
                            dispatcher = ioDispatcher,
                        ) {
                            object : OutputStream() {
                                override fun write(b: Int) {
                                    Thread.sleep(blockingDelayMs)
                                }

                                override fun write(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ) {
                                    Thread.sleep(blockingDelayMs)
                                }
                            }
                        }
                    assertTrue(result.isSuccess)
                    writeDone.countDown()
                }
                writeReturnElapsedMs.set((System.nanoTime() - startNs) / 1_000_000L)
                launchFinished.countDown()
            }

            // Simulate main-thread callback launching readImportFileFromStream
            scope.launch {
                val startNs = System.nanoTime()
                launch {
                    val result =
                        readImportFileFromStream(dispatcher = ioDispatcher) {
                            Thread.sleep(blockingDelayMs)
                            ByteArrayInputStream("network_name = \"slow-cloud\"".toByteArray(Charsets.UTF_8))
                        }
                    assertTrue(result.isSuccess)
                    assertEquals(OpenedImportFile.SingleToml("network_name = \"slow-cloud\""), result.getOrNull())
                    readDone.countDown()
                }
                readReturnElapsedMs.set((System.nanoTime() - startNs) / 1_000_000L)
                launchFinished.countDown()
            }

            assertTrue("Caller callbacks did not return in time", launchFinished.await(5, TimeUnit.SECONDS))
            assertTrue(
                "Expected write callback to return in < 5ms on caller thread, took ${writeReturnElapsedMs.get()}ms",
                writeReturnElapsedMs.get() < 5L,
            )
            assertTrue(
                "Expected read callback to return in < 5ms on caller thread, took ${readReturnElapsedMs.get()}ms",
                readReturnElapsedMs.get() < 5L,
            )
            assertTrue("Background write did not complete", writeDone.await(5, TimeUnit.SECONDS))
            assertTrue("Background read did not complete", readDone.await(5, TimeUnit.SECONDS))
        } finally {
            scope.cancel()
            callerDispatcher.close()
            ioDispatcher.close()
        }
    }

    @Test
    fun queryImportMetadataAndDisplayNameRunOnInjectedDispatcherWithoutStrictModeViolations() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val callerThread = Thread.currentThread().name
            val getTypeThread = AtomicReference<String>()
            val queryThread = AtomicReference<String>()
            val authority = "com.easytier.android.test.metadata"
            val provider =
                object : ContentProvider() {
                    override fun onCreate(): Boolean = true

                    override fun query(
                        uri: Uri,
                        projection: Array<out String>?,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                        sortOrder: String?,
                    ): Cursor? {
                        queryThread.set(Thread.currentThread().name)
                        assertNotEquals(Looper.getMainLooper().thread, Thread.currentThread())
                        return if (uri.lastPathSegment == "null-cursor.toml") {
                            null
                        } else {
                            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                                addRow(arrayOf("office-mesh.toml"))
                            }
                        }
                    }

                    override fun getType(uri: Uri): String {
                        getTypeThread.set(Thread.currentThread().name)
                        assertNotEquals(Looper.getMainLooper().thread, Thread.currentThread())
                        return "application/toml"
                    }

                    override fun insert(
                        uri: Uri,
                        values: ContentValues?,
                    ): Uri? = null

                    override fun delete(
                        uri: Uri,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                    ): Int = 0

                    override fun update(
                        uri: Uri,
                        values: ContentValues?,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                    ): Int = 0
                }
            ShadowContentResolver.registerProviderInternal(authority, provider)

            val dispatcher = newBackgroundDispatcher("toml-metadata-worker")
            val previousPolicy = StrictMode.getThreadPolicy()
            try {
                StrictMode.setThreadPolicy(
                    StrictMode.ThreadPolicy
                        .Builder()
                        .detectAll()
                        .penaltyDeath()
                        .build(),
                )
                val uri = Uri.parse("content://$authority/documents/123")
                val (mimeType, displayName) = queryImportMetadata(context, uri, dispatcher = dispatcher)

                assertEquals("application/toml", mimeType)
                assertEquals("office-mesh.toml", displayName)
                assertTrue(
                    "Expected getType worker prefix 'toml-metadata-worker', got '${getTypeThread.get()}'",
                    getTypeThread.get()?.startsWith("toml-metadata-worker") == true,
                )
                assertTrue(
                    "Expected query worker prefix 'toml-metadata-worker', got '${queryThread.get()}'",
                    queryThread.get()?.startsWith("toml-metadata-worker") == true,
                )
                assertNotEquals(callerThread, getTypeThread.get())
                assertNotEquals(callerThread, queryThread.get())

                // Null cursor falls back safely to uri.lastPathSegment
                val nullCursorUri = Uri.parse("content://$authority/documents/null-cursor.toml")
                val fallbackName = queryDisplayName(context, nullCursorUri, dispatcher = dispatcher)
                assertEquals("null-cursor.toml", fallbackName)
            } finally {
                StrictMode.setThreadPolicy(previousPolicy)
                dispatcher.close()
            }
        }

    @Test
    fun prepareZipShareIntentRunsFileProviderOnInjectedDispatcherWithoutStrictModeViolations() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val callerThread = Thread.currentThread().name
            val uriLookupThread = AtomicReference<String>()
            val dispatcher = newBackgroundDispatcher("toml-zip-share-worker")
            val previousPolicy = StrictMode.getThreadPolicy()
            try {
                StrictMode.setThreadPolicy(
                    StrictMode.ThreadPolicy
                        .Builder()
                        .detectAll()
                        .penaltyDeath()
                        .build(),
                )
                val result =
                    prepareZipShareIntent(
                        context = context,
                        bytes = byteArrayOf(0x50, 0x4B, 0x05, 0x06),
                        fileName = "networks.zip",
                        dispatcher = dispatcher,
                        uriProvider = { ctx, authority, file ->
                            uriLookupThread.set(Thread.currentThread().name)
                            assertNotEquals(Looper.getMainLooper().thread, Thread.currentThread())
                            assertEquals("${ctx.packageName}.fileprovider", authority)
                            assertTrue(file.exists())
                            assertEquals(ZIP_EXPORT_CACHE_DIR, file.parentFile?.name)
                            assertTrue(file.canonicalPath.startsWith(ctx.cacheDir.canonicalPath))
                            Uri.parse("content://$authority/$ZIP_EXPORT_CACHE_DIR/${file.name}")
                        },
                    )

                assertTrue(
                    "Expected success, got: ${result.exceptionOrNull()?.stackTraceToString()}",
                    result.isSuccess,
                )
                val intent = result.getOrThrow()
                assertTrue(
                    "Expected worker thread prefix 'toml-zip-share-worker', got '${uriLookupThread.get()}'",
                    uriLookupThread.get()?.startsWith("toml-zip-share-worker") == true,
                )
                assertNotEquals(callerThread, uriLookupThread.get())
                assertEquals(Intent.ACTION_SEND, intent.action)
                assertEquals("application/zip", intent.type)
                assertEquals("networks.zip", intent.getStringExtra(Intent.EXTRA_SUBJECT))
                @Suppress("DEPRECATION")
                val streamUri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                assertNotNull(streamUri)
                assertEquals("content", streamUri?.scheme)
                assertTrue((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

                val errResult =
                    prepareZipShareIntent(
                        context = context,
                        bytes = byteArrayOf(1, 2, 3),
                        fileName = "networks.zip",
                        dispatcher = dispatcher,
                        uriProvider = { _, _, _ -> throw IllegalArgumentException("invalid path") },
                    )
                assertTrue(errResult.isFailure)
                assertTrue(errResult.exceptionOrNull() is IllegalArgumentException)

                try {
                    prepareZipShareIntent(
                        context = context,
                        bytes = byteArrayOf(1, 2, 3),
                        fileName = "networks.zip",
                        dispatcher = dispatcher,
                        uriProvider = { _, _, _ -> throw CancellationException("zip share cancelled") },
                    )
                    fail("Expected CancellationException to be propagated")
                } catch (e: CancellationException) {
                    assertEquals("zip share cancelled", e.message)
                }
            } finally {
                StrictMode.setThreadPolicy(previousPolicy)
                dispatcher.close()
            }
        }

    @Test
    fun prepareQrPngShareIntentRunsFileProviderOnInjectedDispatcherWithoutStrictModeViolations() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val callerThread = Thread.currentThread().name
            val uriLookupThread = AtomicReference<String>()
            val dispatcher = newBackgroundDispatcher("toml-qr-share-worker")
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            val previousPolicy = StrictMode.getThreadPolicy()
            try {
                StrictMode.setThreadPolicy(
                    StrictMode.ThreadPolicy
                        .Builder()
                        .detectAll()
                        .penaltyDeath()
                        .build(),
                )
                val result =
                    prepareQrPngShareIntent(
                        context = context,
                        bitmap = bitmap,
                        fileName = "office-mesh.png",
                        dispatcher = dispatcher,
                        uriProvider = { ctx, authority, file ->
                            uriLookupThread.set(Thread.currentThread().name)
                            assertNotEquals(Looper.getMainLooper().thread, Thread.currentThread())
                            assertEquals("${ctx.packageName}.fileprovider", authority)
                            assertTrue(file.exists())
                            assertEquals("qr_exports", file.parentFile?.name)
                            assertTrue(file.canonicalPath.startsWith(ctx.cacheDir.canonicalPath))
                            Uri.parse("content://$authority/qr_exports/${file.name}")
                        },
                    )

                assertTrue(
                    "Expected success, got: ${result.exceptionOrNull()?.stackTraceToString()}",
                    result.isSuccess,
                )
                val intent = result.getOrThrow()
                assertTrue(
                    "Expected worker thread prefix 'toml-qr-share-worker', got '${uriLookupThread.get()}'",
                    uriLookupThread.get()?.startsWith("toml-qr-share-worker") == true,
                )
                assertNotEquals(callerThread, uriLookupThread.get())
                assertEquals(Intent.ACTION_SEND, intent.action)
                assertEquals("image/png", intent.type)
                assertEquals("office-mesh.png", intent.getStringExtra(Intent.EXTRA_SUBJECT))
                @Suppress("DEPRECATION")
                val streamUri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                assertNotNull(streamUri)
                assertEquals("content", streamUri?.scheme)
                assertTrue((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

                val errResult =
                    prepareQrPngShareIntent(
                        context = context,
                        bitmap = bitmap,
                        fileName = "office-mesh.png",
                        dispatcher = dispatcher,
                        uriProvider = { _, _, _ -> throw IllegalArgumentException("invalid path") },
                    )
                assertTrue(errResult.isFailure)
                assertTrue(errResult.exceptionOrNull() is IllegalArgumentException)

                try {
                    prepareQrPngShareIntent(
                        context = context,
                        bitmap = bitmap,
                        fileName = "office-mesh.png",
                        dispatcher = dispatcher,
                        uriProvider = { _, _, _ -> throw CancellationException("qr share cancelled") },
                    )
                    fail("Expected CancellationException to be propagated")
                } catch (e: CancellationException) {
                    assertEquals("qr share cancelled", e.message)
                }
            } finally {
                StrictMode.setThreadPolicy(previousPolicy)
                bitmap.recycle()
                dispatcher.close()
            }
        }
}
