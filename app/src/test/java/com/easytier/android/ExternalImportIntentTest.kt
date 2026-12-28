package com.easytier.android

import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Process
import android.text.SpannableString
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.core.toml.TomlZipCodec
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.screens.networks.DirectImportReviewReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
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
    fun `extractExternalImportPayload extracts ACTION_VIEW content and file URIs and rejects unsupported schemes`() {
        val contentUri = Uri.parse("content://com.example.files/shared/office.toml")
        val fileUri = Uri.parse("file:///storage/emulated/0/Download/backup.zip")

        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(contentUri)),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, contentUri)),
        )
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(fileUri)),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, fileUri)),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.UnsupportedScheme),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/a.toml"))),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.UnsupportedScheme),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, Uri.parse("easytier://import/abc"))),
        )
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW)),
        )
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, Intent(Intent.ACTION_MAIN)),
        )
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, null),
        )
    }

    @Test
    fun `extractExternalImportPayload extracts ACTION_SEND from EXTRA_STREAM and clipData fallback`() {
        val streamUri = Uri.parse("content://com.example.chat/files/mesh.toml")
        val clipUri = Uri.parse("content://com.example.chat/files/backup.zip")

        val streamIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/toml"
                putExtra(Intent.EXTRA_STREAM, streamUri)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(streamUri)),
            extractExternalImportPayload(context, streamIntent),
        )

        val clipOnlyIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                clipData = ClipData.newRawUri("backup", clipUri)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(clipUri)),
            extractExternalImportPayload(context, clipOnlyIntent),
        )

        val mixedClipIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                clipData =
                    ClipData.newPlainText("note", "attached config").apply {
                        addItem(ClipData.Item(clipUri))
                    }
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(clipUri)),
            extractExternalImportPayload(context, mixedClipIntent),
        )

        val bothIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, streamUri)
                clipData = ClipData.newRawUri("backup", clipUri)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(streamUri)),
            extractExternalImportPayload(context, bothIntent),
        )

        val plainTextOnlyIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "hello world")
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.TextPayload("hello world")),
            extractExternalImportPayload(context, plainTextOnlyIntent),
        )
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
            ExternalImportResult.Accepted(ExternalImportPayload.TextPayload(tomlText)),
            extractExternalImportPayload(context, plainTextIntent),
        )

        val charSequenceIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, SpannableString(tomlText))
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.TextPayload(tomlText)),
            extractExternalImportPayload(context, charSequenceIntent),
        )

        val clipTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                clipData = ClipData.newPlainText("toml", tomlText)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.TextPayload(tomlText)),
            extractExternalImportPayload(context, clipTextIntent),
        )

        val blankExtraTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "   \n\t  ")
            }
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, blankExtraTextIntent),
        )

        val blankClipTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                clipData = ClipData.newPlainText("empty", "  \n ")
            }
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, blankClipTextIntent),
        )

        // URI in EXTRA_STREAM takes priority over EXTRA_TEXT caption
        val streamAndTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, streamUri)
                putExtra(Intent.EXTRA_TEXT, tomlText)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(streamUri)),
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
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(clipUri)),
            extractExternalImportPayload(context, clipUriAndTextIntent),
        )

        // ACTION_VIEW does not extract EXTRA_TEXT
        val viewWithExtraTextIntent =
            Intent(Intent.ACTION_VIEW).apply {
                putExtra(Intent.EXTRA_TEXT, tomlText)
            }
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, viewWithExtraTextIntent),
        )
    }

    @Test
    fun `extractExternalImportPayload classifies single-line HTTP and HTTPS links as UrlPayload and keeps prose or TOML as TextPayload`() {
        val httpsUrl = "https://config.example.com/office-mesh.toml?token=abc"
        val httpsIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, httpsUrl)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UrlPayload(httpsUrl)),
            extractExternalImportPayload(context, httpsIntent),
        )

        val trimmedHttpsIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "  $httpsUrl \n ")
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UrlPayload(httpsUrl)),
            extractExternalImportPayload(context, trimmedHttpsIntent),
        )

        val httpUrl = "http://example.com/net.toml"
        val httpIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, httpUrl)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UrlPayload(httpUrl)),
            extractExternalImportPayload(context, httpIntent),
        )

        val uppercaseHttpsUrl = "HTTPS://CONFIG.EXAMPLE.COM/net.toml"
        val uppercaseIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, uppercaseHttpsUrl)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UrlPayload(uppercaseHttpsUrl)),
            extractExternalImportPayload(context, uppercaseIntent),
        )

        val clipUrlIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                clipData = ClipData.newPlainText("link", httpsUrl)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UrlPayload(httpsUrl)),
            extractExternalImportPayload(context, clipUrlIntent),
        )

        // Multi-line prose containing a URL stays TextPayload
        val multiLineProse = "Here is our config:\nhttps://config.example.com/office.toml"
        val multiLineIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, multiLineProse)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.TextPayload(multiLineProse)),
            extractExternalImportPayload(context, multiLineIntent),
        )

        // Single-line prose containing a URL stays TextPayload
        val singleLineProse = "Config link: https://config.example.com/office.toml"
        val singleLineProseIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, singleLineProse)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.TextPayload(singleLineProse)),
            extractExternalImportPayload(context, singleLineProseIntent),
        )

        // Scheme without host is not a valid URL payload
        val hostlessIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "https://")
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.TextPayload("https://")),
            extractExternalImportPayload(context, hostlessIntent),
        )
    }

    @Test
    fun `extractExternalImportPayload classifies blocked URIs and unsupported schemes as Rejected with reason`() {
        val privateUri = Uri.fromFile(File(context.filesDir, "secret.toml"))
        val selfProviderUri = Uri.parse("content://${context.packageName}.fileprovider/zip_exports/export.zip")
        val procUri = Uri.parse("file:///proc/self/cmdline")
        val httpsUri = Uri.parse("https://example.com/a.toml")
        val customSchemeUri = Uri.parse("easytier://import/abc")
        val ftpUri = Uri.parse("ftp://example.com/a.toml")

        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, privateUri)),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(
                context,
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, privateUri),
            ),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(
                context,
                Intent(Intent.ACTION_SEND).apply {
                    clipData = ClipData.newRawUri("private", privateUri)
                },
            ),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, selfProviderUri)),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(
                context,
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, selfProviderUri),
            ),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(
                context,
                Intent(Intent.ACTION_SEND).apply {
                    clipData = ClipData.newRawUri("self-provider", selfProviderUri)
                },
            ),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, procUri)),
        )

        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.UnsupportedScheme),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, httpsUri)),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.UnsupportedScheme),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, customSchemeUri)),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.UnsupportedScheme),
            extractExternalImportPayload(
                context,
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, ftpUri),
            ),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.UnsupportedScheme),
            extractExternalImportPayload(
                context,
                Intent(Intent.ACTION_SEND).apply {
                    clipData = ClipData.newRawUri("ftp", ftpUri)
                },
            ),
        )

        // Relaunches from Recents remain Ignored even for blocked URIs or shared URLs
        val historyBlockedIntent =
            Intent(Intent.ACTION_VIEW, privateUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, historyBlockedIntent),
        )
        val historyUrlIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "https://config.example.com/net.toml")
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, historyUrlIntent),
        )
    }

    @Test
    fun `extractExternalImportPayload ignores history relaunches and clearConsumedExternalImportIntent prevents replay`() {
        val uri = Uri.parse("content://com.example.files/shared/mesh.toml")
        val historyViewIntent =
            Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, historyViewIntent),
        )

        val historySendIntent =
            Intent(Intent.ACTION_SEND).apply {
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, historySendIntent),
        )

        val historySendTextIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "network_name = \"history\"")
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, historySendTextIntent),
        )

        val liveSendIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/toml"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, "network_name = \"caption\"")
                clipData = ClipData.newRawUri("mesh", uri)
            }
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(uri)),
            extractExternalImportPayload(context, liveSendIntent),
        )
        clearConsumedExternalImportIntent(liveSendIntent)
        assertEquals(
            ExternalImportResult.Ignored,
            extractExternalImportPayload(context, liveSendIntent),
        )
        assertNull(liveSendIntent.action)
        assertNull(liveSendIntent.data)
        assertNull(liveSendIntent.clipData)
        assertFalse(liveSendIntent.hasExtra(Intent.EXTRA_STREAM))
        assertFalse(liveSendIntent.hasExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun `extractExternalImportPayload rejects app-private file URIs across ACTION_VIEW, EXTRA_STREAM, and clipData`() {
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
            assertEquals(
                ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
                extractExternalImportPayload(
                    context,
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/toml"),
                ),
            )
            assertEquals(
                ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
                extractExternalImportPayload(
                    context,
                    Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_STREAM, uri),
                ),
            )
            assertEquals(
                ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
                extractExternalImportPayload(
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
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(siblingUri)),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, siblingUri)),
        )
    }

    @Test
    fun `extractExternalImportPayload rejects traversal, symlink, and proc self file URIs`() {
        val datastoreDir = File(context.filesDir, "datastore").apply { mkdirs() }
        val canaryFile = File(datastoreDir, "canary_private_file.txt").apply { writeText("secret") }

        val traversalUri =
            Uri.parse("file://${context.dataDir.absolutePath}/files/sub/../datastore/canary_private_file.txt")
        assertFalse(isSafeExternalImportUri(context, traversalUri))
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, traversalUri)),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(
                context,
                Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, traversalUri),
            ),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(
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
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, symlinkUri)),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(
                context,
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, symlinkUri),
            ),
        )
        assertEquals(
            ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
            extractExternalImportPayload(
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
            assertEquals(
                ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
                extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, procUri)),
            )
        }
    }

    @Test
    fun `extractExternalImportPayload rejects self FileProvider and package-owned content URIs`() {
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
            assertEquals(
                ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
                extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, blockedUri)),
            )
            assertEquals(
                ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
                extractExternalImportPayload(
                    context,
                    Intent(Intent.ACTION_SEND)
                        .setType("application/zip")
                        .putExtra(Intent.EXTRA_STREAM, blockedUri),
                ),
            )
            assertEquals(
                ExternalImportResult.Rejected(ExternalImportRejectionReason.BlockedUri),
                extractExternalImportPayload(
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
        assertEquals(
            ExternalImportResult.Accepted(ExternalImportPayload.UriPayload(validExternalUri)),
            extractExternalImportPayload(context, Intent(Intent.ACTION_VIEW, validExternalUri)),
        )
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

        // Enqueuing a UrlPayload advances requestId and consumes once
        val urlPayload = ExternalImportPayload.UrlPayload("https://config.example.com/office.toml")
        val urlId = holder.enqueueExternalImport(urlPayload)
        assertTrue(urlId > secondId)
        assertEquals(PendingExternalImport(urlId, urlPayload), holder.pendingExternalImport.value)
        assertEquals(urlPayload, holder.consumeExternalImport(urlId))
        assertNull(holder.pendingExternalImport.value)

        // Enqueuing another URI advances requestId and is cleared by manual import text
        val thirdUri = Uri.parse("content://com.example.files/two.zip")
        val thirdId = holder.enqueueExternalImport(thirdUri)
        assertTrue(thirdId > urlId)
        holder.setPendingImportText("manual = true")
        assertNull(holder.pendingExternalImport.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `MainActivity shows localized toast and clears intent on rejected URIs while ignoring history relaunches`() {
        ShadowToast.reset()
        val testDispatcher = StandardTestDispatcher()
        val blockedUri = Uri.fromFile(File(context.filesDir, "blocked.toml"))
        val blockedIntent = Intent(Intent.ACTION_VIEW, blockedUri)
        val blockedController = Robolectric.buildActivity(MainActivity::class.java, blockedIntent)
        blockedController.get().externalImportDispatcher = testDispatcher
        blockedController.create()
        try {
            // Validation is offloaded to the injected dispatcher rather than running synchronously in onCreate
            assertNull(ShadowToast.getTextOfLatestToast())
            testDispatcher.scheduler.advanceUntilIdle()
            ShadowLooper.idleMainLooper()
            assertEquals(context.getString(R.string.toml_import_uri_blocked), ShadowToast.getTextOfLatestToast())
            assertNull(blockedIntent.action)
            assertNull(blockedIntent.data)
            val holder = ViewModelProvider(blockedController.get())[ExportDraftHolderViewModel::class.java]
            assertNull(holder.pendingExternalImport.value)

            // Unsupported scheme via onNewIntent shows localized toast and clears intent
            ShadowToast.reset()
            val unsupportedIntent = Intent(Intent.ACTION_VIEW, Uri.parse("easytier://import/abc"))
            blockedController.newIntent(unsupportedIntent)
            testDispatcher.scheduler.advanceUntilIdle()
            ShadowLooper.idleMainLooper()
            assertEquals(context.getString(R.string.toml_import_uri_unsupported), ShadowToast.getTextOfLatestToast())
            assertNull(unsupportedIntent.action)
            assertNull(unsupportedIntent.data)
            assertNull(holder.pendingExternalImport.value)

            // Relaunch from history produces no toast and no pending import (ignored synchronously)
            ShadowToast.reset()
            val historyBlockedIntent =
                Intent(Intent.ACTION_VIEW, blockedUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
                }
            blockedController.newIntent(historyBlockedIntent)
            testDispatcher.scheduler.advanceUntilIdle()
            ShadowLooper.idleMainLooper()
            assertNull(ShadowToast.getTextOfLatestToast())
            assertNull(holder.pendingExternalImport.value)

            // Shared HTTPS URL enqueues UrlPayload, clears intent, and shows no error toast
            ShadowToast.reset()
            val sharedUrl = "https://config.example.com/shared.toml"
            val urlIntent =
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, sharedUrl)
                }
            blockedController.newIntent(urlIntent)
            testDispatcher.scheduler.advanceUntilIdle()
            ShadowLooper.idleMainLooper()
            assertNull(ShadowToast.getTextOfLatestToast())
            assertNull(urlIntent.action)
            assertFalse(urlIntent.hasExtra(Intent.EXTRA_TEXT))
            assertEquals(
                ExternalImportPayload.UrlPayload(sharedUrl),
                holder.pendingExternalImport.value?.payload,
            )
        } finally {
            blockedController.destroy()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `MainActivity cancels pending validation when onNewIntent arrives and ignores unsupported actions synchronously`() {
        ShadowToast.reset()
        val testDispatcher = StandardTestDispatcher()
        val firstUrl = "https://config.example.com/first.toml"
        val secondUrl = "https://config.example.com/second.toml"
        val firstIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, firstUrl)
            }
        val secondIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, secondUrl)
            }

        val controller = Robolectric.buildActivity(MainActivity::class.java, firstIntent)
        controller.get().externalImportDispatcher = testDispatcher
        controller.create()
        try {
            val holder = ViewModelProvider(controller.get())[ExportDraftHolderViewModel::class.java]
            // Before firstIntent finishes validating, a newer intent arrives
            controller.newIntent(secondIntent)
            testDispatcher.scheduler.advanceUntilIdle()
            ShadowLooper.idleMainLooper()

            assertEquals(
                ExternalImportPayload.UrlPayload(secondUrl),
                holder.pendingExternalImport.value?.payload,
            )
            assertEquals(Intent.ACTION_SEND, firstIntent.action)
            assertNull(secondIntent.action)

            // Unsupported actions such as ACTION_MAIN are ignored via fast path
            val mainIntent = Intent(Intent.ACTION_MAIN)
            controller.newIntent(mainIntent)
            testDispatcher.scheduler.advanceUntilIdle()
            ShadowLooper.idleMainLooper()
            assertEquals(Intent.ACTION_MAIN, mainIntent.action)
            assertNull(ShadowToast.getTextOfLatestToast())
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `isSafeExternalImportUri caches PackageManager provider lookup and still rejects custom self-providers`() {
        val pkg = context.packageName
        val customAuthority = "$pkg.cached.internal.provider"
        val shadowPm = Shadows.shadowOf(context.packageManager)
        shadowPm.addOrUpdateProvider(
            ProviderInfo().apply {
                packageName = pkg
                name = "$pkg.CachedInternalProvider"
                authority = customAuthority
            },
        )

        val packageInfoLookups = AtomicInteger(0)
        val resolveProviderFallbacks = AtomicInteger(0)
        resetExternalImportCachesForTest()
        onPackageInfoLookupForTest = { packageInfoLookups.incrementAndGet() }
        onResolveContentProviderFallbackForTest = { resolveProviderFallbacks.incrementAndGet() }
        try {
            assertTrue(isSafeExternalImportUri(context, Uri.parse("content://com.example.one/a.toml")))
            assertTrue(isSafeExternalImportUri(context, Uri.parse("content://com.example.two/b.toml")))
            assertFalse(isSafeExternalImportUri(context, Uri.parse("content://$customAuthority/secret.toml")))
            assertFalse(isSafeExternalImportUri(context, Uri.parse("content://0@$customAuthority/secret.toml")))
            assertTrue(isSafeExternalImportUri(context, Uri.parse("content://com.example.three/c.toml")))

            assertEquals(1, packageInfoLookups.get())
            assertEquals(0, resolveProviderFallbacks.get())
        } finally {
            onPackageInfoLookupForTest = null
            onResolveContentProviderFallbackForTest = null
            resetExternalImportCachesForTest()
        }
    }

    @Test
    @Config(sdk = [32])
    fun `isSafeExternalImportUri falls back to resolveContentProvider when getPackageInfo returns null`() {
        val pkg = context.packageName
        val customAuthority = "$pkg.fallback.provider"
        val shadowPm = Shadows.shadowOf(context.packageManager)
        shadowPm.addOrUpdateProvider(
            ProviderInfo().apply {
                packageName = pkg
                name = "$pkg.FallbackProvider"
                authority = customAuthority
                applicationInfo = context.applicationInfo
            },
        )

        val packageInfoLookups = AtomicInteger(0)
        val resolveProviderFallbacks = AtomicInteger(0)
        resetExternalImportCachesForTest()
        onPackageInfoLookupForTest = { packageInfoLookups.incrementAndGet() }
        packageInfoProviderForTest = { _, _ -> null }
        onResolveContentProviderFallbackForTest = { resolveProviderFallbacks.incrementAndGet() }
        try {
            assertFalse(isSafeExternalImportUri(context, Uri.parse("content://$customAuthority/secret.toml")))
            assertTrue(isSafeExternalImportUri(context, Uri.parse("content://com.example.other/ok.toml")))
            assertEquals(2, packageInfoLookups.get())
            assertEquals(2, resolveProviderFallbacks.get())
        } finally {
            onPackageInfoLookupForTest = null
            packageInfoProviderForTest = null
            onResolveContentProviderFallbackForTest = null
            resetExternalImportCachesForTest()
        }
    }

    @Test
    fun `isSafeExternalImportUri caches blocked file roots while still rejecting symlinks, traversal, and proc paths`() {
        val externalFile = File(tempFolder.root, "external-valid.toml").apply { writeText("ok = true\n") }
        val privateFile = File(context.filesDir, "cached-root-secret.toml").apply { writeText("secret = true\n") }
        val traversalUri = Uri.parse("file://${context.cacheDir.absolutePath}/../files/cached-root-secret.toml")
        val symlinkFile = File(tempFolder.root, "cached-root-link.toml")
        Files.createSymbolicLink(symlinkFile.toPath(), privateFile.toPath())

        val filesDirLookups = AtomicInteger(0)
        val rootCollectionCalls = AtomicInteger(0)
        val wrappedContext =
            object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this

                override fun getFilesDir(): File {
                    filesDirLookups.incrementAndGet()
                    return super.getFilesDir()
                }
            }

        resetExternalImportCachesForTest()
        onCollectBlockedFileRootsForTest = { rootCollectionCalls.incrementAndGet() }
        try {
            assertTrue(isSafeExternalImportUri(wrappedContext, Uri.fromFile(externalFile)))
            assertFalse(isSafeExternalImportUri(wrappedContext, Uri.fromFile(privateFile)))
            assertFalse(isSafeExternalImportUri(wrappedContext, traversalUri))
            assertFalse(isSafeExternalImportUri(wrappedContext, Uri.fromFile(symlinkFile)))
            assertFalse(isSafeExternalImportUri(wrappedContext, Uri.parse("file:///proc/self/cmdline")))

            assertEquals(1, rootCollectionCalls.get())
            assertEquals(1, filesDirLookups.get())
        } finally {
            onCollectBlockedFileRootsForTest = null
            resetExternalImportCachesForTest()
        }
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
