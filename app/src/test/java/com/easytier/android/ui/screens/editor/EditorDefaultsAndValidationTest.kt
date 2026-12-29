package com.easytier.android.ui.screens.editor

import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.core.toml.TomlGenerator
import com.easytier.android.core.validation.ConfigValidator
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecretAuthenticator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.security.SecureRandom

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class EditorDefaultsAndValidationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `nextDefaultNetworkName generates unique non-default mesh name and avoids collisions`() {
        val pattern = Regex("^mesh-[0-9a-f]{8}$")
        val first = nextDefaultNetworkName(emptyList())
        assertTrue("Expected mesh-<8 hex> but got $first", pattern.matches(first))
        assertNotEquals("default", first.lowercase())

        // Deterministic RNG that yields the colliding bytes first, then distinct bytes
        var call = 0
        val scriptedRandom =
            object : SecureRandom() {
                override fun nextBytes(bytes: ByteArray) {
                    val fill = if (call++ == 0) 0xAB.toByte() else 0xCD.toByte()
                    bytes.fill(fill)
                }
            }
        val avoidingCollision = nextDefaultNetworkName(listOf(" mesh-abababab "), scriptedRandom)
        assertEquals("mesh-cdcdcdcd", avoidingCollision)
    }

    @Test
    fun `generateNetworkSecret creates non-blank alphanumeric secret`() {
        val first = generateNetworkSecret()
        val second = generateNetworkSecret()
        assertEquals(24, first.length)
        assertTrue(first.all { it.isLetterOrDigit() })
        assertNotEquals(first, second)
    }

    @Test
    fun `isUnprotectedPublicServerConfig flags blank secret or default name only on PublicServer`() {
        val protectedConfig =
            NetworkConfig(
                networkName = "mesh-1234abcd",
                networkSecret = "secret-value",
                networkingMethod = NetworkingMethod.PublicServer,
                publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
            )
        assertFalse(isUnprotectedPublicServerConfig(protectedConfig))
        assertTrue(isUnprotectedPublicServerConfig(protectedConfig.copy(networkSecret = null)))
        assertTrue(isUnprotectedPublicServerConfig(protectedConfig.copy(networkSecret = "   ")))
        assertTrue(isUnprotectedPublicServerConfig(protectedConfig.copy(networkName = "default")))
        assertTrue(isUnprotectedPublicServerConfig(protectedConfig.copy(networkName = " Default ")))
        assertFalse(
            isUnprotectedPublicServerConfig(
                protectedConfig.copy(
                    networkName = "default",
                    networkSecret = null,
                    networkingMethod = NetworkingMethod.Manual,
                ),
            ),
        )
        assertFalse(
            isUnprotectedPublicServerConfig(
                protectedConfig.copy(
                    networkName = "default",
                    networkSecret = null,
                    networkingMethod = NetworkingMethod.Standalone,
                ),
            ),
        )
    }

    @Test
    fun `newNetwork prefills OFFICIAL_PUBLIC_SERVER and generates valid peer TOML`() {
        val created = NetworksRepository.newNetwork()
        assertEquals(NetworkingMethod.PublicServer, created.config.networkingMethod)
        assertEquals(NetworkConfig.OFFICIAL_PUBLIC_SERVER, created.config.publicServerUrl)

        val toml = TomlGenerator.generate(created.config)
        assertTrue(toml.contains("[[peer]]"))
        assertTrue(toml.contains("uri = \"${NetworkConfig.OFFICIAL_PUBLIC_SERVER}\""))
    }

    @Test
    fun `legacy saved network with null publicServerUrl still deserializes cleanly`() {
        val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = false
            }
        val legacyJson = """{"id":"legacy-1","config":{"network_name":"legacy"}}"""
        val decoded = json.decodeFromString<SavedNetwork>(legacyJson)
        assertEquals("legacy-1", decoded.id)
        assertEquals("legacy", decoded.config.networkName)
        assertEquals(NetworkingMethod.PublicServer, decoded.config.networkingMethod)
        assertNull(decoded.config.networkSecret)
        assertNull(decoded.config.publicServerUrl)
    }

    @Test
    fun `PublicServerField displays inline validation error when error is set`() {
        val errorMsg = context.getString(R.string.editor_err_empty_public_server)
        composeRule.setContent {
            EasyTierTheme {
                PublicServerField(
                    publicServerUrl = "",
                    update = {},
                    error = errorMsg,
                )
            }
        }

        composeRule.onNodeWithText(errorMsg).assertIsDisplayed()
    }

    @Test
    fun `NetworkSecretField generate button creates fresh random secret and keeps it obfuscated`() {
        var config by mutableStateOf(
            NetworkConfig(
                networkName = "mesh-12345678",
                networkSecret = "initial-secret",
                networkingMethod = NetworkingMethod.PublicServer,
                publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
            ),
        )
        var authPrompts = 0
        val fakeAuth =
            SecretAuthenticator { _, _, _, _, onCancelledOrFailed ->
                authPrompts++
                onCancelledOrFailed()
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                    NetworkSecretField(
                        networkSecret = config.networkSecret,
                        update = { transform -> config = transform(config) },
                    )
                }
            }
        }

        val generateCd = context.getString(R.string.editor_secret_generate)
        val showCd = context.getString(R.string.editor_show)

        composeRule.onNodeWithContentDescription(generateCd).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val generated = config.networkSecret
        assertNotNull(generated)
        assertTrue(generated!!.isNotBlank())
        assertNotEquals("initial-secret", generated)

        // Secret remains masked and still gates reveal behind biometric auth
        composeRule.onNodeWithContentDescription(showCd).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, authPrompts)
        composeRule.onNodeWithContentDescription(showCd).assertIsDisplayed()
    }

    @Test
    fun `BasicTab shows privacy warning only for unprotected PublicServer configs`() {
        var config by mutableStateOf(
            NetworkConfig(
                networkName = "mesh-12345678",
                networkSecret = "strong-secret",
                networkingMethod = NetworkingMethod.PublicServer,
                publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
            ),
        )

        composeRule.setContent {
            EasyTierTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BasicTab(
                        config = config,
                        update = { transform -> config = transform(config) },
                    )
                }
            }
        }

        // Protected PublicServer hides warning
        composeRule.onAllNodesWithTag(EDITOR_PUBLIC_PRIVACY_WARNING_TAG).assertCountEquals(0)

        // Clearing secret shows warning
        config = config.copy(networkSecret = null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(EDITOR_PUBLIC_PRIVACY_WARNING_TAG).assertIsDisplayed()

        // Restoring secret hides warning
        config = config.copy(networkSecret = "another-secret")
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(EDITOR_PUBLIC_PRIVACY_WARNING_TAG).assertCountEquals(0)

        // Setting default name (case-insensitive) shows warning
        config = config.copy(networkName = "Default")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(EDITOR_PUBLIC_PRIVACY_WARNING_TAG).assertIsDisplayed()

        // Switching to Manual hides warning
        config = config.copy(networkingMethod = NetworkingMethod.Manual, networkSecret = null)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(EDITOR_PUBLIC_PRIVACY_WARNING_TAG).assertCountEquals(0)

        // Switching to Standalone hides warning
        config = config.copy(networkingMethod = NetworkingMethod.Standalone, networkSecret = null)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(EDITOR_PUBLIC_PRIVACY_WARNING_TAG).assertCountEquals(0)
    }

    private fun waitForMainCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("Condition not satisfied within ${timeoutMs}ms")
            }
            Thread.sleep(10)
        }
    }

    @Test
    fun `NetworkEditorScreen confirms before saving unprotected PublicServer config and skips dialog for Manual`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val unprotected =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "default",
                    networkSecret = null,
                    networkingMethod = NetworkingMethod.PublicServer,
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
            )
        val manualUnprotected =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "manual-open",
                    networkSecret = null,
                    networkingMethod = NetworkingMethod.Manual,
                    peerUrls = listOf("tcp://203.0.113.10:11010"),
                ),
            )
        runBlocking {
            app.container.networksRepository.getAll().forEach {
                app.container.networksRepository.delete(it.id)
            }
            app.container.networksRepository.save(unprotected)
            app.container.networksRepository.save(manualUnprotected)
        }

        var currentNetworkId by mutableStateOf(unprotected.id)
        var savedCount = 0

        composeRule.setContent {
            EasyTierTheme {
                NetworkEditorScreen(
                    container = app.container,
                    networkId = currentNetworkId,
                    onBack = {},
                    onSaved = { savedCount++ },
                )
            }
        }

        val dialogTitle = context.getString(R.string.editor_public_privacy_dialog_title)
        val confirmText = context.getString(R.string.editor_public_privacy_dialog_confirm)
        val cancelText = context.getString(R.string.common_cancel)

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodesWithTag(EDITOR_SAVE_BUTTON_TAG).fetchSemanticsNodes().isNotEmpty()
        }

        // Tapping Save shows confirmation dialog; cancelling keeps user in editor without saving
        composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(dialogTitle).assertIsDisplayed()
        composeRule.onNodeWithText(cancelText).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(dialogTitle).assertCountEquals(0)
        assertEquals(0, savedCount)

        // Tapping Save & Enable also shows confirmation dialog; cancelling keeps user in editor
        composeRule.onNodeWithTag(EDITOR_PRIMARY_ACTION_BUTTON_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(dialogTitle).assertIsDisplayed()
        composeRule.onNodeWithText(cancelText).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(dialogTitle).assertCountEquals(0)
        assertEquals(0, savedCount)

        // Confirming completes the save
        composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(dialogTitle).assertIsDisplayed()
        composeRule.onNodeWithText(confirmText).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            savedCount == 1
        }
        assertEquals(1, savedCount)

        // Switching to Manual skips the privacy confirmation dialog and saves immediately
        currentNetworkId = manualUnprotected.id
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            savedCount == 2
        }
        composeRule.onAllNodesWithText(dialogTitle).assertCountEquals(0)
    }

    @Test
    fun `EditorViewModel prefills unique private credentials, rejects blank publicServerUrl, and allows Standalone`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val container = app.container

        // Clean any leftover networks in DataStore for isolation
        runBlocking {
            container.networksRepository.networks.first().forEach {
                container.networksRepository.delete(it.id)
            }
        }

        val vm1 = EditorViewModel(container)
        vm1.load(null)
        waitForMainCondition { vm1.network.value != null }

        val firstDraft = vm1.network.value!!
        assertTrue(firstDraft.config.networkName.startsWith("mesh-"))
        assertNotEquals("default", firstDraft.config.networkName.lowercase())
        assertFalse(firstDraft.config.networkSecret.isNullOrBlank())
        assertEquals(NetworkConfig.OFFICIAL_PUBLIC_SERVER, firstDraft.config.publicServerUrl)
        assertFalse(isUnprotectedPublicServerConfig(firstDraft.config))

        // Clearing publicServerUrl in PublicServer mode blocks save with inline error
        vm1.update { it.copy(publicServerUrl = "   ") }
        var savedId: String? = null
        vm1.save(startEnabled = false) { savedId = it }
        waitForMainCondition { vm1.fieldErrors.value[ConfigValidator.PUBLIC_SERVER_URL] != null }
        assertEquals(
            context.getString(R.string.editor_err_empty_public_server),
            vm1.fieldErrors.value[ConfigValidator.PUBLIC_SERVER_URL],
        )
        assertNull(savedId)

        // Restoring publicServerUrl clears the inline error and allows saving
        vm1.update { it.copy(publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER) }
        assertNull(vm1.fieldErrors.value[ConfigValidator.PUBLIC_SERVER_URL])
        vm1.save(startEnabled = false) { savedId = it }
        waitForMainCondition { savedId != null }
        assertNotNull(savedId)

        // Second new network gets a distinct generated name and secret without duplicate-name collision
        val vm2 = EditorViewModel(container)
        vm2.load(null)
        waitForMainCondition { vm2.network.value != null }
        val secondDraft = vm2.network.value!!
        assertTrue(secondDraft.config.networkName.startsWith("mesh-"))
        assertNotEquals(firstDraft.config.networkName, secondDraft.config.networkName)
        assertFalse(secondDraft.config.networkSecret.isNullOrBlank())
        assertNotEquals(firstDraft.config.networkSecret, secondDraft.config.networkSecret)
        assertEquals(
            NetworkConfig.OFFICIAL_PUBLIC_SERVER,
            secondDraft.config.publicServerUrl,
        )

        var savedId2: String? = null
        vm2.save(startEnabled = false) { savedId2 = it }
        waitForMainCondition { savedId2 != null }
        assertNull(vm2.saveError.value)

        // Switching to Standalone with DHCP enabled is rejected until DHCP is turned off with static IPv4
        val vm3 = EditorViewModel(container)
        vm3.load(null)
        waitForMainCondition { vm3.network.value != null }
        val thirdDraft = vm3.network.value!!
        assertTrue(thirdDraft.config.networkName.startsWith("mesh-"))
        assertNotEquals(firstDraft.config.networkName, thirdDraft.config.networkName)
        assertNotEquals(secondDraft.config.networkName, thirdDraft.config.networkName)
        vm3.update {
            it.copy(
                networkingMethod = NetworkingMethod.Standalone,
                publicServerUrl = null,
            )
        }
        var savedId3: String? = null
        vm3.save(startEnabled = false) { savedId3 = it }
        waitForMainCondition { vm3.saveError.value != null }
        assertNull(savedId3)
        assertNull(vm3.fieldErrors.value[ConfigValidator.PUBLIC_SERVER_URL])
        assertEquals(
            context.getString(R.string.editor_standalone_dhcp_warn),
            vm3.fieldErrors.value[ConfigValidator.DHCP],
        )

        // Turning off DHCP and setting a static IPv4 allows Standalone with null publicServerUrl to save cleanly
        vm3.update {
            it.copy(
                dhcp = false,
                virtualIpv4 = "10.126.126.1",
            )
        }
        vm3.save(startEnabled = false) { savedId3 = it }
        waitForMainCondition { savedId3 != null }
        assertNull(vm3.fieldErrors.value[ConfigValidator.PUBLIC_SERVER_URL])
        assertNull(vm3.saveError.value)
    }
}
