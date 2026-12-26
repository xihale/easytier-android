package com.easytier.android.ui.screens.editor

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class EditorDefaultsAndValidationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `nextDefaultNetworkName selects first unused default name`() {
        assertEquals("default", nextDefaultNetworkName(emptyList()))
        assertEquals("default", nextDefaultNetworkName(listOf("home", "work")))
        assertEquals("default-2", nextDefaultNetworkName(listOf("default")))
        assertEquals("default-3", nextDefaultNetworkName(listOf("default", "default-2")))
        assertEquals("default-2", nextDefaultNetworkName(listOf("default", "default-3")))
        assertEquals("default-2", nextDefaultNetworkName(listOf(" default ")))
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
    fun `EditorViewModel prefills defaults, rejects blank publicServerUrl, assigns default-2, and allows Standalone`() {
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
        assertEquals("default", firstDraft.config.networkName)
        assertEquals(NetworkConfig.OFFICIAL_PUBLIC_SERVER, firstDraft.config.publicServerUrl)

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

        // Second new network gets "default-2" and saves without duplicate-name collision
        val vm2 = EditorViewModel(container)
        vm2.load(null)
        waitForMainCondition { vm2.network.value != null }
        assertEquals(
            "default-2",
            vm2.network.value!!
                .config.networkName,
        )
        assertEquals(
            NetworkConfig.OFFICIAL_PUBLIC_SERVER,
            vm2.network.value!!
                .config.publicServerUrl,
        )

        var savedId2: String? = null
        vm2.save(startEnabled = false) { savedId2 = it }
        waitForMainCondition { savedId2 != null }
        assertNull(vm2.saveError.value)

        // Switching to Standalone with DHCP enabled is rejected until DHCP is turned off with static IPv4
        val vm3 = EditorViewModel(container)
        vm3.load(null)
        waitForMainCondition { vm3.network.value != null }
        assertEquals(
            "default-3",
            vm3.network.value!!
                .config.networkName,
        )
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
            vm3.fieldErrors.value[com.easytier.android.core.validation.ConfigValidator.DHCP],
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
