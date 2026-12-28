package com.easytier.android.ui.screens.toml

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.toml.TomlImporter
import com.easytier.android.core.toml.TomlQrCodec
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class TomlIoScreenQrComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @org.junit.Before
    fun clearFileProviderCache() {
        val field = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        field.isAccessible = true
        val cache = field.get(null) as MutableMap<*, *>
        synchronized(cache) { cache.clear() }
    }

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun importModeShowsScanQrQuickActionAlongsideFileAndPaste() {
        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = emptyList(),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Import,
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.toml_scan_qr)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_choose_file)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_paste)).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN")
    fun importModeShowsLocalizedChineseQrAction() {
        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = emptyList(),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Import,
                )
            }
        }

        composeRule.onNodeWithText("扫二维码").assertIsDisplayed()
    }

    @Test
    fun exportModeOpensQrSheetForSingleNetwork() {
        val network =
            SavedNetwork(
                id = "net-1",
                config =
                    NetworkConfig(
                        networkName = "office-mesh",
                        networkSecret = "secret",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
            )

        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = listOf(network),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Export,
                    initialNetworkId = network.id,
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("office-mesh.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_export_action))
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_title)).assertIsDisplayed()

        val shareLabel = context.getString(R.string.toml_qr_share_image)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(shareLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(shareLabel).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_save_image)).assertIsDisplayed()
    }

    @Test
    fun exportModeShowsTooLargeFallbackWhenConfigExceedsQrCapacity() {
        val rng = Random(7)
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        val hugePeers =
            (1..120).map { idx ->
                val token = buildString(40) { repeat(40) { append(alphabet[rng.nextInt(alphabet.length)]) } }
                "tcp://$token-$idx.example.com:11010"
            }
        val hugeNetwork =
            SavedNetwork(
                id = "net-huge",
                config =
                    NetworkConfig(
                        networkName = "huge-mesh",
                        networkingMethod = NetworkingMethod.Manual,
                        peerUrls = hugePeers,
                    ),
            )

        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = listOf(hugeNetwork),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Export,
                    initialNetworkId = hugeNetwork.id,
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("huge-mesh.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_export_action))
            .assertIsDisplayed()
            .performClick()

        val tooLargeTitle = context.getString(R.string.toml_qr_export_too_large_title)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(tooLargeTitle).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(tooLargeTitle).assertIsDisplayed()
    }

    @Test
    fun buildQrExportUiStateRunsEncodeAndRenderOffMainThread() {
        runBlocking {
            val mainThread = Looper.getMainLooper().thread
            val encodeThread = AtomicReference<Thread?>()
            val renderThread = AtomicReference<Thread?>()

            val toml =
                """
                instance_name = "office-mesh"
                [network_identity]
                network_name = "office-mesh"
                network_secret = "secret"
                """.trimIndent()

            val state =
                buildQrExportUiState(
                    toml = toml,
                    encode = { input ->
                        encodeThread.set(Thread.currentThread())
                        TomlQrCodec.encode(input)
                    },
                    renderBitmap = { payload ->
                        renderThread.set(Thread.currentThread())
                        TomlQrImageHelper.renderQrBitmap(payload, sizePx = 64)
                    },
                )

            assertNotNull(encodeThread.get())
            assertNotNull(renderThread.get())
            assertNotEquals(mainThread, encodeThread.get())
            assertNotEquals(mainThread, renderThread.get())
            assertTrue(state is QrExportUiState.Success)
            val bitmap = (state as QrExportUiState.Success).bitmapResult.getOrNull()
            assertNotNull(bitmap)
            bitmap?.recycle()
        }
    }

    @Test
    fun buildQrExportUiStateRecyclesBitmapWhenCancelledBeforeDelivery() {
        runBlocking {
            val bitmapCreated = CompletableDeferred<Bitmap>()
            val allowReturn = CompletableDeferred<Unit>()
            val job =
                launch {
                    try {
                        buildQrExportUiState(
                            toml = "instance_name = \"cancel-test\"",
                            renderBitmap = {
                                val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                                bitmapCreated.complete(bmp)
                                runBlocking { allowReturn.await() }
                                Result.success(bmp)
                            },
                        )
                    } catch (_: CancellationException) {
                        // Expected on cancellation
                    }
                }

            val created = bitmapCreated.await()
            job.cancel()
            allowReturn.complete(Unit)
            job.join()

            assertTrue(created.isRecycled)
        }
    }

    @Test
    fun decodeGalleryQrPayloadRunsOffMainThreadAndPreservesErrorOutcomes() {
        runBlocking {
            val mainThread = Looper.getMainLooper().thread
            val decodeThread = AtomicReference<Thread?>()
            val sampleToml = "instance_name = \"gallery-mesh\""

            val successOutcome =
                decodeGalleryQrPayload(
                    raw = sampleToml,
                    maxBytes = MAX_IMPORT_TOML_BYTES,
                    decodePayload = { payload, limit ->
                        decodeThread.set(Thread.currentThread())
                        TomlQrCodec.decode(payload, maxBytes = limit)
                    },
                )
            assertNotNull(decodeThread.get())
            assertNotEquals(mainThread, decodeThread.get())
            assertEquals(QrDecodeOutcome.Success(sampleToml), successOutcome)

            val tooLargeOutcome =
                decodeGalleryQrPayload(
                    raw = "a".repeat(64),
                    maxBytes = 16,
                )
            assertEquals(QrDecodeOutcome.PayloadTooLarge, tooLargeOutcome)

            val invalidOutcome =
                decodeGalleryQrPayload(
                    raw = "ETQR1:!!!not-base64!!!",
                    maxBytes = MAX_IMPORT_TOML_BYTES,
                )
            assertEquals(QrDecodeOutcome.InvalidPayload, invalidOutcome)

            assertTrue(context.getString(R.string.toml_qr_payload_too_large).isNotBlank())
            assertTrue(context.getString(R.string.toml_qr_invalid_payload).isNotBlank())
        }
    }

    @Test
    fun decodeLiveQrPayloadRunsDecodeAndParseOffMainThreadAndPreservesErrorOutcomes() {
        runBlocking {
            val mainThread = Looper.getMainLooper().thread
            val decodeThread = AtomicReference<Thread?>()
            val parseThread = AtomicReference<Thread?>()
            val validToml =
                """
                instance_name = "live-mesh"
                [network_identity]
                network_name = "live-mesh"
                """.trimIndent()

            val successOutcome =
                decodeLiveQrPayload(
                    raw = validToml,
                    maxBytes = MAX_IMPORT_TOML_BYTES,
                    decodePayload = { payload, limit ->
                        decodeThread.set(Thread.currentThread())
                        TomlQrCodec.decode(payload, maxBytes = limit)
                    },
                    parseToml = { decoded ->
                        parseThread.set(Thread.currentThread())
                        TomlImporter.parse(decoded)
                    },
                )
            assertNotNull(decodeThread.get())
            assertNotNull(parseThread.get())
            assertNotEquals(mainThread, decodeThread.get())
            assertNotEquals(mainThread, parseThread.get())
            assertEquals(QrDecodeOutcome.Success(validToml), successOutcome)

            val invalidTomlOutcome =
                decodeLiveQrPayload(
                    raw = "not = [valid toml",
                    maxBytes = MAX_IMPORT_TOML_BYTES,
                )
            assertEquals(QrDecodeOutcome.InvalidPayload, invalidTomlOutcome)

            val tooLargeOutcome =
                decodeLiveQrPayload(
                    raw = "a".repeat(64),
                    maxBytes = 16,
                )
            assertEquals(QrDecodeOutcome.PayloadTooLarge, tooLargeOutcome)

            val invalidQrOutcome =
                decodeLiveQrPayload(
                    raw = "ETQR99:unsupported",
                    maxBytes = MAX_IMPORT_TOML_BYTES,
                )
            assertEquals(QrDecodeOutcome.InvalidPayload, invalidQrOutcome)
        }
    }

    private fun buildHugeNetwork(): SavedNetwork {
        val rng = Random(7)
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        val hugePeers =
            (1..120).map { idx ->
                val token = buildString(40) { repeat(40) { append(alphabet[rng.nextInt(alphabet.length)]) } }
                "tcp://$token-$idx.example.com:11010"
            }
        return SavedNetwork(
            id = "net-huge",
            config =
                NetworkConfig(
                    networkName = "huge-mesh",
                    networkingMethod = NetworkingMethod.Manual,
                    peerUrls = hugePeers,
                ),
        )
    }

    @Test
    fun tooLargeQrExportSheetInvokesSaveAndShareTomlCallbacks() {
        val hugeNetwork = buildHugeNetwork()
        val hugeToml = buildExportPayload(listOf(hugeNetwork), hugeNetwork.id).toml
        var saveClicks = 0
        var shareClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                TomlQrExportSheet(
                    networkName = hugeNetwork.config.networkName,
                    toml = hugeToml,
                    suggestedPngFileName = "huge-mesh.png",
                    palette = LightTomlPalette,
                    onDismiss = {},
                    onSaveToml = { saveClicks++ },
                    onShareToml = { shareClicks++ },
                )
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_save_toml))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_share_toml))
            .performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(1, saveClicks)
        assertEquals(1, shareClicks)
    }

    @Test
    fun exportCopyExcludesInternalIdentifiersInEnglish() {
        val subtitle = context.getString(R.string.toml_qr_export_subtitle)
        val compressedNote = context.getString(R.string.toml_qr_export_compressed_note)

        assertFalse(subtitle.contains("instance_id", ignoreCase = true))
        assertFalse(subtitle.contains("ETQR1", ignoreCase = true))
        assertFalse(compressedNote.contains("instance_id", ignoreCase = true))
        assertFalse(compressedNote.contains("ETQR1", ignoreCase = true))
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN")
    fun exportCopyExcludesInternalIdentifiersInChinese() {
        val subtitle = context.getString(R.string.toml_qr_export_subtitle)
        val compressedNote = context.getString(R.string.toml_qr_export_compressed_note)

        assertFalse(subtitle.contains("instance_id", ignoreCase = true))
        assertFalse(subtitle.contains("ETQR1", ignoreCase = true))
        assertFalse(compressedNote.contains("instance_id", ignoreCase = true))
        assertFalse(compressedNote.contains("ETQR1", ignoreCase = true))
    }

    @Test
    fun qrExportSheetDoesNotReopenAfterConfigurationChangeStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)
        val network =
            SavedNetwork(
                id = "net-1",
                config =
                    NetworkConfig(
                        networkName = "office-mesh",
                        networkSecret = "secret",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
            )

        restorationTester.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = listOf(network),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Export,
                    initialNetworkId = network.id,
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("office-mesh.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_export_action))
            .performClick()
        val qrExportTitle = context.getString(R.string.toml_qr_export_title)
        composeRule.onNodeWithText(qrExportTitle).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("office-mesh.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(qrExportTitle).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.toml_secret_locked_title)).assertIsDisplayed()
    }

    @Test
    fun qrExportSheetShareImageLaunchesChooserWithPng() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val network =
            SavedNetwork(
                id = "net-share",
                config =
                    NetworkConfig(
                        networkName = "office-mesh",
                        networkSecret = "secret",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
            )

        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = listOf(network),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Export,
                    initialNetworkId = network.id,
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("office-mesh.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_export_action))
            .performClick()

        val shareLabel = context.getString(R.string.toml_qr_share_image)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasText(shareLabel) and
                        androidx.compose.ui.test
                            .isEnabled(),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule
            .onNodeWithText(shareLabel)
            .performSemanticsAction(SemanticsActions.OnClick)

        var startedIntent: Intent? = null
        val deadlineMs = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadlineMs) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            startedIntent = shadowOf(app).nextStartedActivity
            if (startedIntent != null) break
            Thread.sleep(25L)
        }
        assertNotNull(
            "No chooser intent started; latestToast=${org.robolectric.shadows.ShadowToast.getTextOfLatestToast()}",
            startedIntent,
        )
        assertEquals(Intent.ACTION_CHOOSER, startedIntent?.action)
        val targetIntent = startedIntent?.let { IntentCompat.getParcelableExtra(it, Intent.EXTRA_INTENT, Intent::class.java) }
        assertNotNull(targetIntent)
        assertEquals("image/png", targetIntent?.type)
    }

    @Test
    fun qrExportSheetSaveImageCompletesAfterOnStopDismissesSheet() {
        val network =
            SavedNetwork(
                id = "net-save",
                config =
                    NetworkConfig(
                        networkName = "office-mesh",
                        networkSecret = "secret",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
            )
        lateinit var lifecycleRegistry: LifecycleRegistry
        val lifecycleOwner =
            object : LifecycleOwner {
                override val lifecycle: Lifecycle
                    get() = lifecycleRegistry
            }
        lifecycleRegistry =
            LifecycleRegistry.createUnsafe(lifecycleOwner).apply {
                currentState = Lifecycle.State.RESUMED
            }

        var pendingRequestCode: Int? = null
        var launchedFileName: String? = null
        val fakeRegistry =
            object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    pendingRequestCode = requestCode
                    launchedFileName = input as? String
                }
            }
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = fakeRegistry
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides lifecycleOwner,
                    LocalActivityResultRegistryOwner provides registryOwner,
                ) {
                    TomlIoScreen(
                        networks = listOf(network),
                        onBack = {},
                        onImported = {},
                        initialMode = TomlIoMode.Export,
                        initialNetworkId = network.id,
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("office-mesh.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_export_action))
            .performClick()

        val saveLabel = context.getString(R.string.toml_qr_save_image)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(saveLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule
            .onNodeWithText(saveLabel)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val requestCode = pendingRequestCode
        assertNotNull(requestCode)
        assertEquals("office-mesh.png", launchedFileName)

        // SAF picker puts the host activity into ON_STOP, dismissing the QR export sheet.
        composeRule.runOnIdle {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_title)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.toml_secret_locked_title)).assertIsDisplayed()

        // Returning from SAF with a chosen URI still writes the PNG via the hoisted launcher.
        val outputUri = Uri.parse("content://com.easytier.android.test/office-mesh.png")
        val writtenBytes = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(outputUri, writtenBytes)

        composeRule.runOnIdle {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            fakeRegistry.dispatchResult(requestCode!!, outputUri)
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            writtenBytes.size() > 8
        }
        val bytes = writtenBytes.toByteArray()
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals('P'.code.toByte(), bytes[1])
        assertEquals('N'.code.toByte(), bytes[2])
        assertEquals('G'.code.toByte(), bytes[3])
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_title)).assertDoesNotExist()
    }

    @Test
    fun qrScannerDialogSurvivesConfigurationChangeStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = emptyList(),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Import,
                )
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_scan_qr))
            .performClick()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_scanner_title)).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText(context.getString(R.string.toml_qr_scanner_title)).assertIsDisplayed()
    }

    @Test
    fun scannerDialogShowsOpenSettingsOnPermanentDenialAndResumesWhenGranted() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        lateinit var lifecycleRegistry: LifecycleRegistry
        val lifecycleOwner =
            object : LifecycleOwner {
                override val lifecycle: Lifecycle
                    get() = lifecycleRegistry
            }
        lifecycleRegistry =
            LifecycleRegistry.createUnsafe(lifecycleOwner).apply {
                currentState = Lifecycle.State.STARTED
            }

        composeRule.setContent {
            EasyTierTheme {
                TomlQrScannerDialog(
                    onDismiss = {},
                    onDecodedToml = {},
                    hostLifecycleOwner = lifecycleOwner,
                )
            }
        }

        // Simulate ON_RESUME after camera permission was requested and permanently denied
        // (Robolectric's default shouldShowRequestPermissionRationale returns false).
        composeRule.runOnIdle {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_open_settings))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        val startedIntent = shadowOf(app).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, startedIntent.action)
        assertEquals("package:${context.packageName}", startedIntent.dataString)

        // Grant camera permission in App Settings and return to the app (ON_RESUME).
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        composeRule.runOnIdle {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_open_settings))
            .assertDoesNotExist()
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_camera_permission_title))
            .assertDoesNotExist()
    }

    @Test
    fun scannerDialogShowsCameraUnavailableHeadingAndRetriesCameraBind() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        val bindAttempts = AtomicInteger(0)

        composeRule.setContent {
            EasyTierTheme {
                TomlQrScannerDialog(
                    onDismiss = {},
                    onDecodedToml = {},
                    cameraPreview = { _, onCameraError, _, _ ->
                        val attempt =
                            androidx.compose.runtime.remember {
                                bindAttempts.incrementAndGet()
                            }
                        if (attempt == 1) {
                            LaunchedEffect(Unit) {
                                onCameraError()
                            }
                        } else {
                            Text("fake-camera-ready")
                        }
                    },
                )
            }
        }

        val unavailableTitle = context.getString(R.string.toml_qr_camera_unavailable_title)
        val retryLabel = context.getString(R.string.toml_qr_camera_retry)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(unavailableTitle).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(unavailableTitle).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_camera_permission_title))
            .assertDoesNotExist()
        composeRule
            .onNodeWithText(retryLabel)
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("fake-camera-ready").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, bindAttempts.get())
        composeRule.onNodeWithText(unavailableTitle).assertDoesNotExist()
    }

    @Test
    fun galleryNonTomlQrKeepsScannerOpenAndShowsInvalidPayloadBanner() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)

        val nonTomlText = "https://example.com/unrelated-qr"
        val qrBitmap = TomlQrImageHelper.renderQrBitmap(nonTomlText, sizePx = 256).getOrThrow()
        val pngBytes =
            ByteArrayOutputStream().use { out ->
                qrBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray()
            }
        qrBitmap.recycle()

        val imageUri = Uri.parse("content://com.easytier.android.test/unrelated-qr.png")
        shadowOf(context.contentResolver).registerInputStream(imageUri, ByteArrayInputStream(pngBytes))

        var pickRequestCode: Int? = null
        val fakeRegistry =
            object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    if (contract is androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia) {
                        pickRequestCode = requestCode
                    }
                }
            }
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = fakeRegistry
            }

        var decodedCount = 0
        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    TomlQrScannerDialog(
                        onDismiss = {},
                        onDecodedToml = { decodedCount++ },
                    )
                }
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_pick_image))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val requestCode = pickRequestCode
        assertNotNull(requestCode)
        composeRule.runOnIdle {
            fakeRegistry.dispatchResult(requestCode!!, imageUri)
        }

        val invalidMsg = context.getString(R.string.toml_qr_invalid_payload)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(invalidMsg).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(invalidMsg).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_scanner_title)).assertIsDisplayed()
        assertEquals(0, decodedCount)
    }

    @Test
    fun exportModeShowsProgressIndicatorWhileGeneratingPayload() {
        val buildStarted = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val network =
            SavedNetwork(
                id = "net-loading",
                config =
                    NetworkConfig(
                        networkName = "alpha-net",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
            )

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalExportPayloadBuilder provides { nets, scope ->
                        buildStarted.countDown()
                        allowFinish.await(5, TimeUnit.SECONDS)
                        buildExportPayload(nets, scope)
                    },
                ) {
                    TomlIoScreen(
                        networks = listOf(network),
                        onBack = {},
                        onImported = {},
                        initialMode = TomlIoMode.Export,
                        initialNetworkId = network.id,
                    )
                }
            }
        }

        assertTrue(buildStarted.await(5, TimeUnit.SECONDS))
        val loadingDesc = context.getString(R.string.toml_export_loading)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithContentDescription(loadingDesc).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription(loadingDesc).assertIsDisplayed()

        allowFinish.countDown()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("alpha-net.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription(loadingDesc).assertDoesNotExist()
    }

    @Test
    fun importModeShowsLoadingIndicatorDuringFileReadAndHandlesRapidReselection() {
        val firstStarted = CountDownLatch(1)
        val firstRelease = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val secondRelease = CountDownLatch(1)

        fun blockingTomlStream(
            started: CountDownLatch,
            release: CountDownLatch,
            toml: String,
        ): InputStream {
            val delegate = ByteArrayInputStream(toml.toByteArray(Charsets.UTF_8))
            return object : InputStream() {
                private var unblocked = false

                private fun awaitRelease() {
                    if (!unblocked) {
                        unblocked = true
                        started.countDown()
                        release.await(5, TimeUnit.SECONDS)
                    }
                }

                override fun read(): Int {
                    awaitRelease()
                    return delegate.read()
                }

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    awaitRelease()
                    return delegate.read(b, off, len)
                }
            }
        }

        val firstUri = Uri.parse("content://com.easytier.android.test/first.toml")
        val secondUri = Uri.parse("content://com.easytier.android.test/second.toml")
        shadowOf(context.contentResolver).registerInputStream(
            firstUri,
            blockingTomlStream(
                started = firstStarted,
                release = firstRelease,
                toml = "[network_identity]\nnetwork_name = \"first-net\"\n",
            ),
        )
        shadowOf(context.contentResolver).registerInputStream(
            secondUri,
            blockingTomlStream(
                started = secondStarted,
                release = secondRelease,
                toml = "[network_identity]\nnetwork_name = \"second-net\"\n",
            ),
        )

        var lastRequestCode: Int? = null
        val fakeRegistry =
            object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    if (contract is androidx.activity.result.contract.ActivityResultContracts.OpenDocument) {
                        lastRequestCode = requestCode
                    }
                }
            }
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = fakeRegistry
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    TomlIoScreen(
                        networks = emptyList(),
                        onBack = {},
                        onImported = {},
                        initialMode = TomlIoMode.Import,
                    )
                }
            }
        }

        val chooseFileLabel = context.getString(R.string.toml_choose_file)
        val loadingLabel = context.getString(R.string.toml_import_loading)

        // Start first file read
        composeRule.onNodeWithText(chooseFileLabel).performClick()
        composeRule.waitForIdle()
        val firstRequestCode = lastRequestCode
        assertNotNull(firstRequestCode)
        composeRule.runOnIdle {
            fakeRegistry.dispatchResult(firstRequestCode!!, firstUri)
        }
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(loadingLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(loadingLabel).assertIsDisplayed()
        composeRule
            .onAllNodes(hasText(context.getString(R.string.common_import)) and hasClickAction())
            .onLast()
            .assertIsNotEnabled()

        // Rapidly re-select a second file before the first completes
        composeRule.onNodeWithText(chooseFileLabel).performClick()
        composeRule.waitForIdle()
        val secondRequestCode = lastRequestCode
        assertNotNull(secondRequestCode)
        composeRule.runOnIdle {
            fakeRegistry.dispatchResult(secondRequestCode!!, secondUri)
        }
        assertTrue(secondStarted.await(5, TimeUnit.SECONDS))

        // Unblock the cancelled first read: loading indicator must stay visible for the second read
        firstRelease.countDown()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(loadingLabel).assertIsDisplayed()

        // Unblock the second read: loading clears and second file content appears
        secondRelease.countDown()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(loadingLabel).fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("second-net", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(loadingLabel).assertDoesNotExist()
    }

    @Test
    fun zipShareDebouncesRapidDoubleTapsWhileInFlight() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val networks =
            listOf(
                SavedNetwork(
                    id = "net-1",
                    config = NetworkConfig(networkName = "alpha-net", networkingMethod = NetworkingMethod.Standalone),
                ),
                SavedNetwork(
                    id = "net-2",
                    config = NetworkConfig(networkName = "beta-net", networkingMethod = NetworkingMethod.Standalone),
                ),
            )
        val prepareCalls = AtomicInteger(0)
        val prepareStarted = CountDownLatch(1)
        val deferred = CompletableDeferred<Result<Intent>>()

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalZipShareIntentPreparer provides { _, _, fileName ->
                        prepareCalls.incrementAndGet()
                        prepareStarted.countDown()
                        deferred.await()
                    },
                ) {
                    TomlIoScreen(
                        networks = networks,
                        onBack = {},
                        onImported = {},
                        initialMode = TomlIoMode.Export,
                        initialNetworkId = EXPORT_SCOPE_ALL,
                    )
                }
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_export_all))
            .assertIsDisplayed()
            .performClick()

        val shareDesc = context.getString(R.string.toml_share)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithContentDescription(shareDesc)
                .fetchSemanticsNodes()
                .isNotEmpty() &&
                composeRule
                    .onAllNodesWithText(context.getString(R.string.toml_zip_contents_title))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }

        val shareNode = composeRule.onNodeWithContentDescription(shareDesc)
        shareNode.assertIsEnabled()
        shareNode.performClick()
        assertTrue(prepareStarted.await(5, TimeUnit.SECONDS))
        composeRule.waitForIdle()

        shareNode.assertIsNotEnabled()
        assertEquals(1, prepareCalls.get())

        deferred.complete(
            Result.success(
                Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                },
            ),
        )

        var startedIntent: Intent? = null
        val deadlineMs = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadlineMs) {
            shadowOf(Looper.getMainLooper()).idle()
            startedIntent = shadowOf(app).nextStartedActivity
            if (startedIntent != null) break
            Thread.sleep(25L)
        }
        assertNotNull(startedIntent)
        assertEquals(Intent.ACTION_CHOOSER, startedIntent?.action)
        assertEquals(null, shadowOf(app).nextStartedActivity)
        assertEquals(1, prepareCalls.get())

        composeRule.waitUntil(timeoutMillis = 5_000) {
            try {
                shareNode.assertIsEnabled()
                true
            } catch (_: AssertionError) {
                false
            }
        }
    }

    @Test
    fun qrExportSheetSharePngDebouncesRapidDoubleTapsWhileInFlight() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prepareCalls = AtomicInteger(0)
        val prepareStarted = CountDownLatch(1)
        val deferred = CompletableDeferred<Result<Intent>>()

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalQrPngShareIntentPreparer provides { _, _, _ ->
                        prepareCalls.incrementAndGet()
                        prepareStarted.countDown()
                        deferred.await()
                    },
                ) {
                    TomlQrExportSheet(
                        networkName = "office-mesh",
                        toml = "[network_identity]\nnetwork_name = \"office-mesh\"\n",
                        suggestedPngFileName = "office-mesh.png",
                        palette = LightTomlPalette,
                        onDismiss = {},
                    )
                }
            }
        }

        val shareLabel = context.getString(R.string.toml_qr_share_image)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodes(hasText(shareLabel) and isEnabled())
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        val shareNode = composeRule.onNodeWithText(shareLabel)
        shareNode.performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(prepareStarted.await(5, TimeUnit.SECONDS))
        composeRule.waitForIdle()

        shareNode.assertIsNotEnabled()
        assertEquals(1, prepareCalls.get())

        deferred.complete(
            Result.success(
                Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                },
            ),
        )

        var startedIntent: Intent? = null
        val deadlineMs = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadlineMs) {
            shadowOf(Looper.getMainLooper()).idle()
            startedIntent = shadowOf(app).nextStartedActivity
            if (startedIntent != null) break
            Thread.sleep(25L)
        }
        assertNotNull(startedIntent)
        assertEquals(Intent.ACTION_CHOOSER, startedIntent?.action)
        assertEquals(null, shadowOf(app).nextStartedActivity)
        assertEquals(1, prepareCalls.get())

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodes(hasText(shareLabel) and isEnabled())
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    @Test
    fun qrScannerDisablesFallbackGalleryButtonAndBlocksReentryWhileDecodingImage() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)

        val pickerLaunches = AtomicInteger(0)
        val decodeStarted = CountDownLatch(1)
        val decodeDeferred = CompletableDeferred<Result<String?>>()
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry =
                    object : ActivityResultRegistry() {
                        override fun <I, O> onLaunch(
                            requestCode: Int,
                            contract: ActivityResultContract<I, O>,
                            input: I,
                            options: ActivityOptionsCompat?,
                        ) {
                            when (contract) {
                                is androidx.activity.result.contract.ActivityResultContracts.RequestPermission -> {
                                    dispatchResult(requestCode, false)
                                }

                                is androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia -> {
                                    pickerLaunches.incrementAndGet()
                                    dispatchResult(requestCode, Uri.parse("content://test/qr.png"))
                                }
                            }
                        }
                    }
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    TomlQrScannerDialog(
                        onDismiss = {},
                        onDecodedToml = {},
                        decodeQrFromUri = { _, _ ->
                            decodeStarted.countDown()
                            decodeDeferred.await()
                        },
                    )
                }
            }
        }

        val pickLabel = context.getString(R.string.toml_qr_pick_image)
        val pickButton = composeRule.onNode(hasText(pickLabel) and hasClickAction())
        pickButton.assertIsDisplayed().assertIsEnabled()

        pickButton.performClick()
        assertTrue(decodeStarted.await(5, TimeUnit.SECONDS))
        composeRule.waitForIdle()

        // Button must be disabled while isDecodingImage is true, and forced click action must not re-launch picker
        pickButton.assertIsNotEnabled()
        assertEquals(1, pickerLaunches.get())

        decodeDeferred.complete(Result.success(null))
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodes(hasText(pickLabel) and isEnabled())
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(1, pickerLaunches.get())
    }

    @Test
    fun qrScannerDisablesOverlayGalleryButtonWhileDecodingImage() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)

        val pickerLaunches = AtomicInteger(0)
        val decodeStarted = CountDownLatch(1)
        val decodeDeferred = CompletableDeferred<Result<String?>>()
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry =
                    object : ActivityResultRegistry() {
                        override fun <I, O> onLaunch(
                            requestCode: Int,
                            contract: ActivityResultContract<I, O>,
                            input: I,
                            options: ActivityOptionsCompat?,
                        ) {
                            if (contract is androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia) {
                                pickerLaunches.incrementAndGet()
                                dispatchResult(requestCode, Uri.parse("content://test/qr-overlay.png"))
                            }
                        }
                    }
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    TomlQrScannerDialog(
                        onDismiss = {},
                        onDecodedToml = {},
                        decodeQrFromUri = { _, _ ->
                            decodeStarted.countDown()
                            decodeDeferred.await()
                        },
                        cameraPreview = { _, _, _, _ -> },
                    )
                }
            }
        }

        val pickLabel = context.getString(R.string.toml_qr_pick_image)
        val pickButton = composeRule.onNode(hasText(pickLabel) and hasClickAction())
        pickButton.assertIsDisplayed().assertIsEnabled()

        pickButton.performClick()
        assertTrue(decodeStarted.await(5, TimeUnit.SECONDS))
        composeRule.waitForIdle()

        pickButton.assertIsNotEnabled()
        assertEquals(1, pickerLaunches.get())

        decodeDeferred.complete(Result.success(null))
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodes(hasText(pickLabel) and isEnabled())
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(1, pickerLaunches.get())
    }

    @Test
    fun tomlActionButtonExposesButtonRoleAndRespectsEnabledState() {
        var primaryClicks = 0
        var secondaryClicks = 0
        var disabledClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                Column {
                    TomlActionButton(
                        text = "Primary Action",
                        onClick = { primaryClicks++ },
                        palette = LightTomlPalette,
                        style = TomlActionButtonStyle.Primary,
                    )
                    TomlActionButton(
                        text = "Secondary Action",
                        onClick = { secondaryClicks++ },
                        palette = LightTomlPalette,
                        style = TomlActionButtonStyle.Secondary,
                    )
                    TomlActionButton(
                        text = "Disabled Secondary",
                        onClick = { disabledClicks++ },
                        palette = LightTomlPalette,
                        style = TomlActionButtonStyle.Secondary,
                        enabled = false,
                    )
                }
            }
        }

        val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

        composeRule
            .onNodeWithText("Primary Action")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assert(isButton)
            .performClick()
        composeRule
            .onNodeWithText("Secondary Action")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assert(isButton)
            .performClick()
        composeRule
            .onNodeWithText("Disabled Secondary")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assert(isButton)
            .performClick()

        assertEquals(1, primaryClicks)
        assertEquals(1, secondaryClicks)
        assertEquals(0, disabledClicks)
    }

    @Test
    fun exportSecondaryActionButtonsExposeButtonRoleAndCopyFeedback() {
        val networks =
            listOf(
                SavedNetwork(
                    id = "net-1",
                    config = NetworkConfig(networkName = "alpha-net", networkingMethod = NetworkingMethod.Standalone),
                ),
                SavedNetwork(
                    id = "net-2",
                    config = NetworkConfig(networkName = "beta-net", networkingMethod = NetworkingMethod.Standalone),
                ),
            )

        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = networks,
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Export,
                    initialNetworkId = "net-1",
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("alpha-net.toml").fetchSemanticsNodes().isNotEmpty()
        }

        val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val qrLabel = context.getString(R.string.toml_qr_export_action)
        val copyLabel = context.getString(R.string.common_copy)
        val copiedLabel = context.getString(R.string.common_copied)
        val saveLabel = context.getString(R.string.common_save)

        composeRule
            .onNodeWithText(qrLabel)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assert(isButton)
        composeRule
            .onNodeWithText(saveLabel)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assert(isButton)
        composeRule
            .onNodeWithText(copyLabel)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assert(isButton)
            .performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(copiedLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(copiedLabel).assertIsDisplayed().assert(isButton)

        // Switch to ZIP export scope and verify ZIP Share button exposes Role.Button and is enabled.
        composeRule
            .onNodeWithText(context.getString(R.string.toml_export_all))
            .assertIsDisplayed()
            .performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText(context.getString(R.string.toml_zip_contents_title))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        val shareLabel = context.getString(R.string.toml_share)
        composeRule
            .onNode(hasText(shareLabel) and isButton)
            .assertIsDisplayed()
            .assertIsEnabled()
        composeRule
            .onNode(hasText(saveLabel) and isButton)
            .assertIsDisplayed()
            .assertIsEnabled()
    }
}
