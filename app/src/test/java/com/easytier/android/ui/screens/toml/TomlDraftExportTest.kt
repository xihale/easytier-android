package com.easytier.android.ui.screens.toml

import com.easytier.android.ExportDraftHolderViewModel
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.SplitTunnelOverride
import com.easytier.android.data.store.SplitTunnelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TomlDraftExportTest {
    private fun sampleNetwork(
        id: String,
        name: String,
        secret: String = "",
        hostname: String? = null,
    ): SavedNetwork =
        SavedNetwork(
            id = id,
            config =
                NetworkConfig(
                    instanceId = id,
                    networkName = name,
                    networkSecret = secret,
                    hostname = hostname,
                ),
        )

    @Test
    fun unsavedNewNetworkDraftExportsInsteadOfFallingBackToFirstPersistedNetwork() {
        val persisted =
            listOf(
                sampleNetwork(id = "saved-1", name = "office-mesh", secret = "old-secret"),
                sampleNetwork(id = "saved-2", name = "home-mesh", secret = "home-secret"),
            )
        val newDraft =
            sampleNetwork(
                id = "unsaved-new-id",
                name = "brand-new-draft",
                secret = "draft-secret",
                hostname = "pixel-draft",
            )

        val effective = mergeDraftNetwork(persisted, newDraft)
        val scope = resolveInitialExportScope(effective, newDraft.id)
        val payload = buildExportPayload(effective, scope)

        assertEquals(3, effective.size)
        assertEquals(newDraft.id, scope)
        assertTrue(payload.toml.contains("network_name = \"brand-new-draft\""))
        assertTrue(payload.toml.contains("network_secret = \"draft-secret\""))
        assertTrue(payload.toml.contains("hostname = \"pixel-draft\""))
        assertFalse(payload.toml.contains("office-mesh"))
        assertEquals("brand-new-draft.toml", payload.fileName)
    }

    @Test
    fun unsavedNewNetworkDraftExportsWhenPersistedStorageIsEmpty() {
        val newDraft =
            sampleNetwork(
                id = "only-draft-id",
                name = "first-ever-network",
                secret = "s3cr3t",
            )

        val effective = mergeDraftNetwork(emptyList(), newDraft)
        val scope = resolveInitialExportScope(effective, newDraft.id)
        val payload = buildExportPayload(effective, scope)

        assertEquals(1, effective.size)
        assertEquals(newDraft.id, scope)
        assertTrue(payload.toml.isNotBlank())
        assertTrue(payload.toml.contains("network_name = \"first-ever-network\""))
        assertTrue(payload.toml.contains("network_secret = \"s3cr3t\""))
        assertEquals("first-ever-network.toml", payload.fileName)
    }

    @Test
    fun dirtyExistingNetworkDraftReplacesStalePersistedEntryInPlace() {
        val persistedFirst = sampleNetwork(id = "saved-1", name = "office-mesh", secret = "v1")
        val persistedSecond = sampleNetwork(id = "saved-2", name = "lab-mesh", secret = "lab-v1")
        val dirtyFirst =
            persistedFirst.copy(
                config =
                    persistedFirst.config.copy(
                        networkName = "office-mesh-edited",
                        networkSecret = "v2-unsaved",
                        hostname = "edited-host",
                    ),
            )

        val effective = mergeDraftNetwork(listOf(persistedFirst, persistedSecond), dirtyFirst)
        val scope = resolveInitialExportScope(effective, dirtyFirst.id)
        val payload = buildExportPayload(effective, scope)

        assertEquals(2, effective.size)
        assertEquals(dirtyFirst, effective[0])
        assertEquals(persistedSecond, effective[1])
        assertEquals(dirtyFirst.id, scope)
        assertTrue(payload.toml.contains("network_name = \"office-mesh-edited\""))
        assertTrue(payload.toml.contains("network_secret = \"v2-unsaved\""))
        assertTrue(payload.toml.contains("hostname = \"edited-host\""))
        assertFalse(payload.toml.contains("\"v1\""))
        assertEquals("office-mesh-edited.toml", payload.fileName)
    }

    @Test
    fun nullDraftPreservesExistingPersistedExportBehavior() {
        val persisted =
            listOf(
                sampleNetwork(id = "saved-1", name = "office-mesh"),
                sampleNetwork(id = "saved-2", name = "home-mesh"),
            )

        val effective = mergeDraftNetwork(persisted, draftNetwork = null)
        val scope = resolveInitialExportScope(effective, initialNetworkId = "saved-2")
        val payload = buildExportPayload(effective, scope)

        assertEquals(persisted, effective)
        assertEquals("saved-2", scope)
        assertTrue(payload.toml.contains("network_name = \"home-mesh\""))
    }

    @Test
    fun exportDraftHolderConsumesOnlyMatchingIdAndClearsAfterConsume() {
        val holder = ExportDraftHolderViewModel()
        val draft = sampleNetwork(id = "draft-42", name = "mesh-42")

        holder.setPendingDraft(draft)

        // Non-matching ID must neither receive nor discard the pending draft.
        assertNull(holder.consumePendingDraft("other-id"))
        assertNull(holder.consumePendingDraft(null))

        // Matching ID consumes the draft once.
        assertEquals(draft, holder.consumePendingDraft("draft-42"))
        assertNull(holder.consumePendingDraft("draft-42"))

        // Explicit clear removes any pending draft.
        holder.setPendingDraft(draft)
        holder.clearPendingDraft()
        assertNull(holder.consumePendingDraft("draft-42"))
    }

    @Test
    fun exportingNetworkWithSplitTunnelOverrideProducesValidTomlWithoutAndroidKeys() {
        val workDraft =
            sampleNetwork(
                id = "work-1",
                name = "work-vpn",
                secret = "corp-secret",
            ).copy(
                splitTunnelOverride =
                    SplitTunnelOverride(
                        mode = SplitTunnelMode.Include,
                        apps = setOf("com.slack", "com.google.android.gm", "com.github.android"),
                    ),
            )

        val payload = buildExportPayload(listOf(workDraft), workDraft.id)

        assertTrue(payload.toml.contains("network_name = \"work-vpn\""))
        assertTrue(payload.toml.contains("network_secret = \"corp-secret\""))
        assertFalse(payload.toml.contains("split_tunnel"))
        assertFalse(payload.toml.contains("splitTunnel"))
        assertFalse(payload.toml.contains("com.slack"))
        assertFalse(payload.toml.contains("com.github.android"))
    }
}
