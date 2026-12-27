package com.easytier.android

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Process
import android.text.SpannableString
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.core.toml.TomlZipCodec
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.screens.networks.DirectImportReviewReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExternalImportIntentTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun loadManifest(): Document {
        val file =
            listOf(
                File("src/main/AndroidManifest.xml"),
                File("app/src/main/AndroidManifest.xml"),
            ).firstOrNull { it.isFile }
                ?: error("AndroidManifest.xml not found from working dir: ${File(".").absolutePath}")

        return DocumentBuilderFactory
            .newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(file)
    }

    private fun directChildren(
        parent: Element,
        tagName: String,
    ): List<Element> {
        val result = mutableListOf<Element>()
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node.nodeType == Node.ELEMENT_NODE && (node as Element).tagName == tagName) {
                result.add(node)
            }
        }
        return result
    }

    private fun findMainActivity(doc: Document): Element {
        val application = doc.getElementsByTagName("application").item(0) as Element
        return directChildren(application, "activity").firstOrNull { activity ->
            activity.getAttributeNS(ANDROID_NS, "name") == ".MainActivity"
        } ?: error(".MainActivity not found in AndroidManifest.xml")
    }

    @Test
    fun `manifest preserves MainActivity launchMode and existing filters while adding scoped file intent filters`() {
        val mainActivity = findMainActivity(loadManifest())
        assertEquals("singleTask", mainActivity.getAttributeNS(ANDROID_NS, "launchMode"))
        assertEquals("true", mainActivity.getAttributeNS(ANDROID_NS, "exported"))

        val filters = directChildren(mainActivity, "intent-filter")
        val actionsByFilter =
            filters.map { filter ->
                directChildren(filter, "action").map { it.getAttributeNS(ANDROID_NS, "name") }.toSet()
            }

        assertTrue(
            "MAIN/LAUNCHER filter must be preserved",
            filters.any { filter ->
                val actions = directChildren(filter, "action").map { it.getAttributeNS(ANDROID_NS, "name") }
                val categories = directChildren(filter, "category").map { it.getAttributeNS(ANDROID_NS, "name") }
                Intent.ACTION_MAIN in actions && Intent.CATEGORY_LAUNCHER in categories
            },
        )
        assertTrue(
            "QS_TILE_PREFERENCES filter must be preserved",
            actionsByFilter.any { "android.service.quicksettings.action.QS_TILE_PREFERENCES" in it },
        )
        assertFalse(
            "ACTION_SEND_MULTIPLE is out of scope",
            actionsByFilter.any { Intent.ACTION_SEND_MULTIPLE in it },
        )

        val viewFilters =
            filters.filter { filter ->
                directChildren(filter, "action").any { it.getAttributeNS(ANDROID_NS, "name") == Intent.ACTION_VIEW }
            }
        assertTrue("MainActivity must declare ACTION_VIEW intent filters", viewFilters.isNotEmpty())

        val allViewSchemes =
            viewFilters
                .flatMap { directChildren(it, "data") }
                .mapNotNull { it.getAttributeNS(ANDROID_NS, "scheme").takeIf(String::isNotEmpty) }
                .toSet()
        assertEquals(setOf("content", "file"), allViewSchemes)

        val allViewMimes =
            viewFilters
                .flatMap { directChildren(it, "data") }
                .mapNotNull { it.getAttributeNS(ANDROID_NS, "mimeType").takeIf(String::isNotEmpty) }
                .toSet()
        assertTrue(allViewMimes.containsAll(EXPECTED_MIME_TYPES))

        for (filter in viewFilters) {
            val dataNodes = directChildren(filter, "data")
            val mimes =
                dataNodes
                    .mapNotNull { it.getAttributeNS(ANDROID_NS, "mimeType").takeIf(String::isNotEmpty) }
                    .toSet()
            val patterns =
                dataNodes
                    .mapNotNull { it.getAttributeNS(ANDROID_NS, "pathPattern").takeIf(String::isNotEmpty) }
                    .toSet()
            if ("text/plain" in mimes || "application/octet-stream" in mimes) {
                assertTrue(
                    "Generic ACTION_VIEW MIME filter must be scoped with .toml/.zip path patterns",
                    patterns.any { it.endsWith("\\.toml") } && patterns.any { it.endsWith("\\.zip") },
                )
            }
        }

        val sendFilters =
            filters.filter { filter ->
                directChildren(filter, "action").any { it.getAttributeNS(ANDROID_NS, "name") == Intent.ACTION_SEND }
            }
        assertEquals("Expected one ACTION_SEND intent filter", 1, sendFilters.size)
        val sendMimes =
            directChildren(sendFilters.single(), "data")
                .mapNotNull { it.getAttributeNS(ANDROID_NS, "mimeType").takeIf(String::isNotEmpty) }
                .toSet()
        assertEquals(EXPECTED_MIME_TYPES, sendMimes)
    }

    @Test
    fun `extractExternalImportUri extracts ACTION_VIEW content and file URIs and rejects unsupported schemes`() {
        val contentUri = Uri.parse("content://com.example.files/shared/office.toml")
        val fileUri = Uri.parse("file:///storage/emulated/0/Download/backup.zip")

        assertEquals(contentUri, extractExternalImportUri(context, Intent(Intent.ACTION_VIEW, contentUri)))
        assertEquals(fileUri, extractExternalImportUri(context, Intent(Intent.ACTION_VIEW, fileUri)))
        assertNull(extractExternalImportUri(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/a.toml"))))
        assertNull(extractExternalImportUri(context, Intent(Intent.ACTION_VIEW, Uri.parse("easytier://import/abc"))))
        assertNull(extractExternalImportUri(context, Intent(Intent.ACTION_VIEW)))
        assertNull(extractExternalImportUri(context, Intent(Intent.ACTION_MAIN)))
        assertNull(extractExternalImportUri(context, null))
    }

    @Test
    fun `extractExternalImportUri extracts ACTION_SEND from EXTRA_STREAM and clipData fallback`() {
        val streamUri = Uri.parse("content://com.example.chat/files/mesh.toml")
        val clipUri = Uri.parse("content://com.example.chat/files/backup.zip")

        val streamIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/toml"
                putExtra(Intent.EXTRA_STREAM, streamUri)
            }
        assertEquals(streamUri, extractExternalImportUri(context, streamIntent))

        val clipOnlyIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                clipData = ClipData.newRawUri("backup", clipUri)
            }
        assertEquals(clipUri, extractExternalImportUri(context, clipOnlyIntent))

        val mixedClipIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                clipData =
                    ClipData.newPlainText("note", "attached config").apply {
                        addItem(ClipData.Item(clipUri))
                    }
            }
        assertEquals(clipUri, extractExternalImportUri(context, mixedClipIntent))

        val bothIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, streamUri)
                clipData = ClipData.newRawUri("backup", clipUri)
            }
        assertEquals(streamUri, extractExternalImportUri(context, bothIntent))

        val plainTextOnlyIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "hello world")
            }
        assertNull(extractExternalImportUri(context, plainTextOnlyIntent))
    }

    @Test
    fun `extractExternalImportPayload extracts ACTION_SEND EXTRA_TEXT, CharSequence, clipData text, and enforces URI priority`() {
        val streamUri = Uri.parse("content://com.example.chat/files/mesh.toml")
        val clipUri = Uri.parse("content://com.example.chat/files/backup.zip")
        val tomlText = "[network_identity]\nnetwork_name = \"shared-text\"\ndhcp = true\n"

        val plainTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, tomlText)
            }
        assertEquals(
            ExternalImportPayload.TextPayload(tomlText),
            extractExternalImportPayload(context, plainTextIntent),
        )

        val charSequenceIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, SpannableString(tomlText))
            }
        assertEquals(
            ExternalImportPayload.TextPayload(tomlText),
            extractExternalImportPayload(context, charSequenceIntent),
        )

        val clipTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                clipData = ClipData.newPlainText("toml", tomlText)
            }
        assertEquals(
            ExternalImportPayload.TextPayload(tomlText),
            extractExternalImportPayload(context, clipTextIntent),
        )

        val blankExtraTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "   \n\t  ")
            }
        assertNull(extractExternalImportPayload(context, blankExtraTextIntent))

        val blankClipTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                clipData = ClipData.newPlainText("empty", "  \n ")
            }
        assertNull(extractExternalImportPayload(context, blankClipTextIntent))

        // URI in EXTRA_STREAM takes priority over EXTRA_TEXT caption
        val streamAndTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, streamUri)
                putExtra(Intent.EXTRA_TEXT, tomlText)
            }
        assertEquals(
            ExternalImportPayload.UriPayload(streamUri),
            extractExternalImportPayload(context, streamAndTextIntent),
        )

        // URI in clipData takes priority over EXTRA_TEXT and clipData text items
        val clipUriAndTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, tomlText)
                clipData =
                    ClipData.newPlainText("caption", "attached config").apply {
                        addItem(ClipData.Item(clipUri))
                    }
            }
        assertEquals(
            ExternalImportPayload.UriPayload(clipUri),
            extractExternalImportPayload(context, clipUriAndTextIntent),
        )

        // ACTION_VIEW does not extract EXTRA_TEXT
        val viewWithExtraTextIntent =
            Intent(Intent.ACTION_VIEW).apply {
                putExtra(Intent.EXTRA_TEXT, tomlText)
            }
        assertNull(extractExternalImportPayload(context, viewWithExtraTextIntent))
    }

    @Test
    fun `extractExternalImportUri ignores history relaunches and clearConsumedExternalImportIntent prevents replay`() {
        val uri = Uri.parse("content://com.example.files/shared/mesh.toml")
        val historyViewIntent =
            Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
        assertNull(extractExternalImportUri(context, historyViewIntent))

        val historySendIntent =
            Intent(Intent.ACTION_SEND).apply {
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
        assertNull(extractExternalImportUri(context, historySendIntent))

        val historySendTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "network_name = \"history\"")
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
        assertNull(extractExternalImportPayload(context, historySendTextIntent))

        val liveSendIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/toml"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, "network_name = \"caption\"")
                clipData = ClipData.newRawUri("mesh", uri)
            }
        assertEquals(uri, extractExternalImportUri(context, liveSendIntent))
        clearConsumedExternalImportIntent(liveSendIntent)
        assertNull(extractExternalImportUri(context, liveSendIntent))
        assertNull(extractExternalImportPayload(context, liveSendIntent))
        assertNull(liveSendIntent.action)
        assertNull(liveSendIntent.data)
        assertNull(liveSendIntent.clipData)
        assertFalse(liveSendIntent.hasExtra(Intent.EXTRA_STREAM))
        assertFalse(liveSendIntent.hasExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun `extractExternalImportUri rejects app-private file URIs across ACTION_VIEW, EXTRA_STREAM, and clipData`() {
        val privateRoots =
            listOfNotNull(
                context.dataDir,
                context.filesDir,
                context.cacheDir,
                context.codeCacheDir,
                context.noBackupFilesDir,
                context.getDatabasePath("networks.db").parentFile,
            )
        assertTrue("Expected at least one app-private directory", privateRoots.isNotEmpty())

        for (root in privateRoots) {
            val target = File(root, "canary_private_file.toml")
            val uri = Uri.fromFile(target)
            assertFalse("Direct private URI must be rejected: $uri", isSafeExternalImportUri(context, uri))
            assertNull(extractExternalImportUri(context, Intent(Intent.ACTION_VIEW, uri).setType("application/toml")))
            assertNull(
                extractExternalImportUri(
                    context,
                    Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_STREAM, uri),
                ),
            )
            assertNull(
                extractExternalImportUri(
                    context,
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        clipData = ClipData.newRawUri("private", uri)
                    },
                ),
            )
        }

        // Sibling directory sharing the same path prefix must not be false-positively blocked
        val siblingFile = File("${context.dataDir.path}2", "shared.toml")
        val siblingUri = Uri.fromFile(siblingFile)
        assertTrue(isSafeExternalImportUri(context, siblingUri))
        assertEquals(siblingUri, extractExternalImportUri(context, Intent(Intent.ACTION_VIEW, siblingUri)))
    }

    @Test
    fun `extractExternalImportUri rejects traversal, symlink, and proc self file URIs`() {
        val datastoreDir = File(context.filesDir, "datastore").apply { mkdirs() }
        val canaryFile = File(datastoreDir, "canary_private_file.txt").apply { writeText("secret") }

        val traversalUri =
            Uri.parse("file://${context.dataDir.absolutePath}/files/sub/../datastore/canary_private_file.txt")
        assertFalse(isSafeExternalImportUri(context, traversalUri))
        assertNull(extractExternalImportUri(context, Intent(Intent.ACTION_VIEW, traversalUri)))
        assertNull(
            extractExternalImportUri(
                context,
                Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, traversalUri),
            ),
        )
        assertNull(
            extractExternalImportUri(
                context,
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    clipData = ClipData.newRawUri("traversal", traversalUri)
                },
            ),
        )

        val externalDir = tempFolder.newFolder("external")
        val symlinkPath = File(externalDir, "innocent.toml").toPath()
        Files.createSymbolicLink(symlinkPath, canaryFile.toPath())
        val symlinkUri = Uri.fromFile(symlinkPath.toFile())
        assertFalse(isSafeExternalImportUri(context, symlinkUri))
        assertNull(extractExternalImportUri(context, Intent(Intent.ACTION_VIEW, symlinkUri)))
        assertNull(
            extractExternalImportUri(
                context,
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, symlinkUri),
            ),
        )
        assertNull(
            extractExternalImportUri(
                context,
                Intent(Intent.ACTION_SEND).apply {
                    clipData = ClipData.newRawUri("symlink", symlinkUri)
                },
            ),
        )

        val procUris =
            buildList {
                add(Uri.parse("file:///proc/self/cmdline"))
                add(Uri.parse("file:///proc/self/fd/3"))
                add(Uri.parse("file:///proc/thread-self/status"))
                val pid = Process.myPid()
                if (pid > 0) {
                    add(Uri.parse("file:///proc/$pid/environ"))
                }
            }
        for (procUri in procUris) {
            assertFalse("Expected /proc URI to be blocked: $procUri", isSafeExternalImportUri(context, procUri))
            assertNull(extractExternalImportUri(context, Intent(Intent.ACTION_VIEW, procUri)))
        }
    }

    @Test
    fun `extractExternalImportUri rejects self FileProvider and package-owned content URIs`() {
        val pkg = context.packageName
        val customAuthority = "$pkg.custom.internal.provider"
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val customProvider =
            ProviderInfo().apply {
                packageName = pkg
                name = "$pkg.CustomInternalProvider"
                authority = customAuthority
            }
        shadowPm.addOrUpdateProvider(customProvider)

        val blockedContentUris =
            listOf(
                Uri.parse("content://$pkg.fileprovider/zip_exports/canary_export.zip"),
                Uri.parse("content://${pkg.uppercase()}.FILEPROVIDER/diagnostics/logs.txt"),
                Uri.parse("content://0@$pkg.fileprovider/zip_exports/canary_export.zip"),
                Uri.parse("content://10@$pkg.fileprovider/zip_exports/canary_export.zip"),
                Uri.parse("content://0%40$pkg.fileprovider/zip_exports/canary_export.zip"),
                Uri.parse("content://$customAuthority/secrets/config.toml"),
                Uri.parse("content://0@$customAuthority/secrets/config.toml"),
            )

        for (blockedUri in blockedContentUris) {
            assertFalse("Expected self provider URI to be blocked: $blockedUri", isSafeExternalImportUri(context, blockedUri))
            assertNull(extractExternalImportUri(context, Intent(Intent.ACTION_VIEW, blockedUri)))
            assertNull(
                extractExternalImportUri(
                    context,
                    Intent(Intent.ACTION_SEND)
                        .setType("application/zip")
                        .putExtra(Intent.EXTRA_STREAM, blockedUri),
                ),
            )
            assertNull(
                extractExternalImportUri(
                    context,
                    Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        clipData = ClipData.newRawUri("self-provider", blockedUri)
                    },
                ),
            )
        }

        val validExternalUri = Uri.parse("content://com.example.files/shared/normal.toml")
        assertTrue(isSafeExternalImportUri(context, validExternalUri))
        assertEquals(validExternalUri, extractExternalImportUri(context, Intent(Intent.ACTION_VIEW, validExternalUri)))
    }

    @Test
    fun `ExportDraftHolderViewModel enforces one-shot external import consumption and clears stale drafts`() {
        val holder = ExportDraftHolderViewModel()
        val draft = SavedNetwork(id = "id-1", config = NetworkConfig(networkName = "office-mesh"))
        val encoded = TomlZipCodec.encode(listOf(draft))
        val archive = TomlZipCodec.decode(ByteArrayInputStream(encoded.zipBytes)).getOrThrow()

        holder.setPendingDraft(draft)
        holder.setPendingImportText("stale = true", DirectImportReviewReason.Warnings)
        holder.setPendingBatchImport(archive, "stale.zip")

        val firstUri = Uri.parse("content://com.example.files/one.toml")
        val firstPayload = ExternalImportPayload.UriPayload(firstUri)
        val firstId = holder.enqueueExternalImport(firstUri)

        assertNull(holder.consumePendingDraft("id-1"))
        assertNull(holder.consumePendingImportText())
        assertNull(holder.consumePendingImportReviewReason())
        assertNull(holder.consumePendingBatchImport())
        assertEquals(PendingExternalImport(firstId, firstPayload), holder.pendingExternalImport.value)

        // Mismatched requestId does not consume
        assertNull(holder.consumeExternalImport(firstId + 99))
        assertNotNull(holder.pendingExternalImport.value)

        // Matching requestId consumes exactly once
        assertEquals(firstPayload, holder.consumeExternalImport(firstId))
        assertNull(holder.pendingExternalImport.value)
        assertNull(holder.consumeExternalImport(firstId))

        // Enqueuing a TextPayload advances requestId and consumes once
        val textPayload = ExternalImportPayload.TextPayload("network_name = \"shared\"")
        val secondId = holder.enqueueExternalImport(textPayload)
        assertTrue(secondId > firstId)
        assertEquals(PendingExternalImport(secondId, textPayload), holder.pendingExternalImport.value)
        assertEquals(textPayload, holder.consumeExternalImport(secondId))
        assertNull(holder.pendingExternalImport.value)

        // Enqueuing another URI advances requestId and is cleared by manual import text
        val thirdUri = Uri.parse("content://com.example.files/two.zip")
        val thirdId = holder.enqueueExternalImport(thirdUri)
        assertTrue(thirdId > secondId)
        holder.setPendingImportText("manual = true")
        assertNull(holder.pendingExternalImport.value)
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private val EXPECTED_MIME_TYPES =
            setOf(
                "application/toml",
                "text/plain",
                "application/octet-stream",
                "application/zip",
                "application/x-zip-compressed",
            )
    }
}
