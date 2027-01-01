package com.easytier.android.util

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.StrictMode
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UriDisplayNameTest {
    private fun newBackgroundDispatcher(name: String) =
        Executors
            .newSingleThreadExecutor { runnable ->
                Thread(runnable, name).apply { isDaemon = true }
            }.asCoroutineDispatcher()

    @Test
    fun `queryOpenableDisplayName runs on injected dispatcher and falls back safely on errors`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val callerThread = Thread.currentThread().name
            val queryThread = AtomicReference<String>()
            val lastCursor = AtomicReference<Cursor?>()
            val authority = "com.easytier.android.test.util.displayname"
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
                        val cursor =
                            when (uri.lastPathSegment) {
                                "null-cursor.etbackup" -> {
                                    null
                                }

                                "empty-cursor.etbackup" -> {
                                    MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME))
                                }

                                "missing-column.etbackup" -> {
                                    MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply {
                                        addRow(arrayOf(1024L))
                                    }
                                }

                                "null-value.etbackup" -> {
                                    MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                                        addRow(arrayOf<Any?>(null))
                                    }
                                }

                                "blank-name.etbackup" -> {
                                    MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                                        addRow(arrayOf("   "))
                                    }
                                }

                                "security-error.etbackup" -> {
                                    throw SecurityException("permission denied")
                                }

                                "runtime-error.etbackup" -> {
                                    throw IllegalStateException("provider failure")
                                }

                                else -> {
                                    MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                                        addRow(arrayOf("my-mesh-backup.etbackup"))
                                    }
                                }
                            }
                        lastCursor.set(cursor)
                        return cursor
                    }

                    override fun getType(uri: Uri): String? = null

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

            val dispatcher = newBackgroundDispatcher("uri-display-name-worker")
            val previousPolicy = StrictMode.getThreadPolicy()
            try {
                StrictMode.setThreadPolicy(
                    StrictMode.ThreadPolicy
                        .Builder()
                        .detectAll()
                        .penaltyDeath()
                        .build(),
                )

                val resolver = context.contentResolver
                val validUri = Uri.parse("content://$authority/documents/123")
                val displayName = resolver.queryOpenableDisplayName(validUri, dispatcher = dispatcher)
                assertEquals("my-mesh-backup.etbackup", displayName)
                assertTrue(lastCursor.get()?.isClosed == true)
                assertTrue(
                    "Expected worker prefix 'uri-display-name-worker', got '${queryThread.get()}'",
                    queryThread.get()?.startsWith("uri-display-name-worker") == true,
                )
                assertNotEquals(callerThread, queryThread.get())

                assertEquals(
                    "null-cursor.etbackup",
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/null-cursor.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
                assertEquals(
                    "empty-cursor.etbackup",
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/empty-cursor.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
                assertTrue(lastCursor.get()?.isClosed == true)
                assertEquals(
                    "missing-column.etbackup",
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/missing-column.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
                assertTrue(lastCursor.get()?.isClosed == true)
                assertEquals(
                    "null-value.etbackup",
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/null-value.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
                assertTrue(lastCursor.get()?.isClosed == true)
                assertEquals(
                    "   ",
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/blank-name.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
                assertEquals(
                    "security-error.etbackup",
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/security-error.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
                assertEquals(
                    "runtime-error.etbackup",
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/runtime-error.etbackup"),
                        dispatcher = dispatcher,
                    ),
                )
            } finally {
                StrictMode.setThreadPolicy(previousPolicy)
                dispatcher.close()
            }
        }

    @Test
    fun `queryOpenableDisplayName rethrows CancellationException`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val authority = "com.easytier.android.test.util.displayname.cancel"
            val provider =
                object : ContentProvider() {
                    override fun onCreate(): Boolean = true

                    override fun query(
                        uri: Uri,
                        projection: Array<out String>?,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                        sortOrder: String?,
                    ): Cursor? = throw CancellationException("display name query cancelled")

                    override fun getType(uri: Uri): String? = null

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

            val dispatcher = newBackgroundDispatcher("uri-display-name-cancel-worker")
            try {
                try {
                    context.contentResolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/cancelled.etbackup"),
                        dispatcher = dispatcher,
                    )
                    fail("Expected CancellationException to be propagated")
                } catch (e: CancellationException) {
                    assertEquals("display name query cancelled", e.message)
                }
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun `queryOpenableDisplayName with ignoreBlank skips blank names and falls back to non-blank segment or null`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val authority = "com.easytier.android.test.util.displayname.ignoreblank"
            val provider =
                object : ContentProvider() {
                    override fun onCreate(): Boolean = true

                    override fun query(
                        uri: Uri,
                        projection: Array<out String>?,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                        sortOrder: String?,
                    ): Cursor? =
                        when (uri.lastPathSegment) {
                            "valid-log.txt" -> {
                                MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                                    addRow(arrayOf("exported-logs.txt"))
                                }
                            }

                            "fallback-log.txt" -> {
                                MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                                    addRow(arrayOf("   "))
                                }
                            }

                            "   " -> {
                                MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                                    addRow(arrayOf(""))
                                }
                            }

                            null -> {
                                null
                            }

                            else -> {
                                throw IllegalStateException("unexpected failure")
                            }
                        }

                    override fun getType(uri: Uri): String? = null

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

            val dispatcher = newBackgroundDispatcher("uri-display-name-blank-worker")
            try {
                val resolver = context.contentResolver

                assertEquals(
                    "exported-logs.txt",
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/valid-log.txt"),
                        dispatcher = dispatcher,
                        ignoreBlank = true,
                    ),
                )
                assertEquals(
                    "fallback-log.txt",
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/fallback-log.txt"),
                        dispatcher = dispatcher,
                        ignoreBlank = true,
                    ),
                )
                assertNull(
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/%20%20%20"),
                        dispatcher = dispatcher,
                        ignoreBlank = true,
                    ),
                )
                assertNull(
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority"),
                        dispatcher = dispatcher,
                        ignoreBlank = true,
                    ),
                )
                assertEquals(
                    "error-fallback.txt",
                    resolver.queryOpenableDisplayName(
                        Uri.parse("content://$authority/documents/error-fallback.txt"),
                        dispatcher = dispatcher,
                        ignoreBlank = true,
                    ),
                )
            } finally {
                dispatcher.close()
            }
        }
}
