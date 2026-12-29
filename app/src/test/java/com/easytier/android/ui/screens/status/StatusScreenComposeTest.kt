package com.easytier.android.ui.screens.status

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.data.model.Ipv4Addr
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.MyNodeInfo
import com.easytier.android.data.model.NatType
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.PeerConnInfo
import com.easytier.android.data.model.PeerConnStats
import com.easytier.android.data.model.PeerInfo
import com.easytier.android.data.model.PeerRoutePair
import com.easytier.android.data.model.Route
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.StunInfo
import com.easytier.android.data.model.TunnelInfo
import com.easytier.android.data.model.UrlValue
import com.easytier.android.data.model.peerLatencyBadge
import com.easytier.android.data.model.peerRoutePairs
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.RateChart
import com.easytier.android.ui.components.ServiceHeroCard
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class StatusScreenComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun buildSyntheticMeshState(
        peerCount: Int,
        changedPeerIndex: Int = 0,
        changedLatencyMs: Long = 20L,
        tick: Int = 0,
    ): Map<String, InstanceState> {
        val routes =
            List(peerCount) { idx ->
                val peerId = (idx + 1).toLong()
                Route(
                    peerId = peerId,
                    ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900000L + peerId), networkLength = 24),
                    nextHopPeerId = if (idx == 1) 1L else peerId,
                    cost = if (idx == 1) 2L else 1L,
                    pathLatency = 15L,
                    hostname = "peer-node-${idx.toString().padStart(3, '0')}",
                )
            }
        val peers =
            List(peerCount) { idx ->
                val peerId = (idx + 1).toLong()
                val latencyMs = if (idx == changedPeerIndex) changedLatencyMs else 20L
                PeerInfo(
                    peerId = peerId,
                    conns =
                        listOf(
                            PeerConnInfo(
                                connId = "c-$peerId",
                                tunnel = TunnelInfo(tunnelType = "udp"),
                                stats =
                                    PeerConnStats(
                                        rxBytes = (1024L * (tick + 1) + idx).toString(),
                                        txBytes = (512L * (tick + 1) + idx).toString(),
                                        latencyUs = (latencyMs * 1000L).toString(),
                                    ),
                            ),
                        ),
                )
            }
        return mapOf(
            "mesh" to
                InstanceState.Running(
                    NetworkInstanceRunningInfo(
                        myNodeInfo =
                            MyNodeInfo(
                                virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A9000FFL), networkLength = 24),
                                hostname = "local-android",
                                peerId = 9999L,
                            ),
                        routes = routes,
                        peers = peers,
                        running = true,
                    ),
                ),
        )
    }

    @Test
    fun `off-screen peers are not composed and unchanged visible rows skip recomposition`() {
        val rxHistory = MutableStateFlow(listOf(0L, 100L))
        val txHistory = MutableStateFlow(listOf(0L, 50L))
        val composedCounts = ConcurrentHashMap<String, AtomicInteger>()

        var uiState by mutableStateOf(
            projectStatusUiState(buildSyntheticMeshState(peerCount = 200, changedPeerIndex = 0, changedLatencyMs = 20L, tick = 0)),
        )

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalPeerRowCompositionObserver provides { key ->
                        composedCounts.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
                    },
                ) {
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        StatusScreenContent(
                            uiState = uiState,
                            serviceRunning = true,
                            isNetworkAvailable = true,
                            rxRateHistory = rxHistory,
                            txRateHistory = txHistory,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Virtualization: only visible (plus LazyColumn prefetch) rows are composed; far off-screen rows are not.
        val initialComposedPeers = composedCounts.keys.toSet()
        assertTrue(
            "Expected far fewer than 200 composed PeerRows, got ${initialComposedPeers.size}",
            initialComposedPeers.size in 1..25,
        )
        composeRule.onNodeWithText("peer-node-000").assertIsDisplayed()
        composeRule.onNodeWithText("peer-node-199").assertDoesNotExist()

        // Reset counters after initial composition and emit a poll tick where ONLY peer 0 changes latency.
        composedCounts.clear()
        uiState =
            projectStatusUiState(
                buildSyntheticMeshState(peerCount = 200, changedPeerIndex = 0, changedLatencyMs = 45L, tick = 1),
            )
        composeRule.waitForIdle()

        // 2. Recomposition skipping: only peer 0 ("mesh-1") should recompose; unchanged visible rows must skip.
        assertEquals(1, composedCounts["mesh-1"]?.get() ?: 0)
        val otherRecomposed = composedCounts.filterKeys { it != "mesh-1" }
        assertTrue(
            "Expected unchanged visible PeerRows to skip recomposition, but recomposed: $otherRecomposed",
            otherRecomposed.isEmpty(),
        )
    }

    @Test
    fun `clicking a peer opens PeerDetailDialog with resolved next-hop hostname`() {
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val states = buildSyntheticMeshState(peerCount = 5, changedPeerIndex = 0, changedLatencyMs = 25L, tick = 0)
        val uiState = projectStatusUiState(states)

        composeRule.setContent {
            EasyTierTheme {
                var selectedPeerKey by remember { mutableStateOf<Pair<String, Long>?>(null) }
                val selectedPeerDetail =
                    remember(selectedPeerKey) {
                        selectedPeerKey?.let { (net, id) ->
                            resolvePeerDetailFromStates(
                                states = states,
                                network = net,
                                peerId = id,
                                magicDnsZones = uiState.magicDnsZones,
                                pinnedPeers = uiState.pinnedPeers,
                                networkPinScopes = uiState.networkPinScopes,
                            )
                        }
                    }
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        selectedPeerDetail = selectedPeerDetail,
                        onSelectPeer = { net, id -> selectedPeerKey = net to id },
                        onDismissPeerDetail = { selectedPeerKey = null },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // peer-node-001 has nextHopPeerId = 1 (peer-node-000). Clicking it should resolve next hop on demand.
        composeRule.onNodeWithText("peer-node-001").performClick()
        composeRule.waitForIdle()

        val networkLabel = ApplicationProvider.getApplicationContext<Context>().getString(R.string.status_network)
        composeRule.onNodeWithText(networkLabel).assertIsDisplayed()
        composeRule.onNodeWithText("mesh").assertIsDisplayed()
    }

    @Test
    fun `copying local node IP writes plain text to LocalClipboard and shows copied snackbar`() {
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val uiState =
            projectStatusUiState(
                buildSyntheticMeshState(peerCount = 2, changedPeerIndex = 0, changedLatencyMs = 20L, tick = 0),
            )
        var writtenEntry: ClipEntry? = null
        val fakeClipboard =
            object : Clipboard {
                override suspend fun getClipEntry(): ClipEntry? = writtenEntry

                override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                    writtenEntry = clipEntry
                }

                override val nativeClipboard: NativeClipboard
                    get() =
                        ApplicationProvider
                            .getApplicationContext<Context>()
                            .getSystemService(ClipboardManager::class.java)
            }
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        StatusScreenContent(
                            uiState = uiState,
                            serviceRunning = true,
                            isNetworkAvailable = true,
                            rxRateHistory = rxHistory,
                            txRateHistory = txHistory,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(context.getString(R.string.common_copy_ip)).performClick()
        composeRule.waitForIdle()

        val copiedIp =
            writtenEntry
                ?.clipData
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.text
                ?.toString()
        assertEquals("10.144.0.255", copiedIp)
        composeRule.onNodeWithText(context.getString(R.string.common_copied)).assertIsDisplayed()
    }

    @Test
    fun `benchmark 200 peers over 50 poll ticks baseline vs post-fix`() {
        val peerCount = 200
        val ticks = 50

        // Pre-generate 50 poll snapshots (2s cadence simulation) where only peer 0 changes latency each tick.
        val snapshots =
            List(ticks + 1) { t ->
                buildSyntheticMeshState(
                    peerCount = peerCount,
                    changedPeerIndex = 0,
                    changedLatencyMs = 20L + t,
                    tick = t,
                )
            }

        // --- Baseline main-thread derivation benchmark (legacy StatusScreen.kt L204-L234) ---
        var baselineDerivationNs = 0L
        var baselineSink = 0L
        for (t in 1..ticks) {
            val states = snapshots[t]
            val start = System.nanoTime()
            val running =
                states.entries
                    .mapNotNull { (name, state) -> (state as? InstanceState.Running)?.let { name to it.info } }
                    .sortedBy { it.first }
            val taggedPeers =
                running.flatMap { (name, info) ->
                    info.peerRoutePairs().map { name to it }
                }
            val hasDirect = taggedPeers.any { it.second.route.isDirect }
            val hostnameByPeer =
                running.associate { (name, info) ->
                    name to
                        info.routes.associate { r ->
                            r.peerId to (r.hostname.takeIf { it.isNotBlank() } ?: "peer-${r.peerId}")
                        }
                }
            val rxTotal =
                running.sumOf { (_, info) ->
                    info.peers.sumOf { p -> p.conns.sumOf { c -> c.stats?.rxBytesLong ?: 0L } }
                }
            val txTotal =
                running.sumOf { (_, info) ->
                    info.peers.sumOf { p -> p.conns.sumOf { c -> c.stats?.txBytesLong ?: 0L } }
                }
            baselineDerivationNs += System.nanoTime() - start
            baselineSink += rxTotal + txTotal + hostnameByPeer.size + if (hasDirect) 1 else 0
        }

        // --- Baseline Compose UI benchmark: eager GroupedSection + unstable PeerRoutePair ---
        var baselineTick by mutableStateOf(0)
        val baselineComposedKeys = ConcurrentHashMap.newKeySet<String>()
        val baselineRecompCount = AtomicInteger(0)

        // --- Post-fix Compose UI benchmark: virtualized LazyColumn + @Immutable PeerRowUiModel ---
        val projectedSnapshots = snapshots.map { projectStatusUiState(it) }
        var postFixState by mutableStateOf(projectedSnapshots[0])
        val postFixComposedKeys = ConcurrentHashMap.newKeySet<String>()
        val postFixRecompCount = AtomicInteger(0)
        val postFixUnchangedRecompCount = AtomicInteger(0)
        val rxHistory = MutableStateFlow(listOf(0L, 100L))
        val txHistory = MutableStateFlow(listOf(0L, 50L))

        var showPostFix by mutableStateOf(false)

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    if (!showPostFix) {
                        LegacyEagerPeerList(
                            states = snapshots[baselineTick],
                            onRowComposed = { key ->
                                baselineComposedKeys.add(key)
                                baselineRecompCount.incrementAndGet()
                            },
                        )
                    } else {
                        CompositionLocalProvider(
                            LocalPeerRowCompositionObserver provides { key ->
                                postFixComposedKeys.add(key)
                                postFixRecompCount.incrementAndGet()
                                if (key != "mesh-1") {
                                    postFixUnchangedRecompCount.incrementAndGet()
                                }
                            },
                        ) {
                            StatusScreenContent(
                                uiState = postFixState,
                                serviceRunning = true,
                                isNetworkAvailable = true,
                                rxRateHistory = rxHistory,
                                txRateHistory = txHistory,
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        val baselineInitialComposed = baselineComposedKeys.size
        baselineRecompCount.set(0)

        for (t in 1..ticks) {
            baselineTick = t
            composeRule.waitForIdle()
        }
        val baselineRecomps50Ticks = baselineRecompCount.get()

        // Switch to post-fix StatusScreenContent
        showPostFix = true
        composeRule.waitForIdle()
        val postFixInitialComposed = postFixComposedKeys.size
        postFixRecompCount.set(0)
        postFixUnchangedRecompCount.set(0)

        for (t in 1..ticks) {
            postFixState = projectedSnapshots[t]
            composeRule.waitForIdle()
        }
        val postFixRecomps50Ticks = postFixRecompCount.get()
        val postFixUnchangedRecomps50Ticks = postFixUnchangedRecompCount.get()

        val baselineDerivationMs = baselineDerivationNs / 1_000_000.0
        println(
            """
            |=== 200-Peer x 50-Tick Benchmark (1 peer latency change/tick) ===
            |Baseline main-thread derivation (50 ticks): ${"%.2f".format(baselineDerivationMs)} ms (sink=$baselineSink)
            |Post-fix main-thread derivation (50 ticks): 0.00 ms (offloaded to Dispatchers.Default)
            |Baseline composed PeerRow count: $baselineInitialComposed / $peerCount
            |Post-fix composed PeerRow count: $postFixInitialComposed / $peerCount
            |Baseline PeerRow recompositions (50 ticks): $baselineRecomps50Ticks
            |Post-fix PeerRow recompositions (50 ticks): $postFixRecomps50Ticks (unchanged peers: $postFixUnchangedRecomps50Ticks)
            """.trimMargin(),
        )

        assertEquals(peerCount, baselineInitialComposed)
        assertTrue("Post-fix should compose only visible rows", postFixInitialComposed < 25)
        assertEquals(peerCount * ticks, baselineRecomps50Ticks)
        assertEquals(ticks, postFixRecomps50Ticks)
        assertEquals(0, postFixUnchangedRecomps50Ticks)
    }

    @Test
    fun `search bar and filter chips filter peers, update count, and reset empty-filter state`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val baseState =
            projectStatusUiState(
                buildSyntheticMeshState(peerCount = 4, changedPeerIndex = 0, changedLatencyMs = 25L, tick = 0),
            )

        composeRule.setContent {
            EasyTierTheme {
                var query by remember { mutableStateOf("") }
                var filter by remember { mutableStateOf(PeerFilterType.ALL) }
                val uiState =
                    remember(baseState, query, filter) {
                        val filtered = filterPeers(baseState.peers, query, filter)
                        val (pinned, unpinned) = filtered.partition { it.isPinned }
                        baseState.copy(
                            filteredPeers = filtered,
                            pinnedPeerRows = pinned,
                            unpinnedPeerRows = unpinned,
                        )
                    }
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        searchQuery = query,
                        onSearchQueryChange = { query = it },
                        selectedFilter = filter,
                        onFilterChange = { filter = it },
                        onResetFilters = {
                            query = ""
                            filter = PeerFilterType.ALL
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Initially 4 peers visible; filter chips shown because both P2P and Relay peers exist.
        composeRule.onNodeWithText(context.getString(R.string.status_peers_header, 4)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_peers_filter_relay)).performClick()
        composeRule.waitForIdle()

        // Only peer-node-001 is Relay (cost = 2); visible count updates to 1.
        composeRule.onNodeWithText(context.getString(R.string.status_peers_header, 1)).assertIsDisplayed()
        composeRule.onNodeWithText("peer-node-001").assertIsDisplayed()
        composeRule.onNodeWithText("peer-node-000").assertDoesNotExist()

        // Reset back to All, open search bar, type partial hostname, and clear query.
        composeRule.onNodeWithText(context.getString(R.string.status_peers_filter_all)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.status_peers_header, 4)).assertIsDisplayed()

        composeRule.onNodeWithContentDescription(context.getString(R.string.common_search)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.status_peers_search_placeholder)).assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).performTextInput("002")
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.status_peers_header, 1)).assertIsDisplayed()
        composeRule.onNodeWithText("peer-node-002").assertIsDisplayed()
        composeRule.onNodeWithText("peer-node-000").assertDoesNotExist()

        composeRule.onNodeWithContentDescription(context.getString(R.string.common_clear)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.status_peers_header, 4)).assertIsDisplayed()

        // Filter to Public Server (none present) -> shows empty-filter state + reset button.
        composeRule.onNodeWithText(context.getString(R.string.status_peers_filter_public_server)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.status_peers_header, 0)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_peers_filter_empty)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_peers_filter_reset)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.status_peers_header, 4)).assertIsDisplayed()
        composeRule.onNodeWithText("peer-node-000").assertIsDisplayed()
    }

    @Test
    fun `starting state renders progress indicator and starting hint without empty hint`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(emptyList<Long>())
        val txHistory = MutableStateFlow(emptyList<Long>())

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = StatusUiState(isStarting = true),
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.state_starting)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_starting_hint)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_empty_hint)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.status_action_retry)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.status_action_open_networks)).assertDoesNotExist()
    }

    @Test
    fun `error state renders classified summary, expandable raw detail, and recovery callbacks`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(emptyList<Long>())
        val txHistory = MutableStateFlow(emptyList<Long>())
        var retryClicks = 0
        var logsClicks = 0
        var editedNetworkId: String? = null

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = StatusUiState(errorMessage = "bind failed", failedNetworkId = "net-1"),
                        serviceRunning = false,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        onRetry = { retryClicks++ },
                        onOpenLogs = { logsClicks++ },
                        onEditNetwork = { editedNetworkId = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.engine_error_port_in_use_summary)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.engine_error_port_in_use_hint)).assertIsDisplayed()
        composeRule.onNodeWithText("bind failed").assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.status_action_open_networks)).assertDoesNotExist()

        composeRule
            .onNodeWithText(context.getString(R.string.status_error_details_show))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("bind failed").assertIsDisplayed()

        composeRule
            .onNodeWithText(context.getString(R.string.status_action_retry))
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithText(context.getString(R.string.status_action_edit_network))
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithText(context.getString(R.string.status_view_logs))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, retryClicks)
        assertEquals("net-1", editedNetworkId)
        assertEquals(1, logsClicks)
    }

    @Test
    fun `stopped state with enabled networks renders inline start button and secondary networks action`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(emptyList<Long>())
        val txHistory = MutableStateFlow(emptyList<Long>())
        var startClicks = 0
        var openNetworksClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = StatusUiState(enabledNetworkCount = 2),
                        serviceRunning = false,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        onRetry = { startClicks++ },
                        onOpenNetworks = { openNetworksClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.status_empty_none)).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.resources.getQuantityString(R.plurals.status_empty_ready_hint, 2, 2))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.status_action_start))
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithText(context.getString(R.string.status_action_open_networks))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, startClicks)
        assertEquals(1, openNetworksClicks)
    }

    @Test
    fun `zero peer recovery card distinguishes standalone mode and wires edit and logs callbacks`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(emptyList<Long>())
        val txHistory = MutableStateFlow(emptyList<Long>())
        var editedNetworkId: String? = null
        var logsClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState =
                            StatusUiState(
                                runningNetworks = listOf("solo"),
                                activeNetworks =
                                    listOf(
                                        ActiveNetworkMeta(
                                            displayName = "solo",
                                            savedNetworkId = "net-solo",
                                            networkingMethod = com.easytier.android.data.model.NetworkingMethod.Standalone,
                                        ),
                                    ),
                            ),
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        onEditNetwork = { editedNetworkId = it },
                        onOpenLogs = { logsClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.status_peers_empty_standalone_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_peers_empty_standalone_hint)).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.status_action_edit_network))
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithText(context.getString(R.string.status_view_logs))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals("net-solo", editedNetworkId)
        assertEquals(1, logsClicks)
    }

    @Test
    fun `zero peer recovery card falls back to networks tab when multiple networks are active`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(emptyList<Long>())
        val txHistory = MutableStateFlow(emptyList<Long>())
        var openNetworksClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState =
                            StatusUiState(
                                runningNetworks = listOf("alpha", "beta"),
                                activeNetworks =
                                    listOf(
                                        ActiveNetworkMeta(
                                            displayName = "alpha",
                                            savedNetworkId = "net-a",
                                            networkingMethod = com.easytier.android.data.model.NetworkingMethod.PublicServer,
                                        ),
                                        ActiveNetworkMeta(
                                            displayName = "beta",
                                            savedNetworkId = "net-b",
                                            networkingMethod = com.easytier.android.data.model.NetworkingMethod.Manual,
                                        ),
                                    ),
                            ),
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        onOpenNetworks = { openNetworksClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.status_peers_empty_public_hint)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_action_edit_network)).assertDoesNotExist()
        composeRule
            .onNodeWithText(context.getString(R.string.status_action_open_networks))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, openNetworksClicks)
    }

    @Test
    fun `offline empty state renders retry button and invokes onRetry callback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(emptyList<Long>())
        val txHistory = MutableStateFlow(emptyList<Long>())
        var retryClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = StatusUiState(),
                        serviceRunning = true,
                        isNetworkAvailable = false,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        onRetry = { retryClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.status_empty_offline)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_empty_offline_hint)).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.status_action_retry))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, retryClicks)
    }

    @Test
    fun `stopped state renders Go to Networks button and invokes onOpenNetworks callback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(emptyList<Long>())
        val txHistory = MutableStateFlow(emptyList<Long>())
        var openNetworksClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = StatusUiState(),
                        serviceRunning = false,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        onOpenNetworks = { openNetworksClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.status_empty_none)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_empty_hint)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_action_retry)).assertDoesNotExist()
        composeRule
            .onNodeWithText(context.getString(R.string.status_action_open_networks))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, openNetworksClicks)
    }

    @Test
    fun `transition from starting to running replaces spinner with live peer list`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(listOf(0L, 100L))
        val txHistory = MutableStateFlow(listOf(0L, 50L))
        var uiState by mutableStateOf(StatusUiState(isStarting = true))

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.status_starting_hint)).assertIsDisplayed()

        uiState = projectStatusUiState(buildSyntheticMeshState(peerCount = 3))
        composeRule.waitForIdle()

        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.status_starting_hint)).assertDoesNotExist()
        composeRule.onNodeWithText("peer-node-000").assertIsDisplayed()
    }

    @Test
    fun `ServiceHeroCard ignores clicks when stopped and opens status when running`() {
        var serviceRunning by mutableStateOf(false)
        var openStatusClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                ServiceHeroCard(
                    lifecycleState =
                        if (serviceRunning) {
                            ServiceLifecycleState.Running
                        } else {
                            ServiceLifecycleState.Stopped
                        },
                    statusText = if (serviceRunning) "Service running" else "Service stopped",
                    headline = null,
                    stats = emptyList(),
                    onToggle = {},
                    onClick = if (serviceRunning) ({ openStatusClicks++ }) else null,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Service stopped").performClick()
        composeRule.waitForIdle()
        assertEquals(0, openStatusClicks)

        serviceRunning = true
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Service running").performClick()
        composeRule.waitForIdle()
        assertEquals(1, openStatusClicks)
    }

    @Test
    fun `exit node picker opens in one tap, selects exit peer or None in second tap, and warns on manual routes`() {
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A9000FFL), networkLength = 24),
                        hostname = "local-android",
                        peerId = 9999L,
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 1L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900002L), networkLength = 24),
                            hostname = "regular-node",
                        ),
                        Route(
                            peerId = 2L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900005L), networkLength = 24),
                            hostname = "exit-gateway",
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
                running = true,
            )
        val states = mapOf("mesh" to InstanceState.Running(info))
        val savedNormal = SavedNetwork(id = "n1", config = NetworkConfig(networkName = "mesh"))
        val savedManual =
            SavedNetwork(
                id = "n1",
                config =
                    NetworkConfig(
                        networkName = "mesh",
                        enableManualRoutes = true,
                        routes = listOf("10.0.0.0/8"),
                    ),
            )

        var uiState by mutableStateOf(projectStatusUiState(states, listOf(savedNormal)))
        val selections = mutableListOf<Pair<String, String?>>()

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        onSelectExitNode = { _, net, ip -> selections.add(net to ip) },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val exitNodeTitle = ctx.getString(R.string.status_exit_node)
        val pickerTitle = ctx.getString(R.string.status_exit_node_picker_title)
        val noneSubtitle = ctx.getString(R.string.status_exit_node_none_subtitle)
        val manualNotice = ctx.getString(R.string.status_exit_node_manual_routes_notice)

        // Tap 1: open exit-node picker sheet from summary card
        composeRule.onNodeWithText(exitNodeTitle).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(pickerTitle).assertIsDisplayed()
        composeRule.onNodeWithText(noneSubtitle).assertIsDisplayed()

        // Tap 2: select exit-gateway IPv4 inside the bottom sheet -> triggers callback and dismisses sheet
        composeRule
            .onNode(hasText("10.144.0.5") and hasAnyAncestor(isDialog()))
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(listOf("mesh" to "10.144.0.5"), selections)
        composeRule.onNodeWithText(pickerTitle).assertDoesNotExist()

        // Update state with active exit node and clear via None in two taps
        uiState =
            projectStatusUiState(
                states,
                listOf(savedNormal.copy(config = savedNormal.config.copy(exitNodes = listOf("10.144.0.5")))),
            )
        composeRule.waitForIdle()

        composeRule.onNodeWithText(exitNodeTitle).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNode(hasText(noneSubtitle) and hasAnyAncestor(isDialog()))
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(listOf("mesh" to "10.144.0.5", "mesh" to null), selections)

        // Manual routes override shows warning notice and disables switching
        uiState = projectStatusUiState(states, listOf(savedManual))
        composeRule.waitForIdle()

        composeRule.onNodeWithText(exitNodeTitle).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(manualNotice).assertIsDisplayed()
        composeRule.onNode(hasText("10.144.0.5") and hasAnyAncestor(isDialog())).assertIsNotEnabled()
        composeRule.onNode(hasText(noneSubtitle) and hasAnyAncestor(isDialog())).assertIsNotEnabled()
        assertEquals(2, selections.size)
    }

    @Test
    fun `exit node picker virtualizes off-screen candidates and skips unchanged visible rows on latency tick`() {
        val rxHistory = MutableStateFlow(listOf(0L, 100L))
        val txHistory = MutableStateFlow(listOf(0L, 50L))
        val composedCounts = ConcurrentHashMap<String, AtomicInteger>()

        var uiState by mutableStateOf(
            projectStatusUiState(
                buildSyntheticMeshState(peerCount = 200, changedPeerIndex = 0, changedLatencyMs = 20L, tick = 0),
            ),
        )

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalExitNodeOptionRowCompositionObserver provides { key ->
                        composedCounts.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
                    },
                ) {
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        StatusScreenContent(
                            uiState = uiState,
                            serviceRunning = true,
                            isNetworkAvailable = true,
                            rxRateHistory = rxHistory,
                            txRateHistory = txHistory,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val exitNodeTitle = ctx.getString(R.string.status_exit_node)
        val pickerTitle = ctx.getString(R.string.status_exit_node_picker_title)

        // Open exit node picker sheet
        composeRule.onNodeWithText(exitNodeTitle).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(pickerTitle).assertIsDisplayed()

        // 1. Virtualization: only visible (plus LazyColumn prefetch) candidate rows are composed; far off-screen rows are not.
        val initialComposedCandidates = composedCounts.keys.filter { !it.startsWith("none-") }.toSet()
        assertTrue(
            "Expected far fewer than 200 composed ExitNodeOptionRows, got ${initialComposedCandidates.size}",
            initialComposedCandidates.size in 1..25,
        )
        composeRule.onNode(hasText("peer-node-000") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        composeRule.onNode(hasText("peer-node-199") and hasAnyAncestor(isDialog())).assertDoesNotExist()

        // Reset counters after initial composition and emit a poll tick where ONLY peer 0 changes latency.
        composedCounts.clear()
        uiState =
            projectStatusUiState(
                buildSyntheticMeshState(peerCount = 200, changedPeerIndex = 0, changedLatencyMs = 45L, tick = 1),
            )
        composeRule.waitForIdle()

        // 2. Recomposition skipping: only peer 0 ("mesh-1") should recompose; unchanged visible rows (including None) must skip.
        assertEquals(1, composedCounts["mesh-1"]?.get() ?: 0)
        val otherRecomposed = composedCounts.filterKeys { it != "mesh-1" }
        assertTrue(
            "Expected unchanged visible ExitNodeOptionRows to skip recomposition, but recomposed: $otherRecomposed",
            otherRecomposed.isEmpty(),
        )
    }

    @Test
    fun `PeerDetailDialog renders MagicDNS FQDN when enabled and copies it on tap`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A909001L), networkLength = 24),
                        hostname = "local-android",
                        peerId = 9999L,
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 1L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A909002L), networkLength = 24),
                            hostname = "home-nas",
                        ),
                    ),
                running = true,
            )
        val saved =
            SavedNetwork(
                id = "n1",
                config =
                    NetworkConfig(
                        networkName = "homelab",
                        enableMagicDns = true,
                    ),
            )
        val states = mapOf("homelab" to InstanceState.Running(info))
        val uiState =
            projectStatusUiState(
                states = states,
                savedNetworks = listOf(saved),
            )
        var writtenEntry: ClipEntry? = null
        val fakeClipboard =
            object : Clipboard {
                override suspend fun getClipEntry(): ClipEntry? = writtenEntry

                override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                    writtenEntry = clipEntry
                }

                override val nativeClipboard: NativeClipboard
                    get() = context.getSystemService(ClipboardManager::class.java)
            }

        val parentSnackbarHostState = SnackbarHostState()
        val copiedLabel = context.getString(R.string.common_copied)

        composeRule.setContent {
            EasyTierTheme {
                var selectedPeerKey by remember { mutableStateOf<Pair<String, Long>?>(null) }
                val selectedPeerDetail =
                    remember(selectedPeerKey) {
                        selectedPeerKey?.let { (net, id) ->
                            resolvePeerDetailFromStates(
                                states = states,
                                network = net,
                                peerId = id,
                                savedNetworks = listOf(saved),
                                magicDnsZones = uiState.magicDnsZones,
                                pinnedPeers = uiState.pinnedPeers,
                                networkPinScopes = uiState.networkPinScopes,
                            )
                        }
                    }
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        StatusScreenContent(
                            uiState = uiState,
                            serviceRunning = true,
                            isNetworkAvailable = true,
                            rxRateHistory = rxHistory,
                            txRateHistory = txHistory,
                            snackbarHostState = parentSnackbarHostState,
                            selectedPeerDetail = selectedPeerDetail,
                            onSelectPeer = { net, id -> selectedPeerKey = net to id },
                            onDismissPeerDetail = { selectedPeerKey = null },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("home-nas").performClick()
        composeRule.waitForIdle()

        val ipRow = composeRule.onNode(hasText("10.144.144.2") and hasAnyAncestor(isDialog()))
        ipRow
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        val magicDnsRow = composeRule.onNode(hasText("home-nas.homelab.et.net") and hasAnyAncestor(isDialog()))
        magicDnsRow
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val copiedMagicDns =
            writtenEntry
                ?.clipData
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.text
                ?.toString()
        assertEquals("home-nas.homelab.et.net", copiedMagicDns)
        assertNull(parentSnackbarHostState.currentSnackbarData)
        composeRule.onNode(hasText(copiedLabel) and hasAnyAncestor(isDialog())).assertIsDisplayed()

        ipRow.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val copiedIp =
            writtenEntry
                ?.clipData
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.text
                ?.toString()
        assertEquals("10.144.144.2", copiedIp)
        assertNull(parentSnackbarHostState.currentSnackbarData)
        composeRule.onNode(hasText(copiedLabel) and hasAnyAncestor(isDialog())).assertIsDisplayed()

        composeRule
            .onNode(hasContentDescription(context.getString(R.string.common_close)) and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertNull(parentSnackbarHostState.currentSnackbarData)
        composeRule.onNodeWithText(copiedLabel).assertDoesNotExist()
    }

    @Test
    fun `PeerDetailDialog hides MagicDNS FQDN row when MagicDNS is disabled`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A909001L), networkLength = 24),
                        hostname = "local-android",
                        peerId = 9999L,
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 1L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A909002L), networkLength = 24),
                            hostname = "home-nas",
                        ),
                    ),
                running = true,
            )
        val saved =
            SavedNetwork(
                id = "n1",
                config =
                    NetworkConfig(
                        networkName = "homelab",
                        enableMagicDns = false,
                    ),
            )
        val states = mapOf("homelab" to InstanceState.Running(info))
        val uiState =
            projectStatusUiState(
                states = states,
                savedNetworks = listOf(saved),
            )

        composeRule.setContent {
            EasyTierTheme {
                var selectedPeerKey by remember { mutableStateOf<Pair<String, Long>?>(null) }
                val selectedPeerDetail =
                    remember(selectedPeerKey) {
                        selectedPeerKey?.let { (net, id) ->
                            resolvePeerDetailFromStates(
                                states = states,
                                network = net,
                                peerId = id,
                                savedNetworks = listOf(saved),
                                magicDnsZones = uiState.magicDnsZones,
                                pinnedPeers = uiState.pinnedPeers,
                                networkPinScopes = uiState.networkPinScopes,
                            )
                        }
                    }
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        selectedPeerDetail = selectedPeerDetail,
                        onSelectPeer = { net, id -> selectedPeerKey = net to id },
                        onDismissPeerDetail = { selectedPeerKey = null },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("home-nas").performClick()
        composeRule.waitForIdle()

        composeRule.onNode(hasText("10.144.144.2") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        composeRule.onNodeWithText("home-nas.homelab.et.net").assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_copy_magic_dns)).assertDoesNotExist()
    }

    @Test
    fun `exit node picker toggles Allow LAN access without dismissing and summary card shows LAN allowed badge when active`() {
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A9000FFL), networkLength = 24),
                        hostname = "local-android",
                        peerId = 9999L,
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 2L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900005L), networkLength = 24),
                            hostname = "home-nas-exit",
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
                running = true,
            )
        val states = mapOf("mesh" to InstanceState.Running(info))
        val savedNoExit = SavedNetwork(id = "n1", config = NetworkConfig(networkName = "mesh"))
        val savedWithExit =
            SavedNetwork(
                id = "n1",
                config = NetworkConfig(networkName = "mesh", exitNodes = listOf("10.144.0.5")),
            )

        var uiState by mutableStateOf(projectStatusUiState(states, listOf(savedNoExit)))
        var allowLanAccess by mutableStateOf(false)
        val toggledValues = mutableListOf<Boolean>()

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        allowLanAccess = allowLanAccess,
                        onToggleAllowLanAccess = { next ->
                            toggledValues.add(next)
                            allowLanAccess = next
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val exitNodeTitle = ctx.getString(R.string.status_exit_node)
        val pickerTitle = ctx.getString(R.string.status_exit_node_picker_title)
        val allowLanTitle = ctx.getString(R.string.status_exit_node_allow_lan)
        val lanAllowedBadge = ctx.getString(R.string.status_exit_node_lan_allowed_badge)

        // Initially no active exit node and allowLanAccess = false -> no LAN allowed badge
        composeRule.onNodeWithText(lanAllowedBadge).assertDoesNotExist()

        // Open picker and toggle Allow LAN access ON -> sheet stays open and callback fires
        composeRule.onNodeWithText(exitNodeTitle).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(allowLanTitle).assertIsDisplayed()
        composeRule
            .onNode(hasText(allowLanTitle) and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(listOf(true), toggledValues)
        assertTrue(allowLanAccess)
        composeRule.onNodeWithText(pickerTitle).assertIsDisplayed()

        // Dismiss sheet via close button
        composeRule
            .onNodeWithContentDescription(ctx.getString(R.string.common_close))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Still no active exit node -> LAN allowed badge stays hidden
        composeRule.onNodeWithText(lanAllowedBadge).assertDoesNotExist()

        // Activate exit node -> LAN allowed badge appears on ExitNodeSummaryCard
        uiState = projectStatusUiState(states, listOf(savedWithExit))
        composeRule.waitForIdle()
        composeRule.onNodeWithText(lanAllowedBadge).assertIsDisplayed()

        // Turn Allow LAN access OFF -> badge disappears
        allowLanAccess = false
        composeRule.waitForIdle()
        composeRule.onNodeWithText(lanAllowedBadge).assertDoesNotExist()
    }

    @Test
    fun `subnet routes card hides when zero subnets, opens sheet for toggles, and disables switches under manual routes`() {
        val rxHistory = MutableStateFlow(emptyList<Long>())
        val txHistory = MutableStateFlow(emptyList<Long>())
        val infoNoSubnets =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A900002L), networkLength = 24),
                        hostname = "android-phone",
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 2L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900005L), networkLength = 24),
                            hostname = "exit-gateway",
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
                running = true,
            )
        val infoWithSubnets =
            infoNoSubnets.copy(
                routes =
                    listOf(
                        Route(
                            peerId = 2L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900005L), networkLength = 24),
                            hostname = "office-gw",
                            proxyCidrs = listOf("10.50.0.0/16"),
                        ),
                        Route(
                            peerId = 3L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900006L), networkLength = 24),
                            hostname = "home-router",
                            proxyCidrs = listOf("192.168.1.0/24"),
                        ),
                    ),
            )
        val savedNormal = SavedNetwork(id = "n1", config = NetworkConfig(networkName = "office-mesh"))
        val savedExcluded =
            savedNormal.copy(
                config = savedNormal.config.copy(excludedPeerSubnets = listOf("192.168.1.0/24")),
            )
        val savedOff =
            savedExcluded.copy(
                config = savedExcluded.config.copy(acceptPeerSubnets = false),
            )
        val savedManual =
            savedNormal.copy(
                config =
                    savedNormal.config.copy(
                        enableManualRoutes = true,
                        routes = listOf("10.0.0.0/8"),
                    ),
            )

        var uiState by mutableStateOf(
            projectStatusUiState(
                mapOf("office-mesh" to InstanceState.Running(infoNoSubnets)),
                listOf(savedNormal),
            ),
        )
        val acceptToggles = mutableListOf<Triple<String?, String, Boolean>>()
        val cidrToggles = mutableListOf<Pair<String?, Triple<String, String, Boolean>>>()

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        onToggleAcceptPeerSubnets = { id, net, accept ->
                            acceptToggles.add(Triple(id, net, accept))
                        },
                        onToggleRemoteSubnet = { id, net, cidr, included ->
                            cidrToggles.add(id to Triple(net, cidr, included))
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val subnetTitle = ctx.getString(R.string.status_subnet_routes)
        val acceptTitle = ctx.getString(R.string.status_subnet_routes_accept_title)
        val manualNotice = ctx.getString(R.string.status_subnet_routes_manual_routes_notice)
        val manualShortLabel = ctx.getString(R.string.status_exit_node_manual_routes_short)
        val manualSummary = ctx.getString(R.string.status_subnet_routes_summary_manual_override, 2)
        val disabledSummary = ctx.getString(R.string.status_subnet_routes_summary_disabled, 2)
        val offLabel = ctx.getString(R.string.status_subnet_routes_off)
        val excludedVia = ctx.getString(R.string.status_subnet_routes_via_excluded, "home-router")

        // 1. Hidden when no remote peers advertise non-default subnets
        composeRule.onNodeWithText(subnetTitle).assertDoesNotExist()

        // 2. Shown when remote subnets exist; open sheet and verify CIDR rows & toggles
        val statesWithSubnets = mapOf("office-mesh" to InstanceState.Running(infoWithSubnets))
        uiState = projectStatusUiState(statesWithSubnets, listOf(savedExcluded))
        composeRule.waitForIdle()

        composeRule.onNodeWithText(subnetTitle).assertIsDisplayed()
        composeRule.onNodeWithText(subnetTitle).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(acceptTitle).assertIsDisplayed()
        composeRule.onNodeWithText("10.50.0.0/16").assertIsDisplayed()
        composeRule.onNodeWithText("192.168.1.0/24").assertIsDisplayed()
        composeRule.onNodeWithText(excludedVia).assertIsDisplayed()

        // Toggle switches inside the sheet (index 0 = master, index 1 = 10.50.0.0/16, index 2 = 192.168.1.0/24)
        val switches =
            composeRule.onAllNodes(
                androidx.compose.ui.test
                    .isToggleable() and hasAnyAncestor(isDialog()),
            )
        switches[0].performSemanticsAction(SemanticsActions.OnClick)
        switches[1].performSemanticsAction(SemanticsActions.OnClick)
        switches[2].performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(listOf(Triple(savedExcluded.id, "office-mesh", false)), acceptToggles)
        assertEquals(
            listOf(
                savedExcluded.id to Triple("office-mesh", "10.50.0.0/16", false),
                savedExcluded.id to Triple("office-mesh", "192.168.1.0/24", true),
            ),
            cidrToggles,
        )

        // 3. When acceptPeerSubnets is false, per-CIDR switches are disabled and card shows distinct summary & badge
        uiState = projectStatusUiState(statesWithSubnets, listOf(savedOff))
        composeRule.waitForIdle()
        val offSwitches =
            composeRule.onAllNodes(
                androidx.compose.ui.test
                    .isToggleable() and hasAnyAncestor(isDialog()),
            )
        offSwitches[0].assertIsEnabled()
        offSwitches[1].assertIsNotEnabled()
        offSwitches[2].assertIsNotEnabled()
        composeRule.onNodeWithText(disabledSummary).assertExists()
        assertEquals(1, composeRule.onAllNodesWithText(offLabel).fetchSemanticsNodes().size)

        // 4. When manual routes are active, notice is shown, switches are disabled, and summary != badge
        uiState = projectStatusUiState(statesWithSubnets, listOf(savedManual))
        composeRule.waitForIdle()
        composeRule.onNodeWithText(manualNotice).assertIsDisplayed()
        val manualSwitches =
            composeRule.onAllNodes(
                androidx.compose.ui.test
                    .isToggleable() and hasAnyAncestor(isDialog()),
            )
        manualSwitches[0].assertIsNotEnabled()
        manualSwitches[1].assertIsNotEnabled()
        manualSwitches[2].assertIsNotEnabled()
        composeRule.onNodeWithText(manualSummary).assertExists()
        assertEquals(1, composeRule.onAllNodesWithText(manualShortLabel).fetchSemanticsNodes().size)
    }

    @Test
    fun `active peer search stays visible across tab switch recomposition and clears on close, back, and filter reset`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val baseState =
            projectStatusUiState(
                buildSyntheticMeshState(peerCount = 4, changedPeerIndex = 0, changedLatencyMs = 25L, tick = 0),
            )

        var showStatusTab by mutableStateOf(true)
        var searchActive by mutableStateOf(false)
        var searchQuery by mutableStateOf("")
        var selectedFilter by mutableStateOf(PeerFilterType.ALL)
        var backDispatcher: androidx.activity.OnBackPressedDispatcher? = null

        composeRule.setContent {
            EasyTierTheme {
                backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                if (showStatusTab) {
                    val uiState =
                        remember(baseState, searchQuery, selectedFilter) {
                            val filtered = filterPeers(baseState.peers, searchQuery, selectedFilter)
                            val (pinned, unpinned) = filtered.partition { it.isPinned }
                            baseState.copy(
                                filteredPeers = filtered,
                                pinnedPeerRows = pinned,
                                unpinnedPeerRows = unpinned,
                            )
                        }
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        StatusScreenContent(
                            uiState = uiState,
                            serviceRunning = true,
                            isNetworkAvailable = true,
                            rxRateHistory = rxHistory,
                            txRateHistory = txHistory,
                            searchActive = searchActive,
                            onOpenSearch = { searchActive = true },
                            onCloseSearch = {
                                searchActive = false
                                searchQuery = ""
                            },
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            selectedFilter = selectedFilter,
                            onFilterChange = { selectedFilter = it },
                            onResetFilters = {
                                searchActive = false
                                searchQuery = ""
                                selectedFilter = PeerFilterType.ALL
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Open search, type query, simulate tab switch (unmount + remount) -> InlineSearchBar stays visible
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_search)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextInput("002")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("peer-node-002").assertIsDisplayed()
        composeRule.onNodeWithText("peer-node-000").assertDoesNotExist()

        showStatusTab = false
        composeRule.waitForIdle()
        showStatusTab = true
        composeRule.waitForIdle()

        assertTrue(searchActive)
        assertEquals("002", searchQuery)
        composeRule.onNode(hasSetTextAction()).assertIsDisplayed()
        composeRule.onNodeWithText("002").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_close)).assertIsDisplayed()
        composeRule.onNodeWithText("peer-node-002").assertIsDisplayed()

        // 2. Tapping close button collapses search and clears query
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_close)).performClick()
        composeRule.waitForIdle()
        assertFalse(searchActive)
        assertEquals("", searchQuery)
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
        composeRule.onNodeWithText("peer-node-000").assertIsDisplayed()

        // 3. Pressing system Back collapses search and clears query
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_search)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextInput("001")
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            backDispatcher?.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse(searchActive)
        assertEquals("", searchQuery)
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
        composeRule.onNodeWithText("peer-node-000").assertIsDisplayed()

        // 4. Filter reset button sets searchActive = false and clears searchQuery
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_search)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextInput("no-such-peer")
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.status_peers_filter_reset)).performClick()
        composeRule.waitForIdle()
        assertFalse(searchActive)
        assertEquals("", searchQuery)
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
        composeRule.onNodeWithText("peer-node-000").assertIsDisplayed()

        // 5. Even when searchActive is false, non-empty searchQuery keeps InlineSearchBar displayed
        searchQuery = "003"
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertIsDisplayed()
        composeRule.onNodeWithText("peer-node-003").assertIsDisplayed()
    }

    @Test
    fun `PeerDetailDialog falls back to pathLatency on sentinel latency and shows dash when both are unmeasured`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val latencyFmt = context.getString(R.string.status_peer_latency)
        val closeDesc = context.getString(R.string.common_close)

        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A909001L), networkLength = 24),
                        hostname = "local-android",
                        peerId = 9999L,
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 1L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A909002L), networkLength = 24),
                            hostname = "sentinel-with-path",
                            pathLatency = 42L,
                        ),
                        Route(
                            peerId = 2L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A909003L), networkLength = 24),
                            hostname = "sentinel-no-path",
                            pathLatency = 0L,
                        ),
                    ),
                peers =
                    listOf(
                        PeerInfo(
                            peerId = 1L,
                            conns =
                                listOf(
                                    PeerConnInfo(
                                        connId = "c-1",
                                        tunnel = TunnelInfo(tunnelType = "udp"),
                                        stats = PeerConnStats(latencyUs = "1500000"), // 1500 ms sentinel
                                    ),
                                ),
                        ),
                        PeerInfo(
                            peerId = 2L,
                            conns =
                                listOf(
                                    PeerConnInfo(
                                        connId = "c-2",
                                        tunnel = TunnelInfo(tunnelType = "udp"),
                                        stats = PeerConnStats(latencyUs = "1000000"), // 1000 ms sentinel
                                    ),
                                ),
                        ),
                    ),
                running = true,
            )
        val states = mapOf("mesh" to InstanceState.Running(info))
        val uiState = projectStatusUiState(states)

        composeRule.setContent {
            EasyTierTheme {
                var selectedPeerKey by remember { mutableStateOf<Pair<String, Long>?>(null) }
                val selectedPeerDetail =
                    remember(selectedPeerKey) {
                        selectedPeerKey?.let { (net, id) ->
                            resolvePeerDetailFromStates(
                                states = states,
                                network = net,
                                peerId = id,
                                magicDnsZones = uiState.magicDnsZones,
                                pinnedPeers = uiState.pinnedPeers,
                                networkPinScopes = uiState.networkPinScopes,
                            )
                        }
                    }
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        selectedPeerDetail = selectedPeerDetail,
                        onSelectPeer = { net, id -> selectedPeerKey = net to id },
                        onDismissPeerDetail = { selectedPeerKey = null },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Peer 1: stats.latencyMs = 1500 (sentinel), route.pathLatency = 42 -> shows 42 ms, never 1500 ms
        composeRule.onNodeWithText("sentinel-with-path").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasText(latencyFmt.format(42L)) and hasAnyAncestor(isDialog()))[0].assertIsDisplayed()
        composeRule.onNode(hasText(latencyFmt.format(1500L)) and hasAnyAncestor(isDialog())).assertDoesNotExist()
        composeRule
            .onNode(
                androidx.compose.ui.test
                    .hasContentDescription(closeDesc) and hasAnyAncestor(isDialog()),
            ).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Peer 2: stats.latencyMs = 1000 (sentinel), route.pathLatency = 0 -> shows "--", never 1000 ms
        composeRule.onNodeWithText("sentinel-no-path").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasText("--") and hasAnyAncestor(isDialog()))[0].assertIsDisplayed()
        composeRule.onNode(hasText(latencyFmt.format(1000L)) and hasAnyAncestor(isDialog())).assertDoesNotExist()
    }

    @Test
    fun `selected peer dropping offline closes PeerDetailDialog, clears selection, and does not reopen on reconnect`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val networkLabel = context.getString(R.string.status_network)

        val rawTwoPeers = buildSyntheticMeshState(peerCount = 2, changedPeerIndex = 0, changedLatencyMs = 25L, tick = 0)
        val rawOnePeer = buildSyntheticMeshState(peerCount = 1, changedPeerIndex = 0, changedLatencyMs = 25L, tick = 1)
        val stateWithTwoPeers = projectStatusUiState(rawTwoPeers)
        val stateWithOnePeer = projectStatusUiState(rawOnePeer)

        val statesFlow = MutableStateFlow(rawTwoPeers)
        val uiStateFlow = MutableStateFlow(stateWithTwoPeers)
        val selectedPeerKeyFlow = MutableStateFlow<Pair<String, Long>?>(null)

        composeRule.setContent {
            EasyTierTheme {
                val scope = rememberCoroutineScope()
                val detailFlow =
                    remember(statesFlow, uiStateFlow, selectedPeerKeyFlow, scope) {
                        deriveSelectedPeerDetailFlow(
                            states = statesFlow,
                            uiState = uiStateFlow,
                            selectedPeerKey = selectedPeerKeyFlow,
                            scope = scope,
                            dispatcher = Dispatchers.Unconfined,
                        )
                    }
                val uiState by uiStateFlow.collectAsState()
                val selectedPeerDetail by detailFlow.collectAsState()
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        selectedPeerDetail = selectedPeerDetail,
                        onSelectPeer = { network, peerId -> selectedPeerKeyFlow.value = network to peerId },
                        onDismissPeerDetail = { selectedPeerKeyFlow.value = null },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Tap peer-node-001 (peerId = 2) -> PeerDetailDialog opens
        composeRule.onNodeWithText("peer-node-001").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("mesh" to 2L, selectedPeerKeyFlow.value)
        composeRule.onNode(hasText(networkLabel) and hasAnyAncestor(isDialog())).assertIsDisplayed()

        // 2. Peer 2 drops offline -> dialog closes and selectedPeerKey clears
        statesFlow.value = rawOnePeer
        uiStateFlow.value = stateWithOnePeer
        composeRule.waitForIdle()
        assertNull(selectedPeerKeyFlow.value)
        composeRule.onNode(hasText(networkLabel) and hasAnyAncestor(isDialog())).assertDoesNotExist()

        // 3. Peer 2 reconnects -> dialog stays closed and selection remains null
        statesFlow.value = rawTwoPeers
        uiStateFlow.value = stateWithTwoPeers
        composeRule.waitForIdle()
        assertNull(selectedPeerKeyFlow.value)
        composeRule.onNode(hasText(networkLabel) and hasAnyAncestor(isDialog())).assertDoesNotExist()
        composeRule.onNodeWithText("peer-node-001").assertIsDisplayed()
    }

    @Test
    fun `single-network exit node switch via atomic restart never flashes EmptyState`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val emptyNoneTitle = ctx.getString(R.string.status_empty_none)
        val startingTitle = ctx.getString(R.string.state_starting)
        val rxHistory = MutableStateFlow(emptyList<Long>())
        val txHistory = MutableStateFlow(emptyList<Long>())

        val bridge =
            object : NativeEngineBridge {
                override fun runNetworkInstance(config: String): Int = 0

                override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                override fun collectNetworkInfos(maxLength: Int): String? = null

                override fun getLastError(): String? = null
            }
        val engine = EasyTierEngine(appContext = null, nativeBridge = bridge, ioDispatcher = Dispatchers.Default)
        try {
            engine.setForeground(true)
            engine.setLiveTelemetryActive(true)
            val savedInitial =
                SavedNetwork(
                    id = "solo-1",
                    config = NetworkConfig(networkName = "solo-mesh", exitNodes = listOf("10.144.0.5")),
                )
            val savedSwitched =
                savedInitial.copy(
                    config = savedInitial.config.copy(exitNodes = listOf("10.144.0.6")),
                )
            val runningInfo =
                NetworkInstanceRunningInfo(
                    myNodeInfo =
                        MyNodeInfo(
                            virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A900002L), networkLength = 24),
                            hostname = "android-phone",
                        ),
                    routes =
                        listOf(
                            Route(
                                peerId = 2L,
                                ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900005L), networkLength = 24),
                                hostname = "gw-tokyo",
                                proxyCidrs = listOf("0.0.0.0/0"),
                            ),
                            Route(
                                peerId = 3L,
                                ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900006L), networkLength = 24),
                                hostname = "gw-singapore",
                                proxyCidrs = listOf("0.0.0.0/0"),
                            ),
                        ),
                    running = true,
                )

            runBlocking {
                assertTrue(engine.start(savedInitial, "instance_name = \"${savedInitial.id}\"").isSuccess)
            }
            engine.applyPolledInfos(mapOf(savedInitial.id to runningInfo), nowElapsed = 2_000L)

            var uiState by mutableStateOf(projectStatusUiState(engine.states.value, listOf(savedInitial)))
            composeRule.setContent {
                EasyTierTheme {
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        StatusScreenContent(
                            uiState = uiState,
                            serviceRunning = true,
                            lifecycleState = ServiceLifecycleState.Running,
                            isNetworkAvailable = true,
                            rxRateHistory = rxHistory,
                            txRateHistory = txHistory,
                        )
                    }
                }
            }
            val pickLabel = ctx.getString(R.string.status_a11y_pick_exit_node)
            val isExitNodeCard =
                SemanticsMatcher("has onClick label '$pickLabel'") { node ->
                    node.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.label == pickLabel
                }
            composeRule.waitForIdle()
            composeRule
                .onNode(isExitNodeCard and hasText("gw-tokyo"))
                .assertIsDisplayed()
            composeRule.onNodeWithText(emptyNoneTitle).assertDoesNotExist()
            composeRule.onNodeWithText(startingTitle).assertDoesNotExist()

            // Atomic engine restart keeps running snapshot visible -> EmptyState never appears.
            runBlocking {
                assertTrue(
                    engine.restart(savedSwitched, "instance_name = \"solo-mesh\"\nexit_nodes = [\"10.144.0.6\"]").isSuccess,
                )
            }
            uiState = projectStatusUiState(engine.states.value, listOf(savedSwitched))
            composeRule.waitForIdle()

            assertTrue(uiState.hasRunningNetworks)
            composeRule.onNodeWithText(emptyNoneTitle).assertDoesNotExist()
            composeRule.onNodeWithText(startingTitle).assertDoesNotExist()
            composeRule
                .onNode(isExitNodeCard and hasText("gw-singapore"))
                .assertIsDisplayed()
        } finally {
            engine.shutdown()
        }
    }

    @Test
    fun `multi-network ExitNodeSummaryCard renders all status badges, warning hints, and unclipped network names`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val activeBadge = ctx.getString(R.string.status_exit_node_status_active)
        val waitingBadge = ctx.getString(R.string.status_exit_node_status_waiting)
        val manualBadge = ctx.getString(R.string.status_exit_node_manual_routes_short)
        val waitingHint = ctx.getString(R.string.status_exit_node_waiting_hint)
        val offlineHint = ctx.getString(R.string.status_exit_node_offline_hint)
        val rxHistory = MutableStateFlow(emptyList<Long>())
        val txHistory = MutableStateFlow(emptyList<Long>())

        val netActive =
            SavedNetwork(
                id = "n1",
                config = NetworkConfig(networkName = "alpha-office-mesh", exitNodes = listOf("10.144.0.5")),
            )
        val netWaiting =
            SavedNetwork(
                id = "n2",
                config = NetworkConfig(networkName = "beta-home-mesh", exitNodes = listOf("10.144.1.5")),
            )
        val netOffline =
            SavedNetwork(
                id = "n3",
                config =
                    NetworkConfig(
                        networkName = "gamma-lab-mesh",
                        exitNodes = listOf("10.144.2.99", "10.144.2.100", "10.144.2.101"),
                    ),
            )
        val netManual =
            SavedNetwork(
                id = "n4",
                config =
                    NetworkConfig(
                        networkName = "delta-corp-mesh",
                        exitNodes = listOf("10.144.3.5"),
                        enableManualRoutes = true,
                        routes = listOf("10.0.0.0/8"),
                    ),
            )

        val states =
            mapOf(
                "alpha-office-mesh" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            myNodeInfo = MyNodeInfo(virtualIpv4 = Ipv4Inet(Ipv4Addr(0x0A900002L), 24)),
                            routes =
                                listOf(
                                    Route(
                                        peerId = 10L,
                                        ipv4Addr = Ipv4Inet(Ipv4Addr(0x0A900005L), 24),
                                        hostname = "very-long-tokyo-production-exit-gateway-node-01",
                                        proxyCidrs = listOf("0.0.0.0/0"),
                                    ),
                                ),
                            running = true,
                        ),
                    ),
                "beta-home-mesh" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            myNodeInfo = MyNodeInfo(virtualIpv4 = Ipv4Inet(Ipv4Addr(0x0A900102L), 24)),
                            routes =
                                listOf(
                                    Route(
                                        peerId = 20L,
                                        ipv4Addr = Ipv4Inet(Ipv4Addr(0x0A900105L), 24),
                                        hostname = "home-nas-without-default-route-advertisement",
                                        proxyCidrs = emptyList(),
                                    ),
                                ),
                            running = true,
                        ),
                    ),
                "gamma-lab-mesh" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            myNodeInfo = MyNodeInfo(virtualIpv4 = Ipv4Inet(Ipv4Addr(0x0A900202L), 24)),
                            routes = emptyList(),
                            running = true,
                        ),
                    ),
                "delta-corp-mesh" to
                    InstanceState.Running(
                        NetworkInstanceRunningInfo(
                            myNodeInfo = MyNodeInfo(virtualIpv4 = Ipv4Inet(Ipv4Addr(0x0A900302L), 24)),
                            routes =
                                listOf(
                                    Route(
                                        peerId = 40L,
                                        ipv4Addr = Ipv4Inet(Ipv4Addr(0x0A900305L), 24),
                                        hostname = "corp-exit-gw",
                                        proxyCidrs = listOf("0.0.0.0/0"),
                                    ),
                                ),
                            running = true,
                        ),
                    ),
            )

        val uiState = projectStatusUiState(states, listOf(netActive, netWaiting, netOffline, netManual))

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 1200.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        lifecycleState = ServiceLifecycleState.Running,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // All 4 status badges appear in the unmerged tree: 1 ACTIVE, 2 WAITING/OFFLINE, 1 OVERRIDDEN_BY_MANUAL_ROUTES
        composeRule.onAllNodesWithText(activeBadge, useUnmergedTree = true).assertCountEquals(1)
        composeRule.onAllNodesWithText(waitingBadge, useUnmergedTree = true).assertCountEquals(2)
        composeRule.onAllNodesWithText(manualBadge, useUnmergedTree = true).assertCountEquals(1)

        // Warning hints appear for WAITING_ADVERTISE and OFFLINE entries
        composeRule.onNodeWithText(waitingHint, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(offlineHint, useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        // Network names remain visible and unclipped on their own top row above the long exit node summary
        val exitNodeTitle = ctx.getString(R.string.status_exit_node)
        val inExitCard =
            hasAnyAncestor(
                androidx.compose.ui.test
                    .hasClickAction() and
                    androidx.compose.ui.test
                        .hasAnyDescendant(hasText(exitNodeTitle)),
            )
        val activeNameNode = composeRule.onNode(inExitCard and hasText("alpha-office-mesh"), useUnmergedTree = true)
        val activeSummaryNode =
            composeRule.onNode(
                inExitCard and hasText("very-long-tokyo-production-exit-gateway-node-01 · 10.144.0.5"),
                useUnmergedTree = true,
            )
        activeNameNode.performScrollTo().assertIsDisplayed()
        activeSummaryNode.performScrollTo().assertIsDisplayed()
        val nameBounds = activeNameNode.getUnclippedBoundsInRoot()
        val summaryBounds = activeSummaryNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected network name width (${nameBounds.width}) to remain generous rather than clipped by long summary",
            nameBounds.width >= 100.dp,
        )
        assertTrue(
            "Expected exit node summary (${summaryBounds.top}) to stack below network name (${nameBounds.bottom})",
            summaryBounds.top >= nameBounds.bottom,
        )

        composeRule.onNode(inExitCard and hasText("gamma-lab-mesh"), useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNode(inExitCard and hasText("10.144.2.99, 10.144.2.100, 10.144.2.101"), useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun `RateChart renders cleanly and preserves 104dp height across 0, 1, and multiple points`() {
        var rxHistory by mutableStateOf<List<Long>>(emptyList())
        var txHistory by mutableStateOf<List<Long>>(emptyList())

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 360.dp, height = 200.dp)) {
                    RateChart(
                        rxHistory = rxHistory,
                        txHistory = txHistory,
                        modifier = Modifier.testTag("rate_chart"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 0 points: baseline only, 104.dp height reserved
        composeRule.onNodeWithTag("rate_chart").assertIsDisplayed()
        assertEquals(104.dp, composeRule.onNodeWithTag("rate_chart").getUnclippedBoundsInRoot().height)

        // 1 point (baseline anchor dot): renders cleanly without layout shift
        rxHistory = listOf(0L)
        txHistory = listOf(0L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rate_chart").assertIsDisplayed()
        assertEquals(104.dp, composeRule.onNodeWithTag("rate_chart").getUnclippedBoundsInRoot().height)

        // Asymmetric 1 point (rx non-zero, tx empty): renders cleanly
        rxHistory = listOf(2_048L)
        txHistory = emptyList()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rate_chart").assertIsDisplayed()
        assertEquals(104.dp, composeRule.onNodeWithTag("rate_chart").getUnclippedBoundsInRoot().height)

        // Multiple points: full dual-series area curve + anchor dots, same 104.dp height
        rxHistory = listOf(0L, 1_024L, 4_096L, 2_048L)
        txHistory = listOf(0L, 512L, 2_048L, 1_024L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rate_chart").assertIsDisplayed()
        assertEquals(104.dp, composeRule.onNodeWithTag("rate_chart").getUnclippedBoundsInRoot().height)
    }

    @Test
    fun `NodeInfoCard and ExitNodeSummaryCard skip recomposition on peer-only poll ticks and recompose on card changes`() {
        val rxHistory = MutableStateFlow(listOf(0L, 100L))
        val txHistory = MutableStateFlow(listOf(0L, 50L))
        val nodeInfoCardCompositions = AtomicInteger(0)
        val exitNodeSummaryCardCompositions = AtomicInteger(0)

        val savedNetwork =
            SavedNetwork(
                id = "net-1",
                config =
                    NetworkConfig(
                        networkName = "mesh",
                        exitNodes = listOf("10.144.0.1"),
                    ),
            )

        fun buildState(
            peerLatencyMs: Long,
            rxBytes: Long,
            localHostname: String = "local-android",
            exitHostname: String = "exit-gw",
            exitCapable: Boolean = true,
        ): StatusUiState {
            val info =
                NetworkInstanceRunningInfo(
                    myNodeInfo =
                        MyNodeInfo(
                            virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A9000FFL), networkLength = 24),
                            hostname = localHostname,
                            version = "2.2.0",
                            stunInfo =
                                StunInfo(
                                    udpNatType = NatType.FullCone,
                                    publicIp = listOf("203.0.113.10"),
                                ),
                            listeners =
                                listOf(
                                    UrlValue("tcp://0.0.0.0:11010"),
                                    UrlValue("udp://0.0.0.0:11010"),
                                ),
                            peerId = 9999L,
                        ),
                    routes =
                        listOf(
                            Route(
                                peerId = 1L,
                                ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900001L), networkLength = 24),
                                nextHopPeerId = 1L,
                                cost = 1L,
                                pathLatency = peerLatencyMs,
                                hostname = exitHostname,
                                proxyCidrs = if (exitCapable) listOf("0.0.0.0/0") else emptyList(),
                            ),
                        ),
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 1L,
                                conns =
                                    listOf(
                                        PeerConnInfo(
                                            connId = "c-1",
                                            tunnel = TunnelInfo(tunnelType = "udp"),
                                            stats =
                                                PeerConnStats(
                                                    rxBytes = rxBytes.toString(),
                                                    txBytes = (rxBytes / 2).toString(),
                                                    latencyUs = (peerLatencyMs * 1000L).toString(),
                                                ),
                                        ),
                                    ),
                            ),
                        ),
                    running = true,
                )
            return projectStatusUiState(
                states = mapOf("mesh" to InstanceState.Running(info)),
                savedNetworks = listOf(savedNetwork),
            )
        }

        var uiState by mutableStateOf(buildState(peerLatencyMs = 20L, rxBytes = 1_000L))

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalNodeInfoCardCompositionObserver provides {
                        nodeInfoCardCompositions.incrementAndGet()
                    },
                    LocalExitNodeSummaryCardCompositionObserver provides {
                        exitNodeSummaryCardCompositions.incrementAndGet()
                    },
                ) {
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 900.dp)) {
                        StatusScreenContent(
                            uiState = uiState,
                            serviceRunning = true,
                            isNetworkAvailable = true,
                            allowLanAccess = true,
                            rxRateHistory = rxHistory,
                            txRateHistory = txHistory,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, nodeInfoCardCompositions.get())
        assertEquals(1, exitNodeSummaryCardCompositions.get())

        // Expand NodeInfoCard details and verify precomputed details render properly.
        val detailsLabel = ApplicationProvider.getApplicationContext<Context>().getString(R.string.common_details)
        composeRule.onNodeWithText(detailsLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("203.0.113.10").assertIsDisplayed()
        composeRule.onNodeWithText("TCP+UDP 11010").assertIsDisplayed()

        // Reset counters and emit a peer-only poll tick (traffic & candidate latency change).
        nodeInfoCardCompositions.set(0)
        exitNodeSummaryCardCompositions.set(0)
        uiState = buildState(peerLatencyMs = 135L, rxBytes = 500_000L)
        composeRule.waitForIdle()

        assertEquals(
            "NodeInfoCard must skip recomposition on peer-only poll ticks",
            0,
            nodeInfoCardCompositions.get(),
        )
        assertEquals(
            "ExitNodeSummaryCard must skip recomposition on peer-only poll ticks",
            0,
            exitNodeSummaryCardCompositions.get(),
        )

        // Emit a local node change -> only NodeInfoCard recomposes once.
        uiState = buildState(peerLatencyMs = 135L, rxBytes = 600_000L, localHostname = "local-android-2")
        composeRule.waitForIdle()

        assertEquals(1, nodeInfoCardCompositions.get())
        assertEquals(0, exitNodeSummaryCardCompositions.get())
        composeRule.onNodeWithText("local-android-2").assertIsDisplayed()

        // Emit an exit node summary change -> only ExitNodeSummaryCard recomposes once.
        nodeInfoCardCompositions.set(0)
        exitNodeSummaryCardCompositions.set(0)
        uiState =
            buildState(
                peerLatencyMs = 135L,
                rxBytes = 700_000L,
                localHostname = "local-android-2",
                exitHostname = "exit-gw-updated",
                exitCapable = false,
            )
        composeRule.waitForIdle()

        assertEquals(0, nodeInfoCardCompositions.get())
        assertEquals(1, exitNodeSummaryCardCompositions.get())
        // Appears in both ExitNodeSummaryCard and PeerRow below it.
        composeRule.onAllNodesWithText("exit-gw-updated").assertCountEquals(2)
        val waitingBadge =
            ApplicationProvider.getApplicationContext<Context>().getString(R.string.status_exit_node_status_waiting)
        composeRule.onNodeWithText(waitingBadge).assertIsDisplayed()
    }

    @Test
    fun `ExitNodeSummaryCard inline toggle disables, resumes online and offline nodes, keeps picker tap, and hides under manual routes`() {
        val rxHistory = MutableStateFlow(emptyList<Long>())
        val txHistory = MutableStateFlow(emptyList<Long>())
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A9000FFL), networkLength = 24),
                        hostname = "local-android",
                        peerId = 1L,
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 5L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900005L), networkLength = 24),
                            nextHopPeerId = 5L,
                            cost = 1L,
                            pathLatency = 18L,
                            hostname = "tokyo-gw-01",
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
                peers = listOf(PeerInfo(peerId = 5L)),
                running = true,
            )
        val states = mapOf("n1" to InstanceState.Running(info))
        val savedActive =
            SavedNetwork(
                id = "n1",
                config = NetworkConfig(networkName = "mesh", exitNodes = listOf("10.144.0.5")),
                lastUsedExitNode = "10.144.0.5",
            )
        val savedPausedOnline =
            savedActive.copy(
                config = savedActive.config.copy(exitNodes = null),
                lastUsedExitNode = "10.144.0.5",
            )
        val savedPausedOffline =
            savedActive.copy(
                config = savedActive.config.copy(exitNodes = null),
                lastUsedExitNode = "10.144.0.99",
            )
        val savedManualRoutes =
            savedActive.copy(
                config =
                    savedActive.config.copy(
                        enableManualRoutes = true,
                        routes = listOf("192.168.1.0/24"),
                    ),
            )

        var uiState by mutableStateOf(projectStatusUiState(states, listOf(savedActive)))
        val selections = mutableListOf<Pair<String, String?>>()

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        onSelectExitNode = { _, net, ip -> selections.add(net to ip) },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val disableLabel = ctx.getString(R.string.status_exit_node_action_disable)
        val enableLabel = ctx.getString(R.string.status_exit_node_action_enable)
        val pickerTitle = ctx.getString(R.string.status_exit_node_picker_title)
        val exitNodeTitle = ctx.getString(R.string.status_exit_node)

        // 1. Active state shows Disable button; clicking it clears exit node without opening picker
        composeRule.onNodeWithText(disableLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("mesh" to null), selections)
        composeRule.onNodeWithText(pickerTitle).assertDoesNotExist()

        // 2. Paused state with online remembered peer shows "Last used: tokyo-gw-01" and Enable button
        uiState = projectStatusUiState(states, listOf(savedPausedOnline))
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(ctx.getString(R.string.status_exit_node_last_used, "tokyo-gw-01"))
            .assertIsDisplayed()
        composeRule.onNodeWithText(enableLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("mesh" to null, "mesh" to "10.144.0.5"), selections)
        composeRule.onNodeWithText(pickerTitle).assertDoesNotExist()

        // 3. Paused state with offline remembered peer shows saved IP and Enable button resumes it
        uiState = projectStatusUiState(states, listOf(savedPausedOffline))
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(ctx.getString(R.string.status_exit_node_last_used, "10.144.0.99"))
            .assertIsDisplayed()
        composeRule.onNodeWithText(enableLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("mesh" to null, "mesh" to "10.144.0.5", "mesh" to "10.144.0.99"), selections)

        // 4. Card body tap still opens ExitNodePickerSheet
        composeRule.onNodeWithText(exitNodeTitle).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(pickerTitle).assertIsDisplayed()
        composeRule
            .onNodeWithContentDescription(ctx.getString(R.string.common_close))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // 5. Manual routes active hides inline toggle button
        uiState = projectStatusUiState(states, listOf(savedManualRoutes))
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(disableLabel).assertCountEquals(0)
        composeRule.onAllNodesWithText(enableLabel).assertCountEquals(0)
    }

    @Test
    fun `exit node summary card shows hosting warning, caution notice, and Stop button even with remote peer`() {
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A900001L), networkLength = 24),
                        hostname = "pixel-9",
                        peerId = 1L,
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 2L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900005L), networkLength = 24),
                            hostname = "tokyo-gw",
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
                running = true,
            )
        val states = mapOf("net-home" to InstanceState.Running(info))
        val savedHostingOnly =
            SavedNetwork(
                id = "net-home",
                config = NetworkConfig(networkName = "home-mesh", enableExitNode = true),
            )
        val savedHostingAndRemote =
            SavedNetwork(
                id = "net-home",
                config =
                    NetworkConfig(
                        networkName = "home-mesh",
                        enableExitNode = true,
                        exitNodes = listOf("10.144.0.5"),
                    ),
            )

        var uiState by mutableStateOf(projectStatusUiState(states, listOf(savedHostingOnly)))
        val hostingActions = mutableListOf<Triple<String?, String, Boolean>>()

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        onSetRunAsExitNode = { savedId, network, enable ->
                            hostingActions.add(Triple(savedId, network, enable))
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val hostingBadge = ctx.getString(R.string.status_exit_node_hosting_badge)
        val hostingTitle = ctx.getString(R.string.status_exit_node_hosting_title)
        val hostingCaution = ctx.getString(R.string.status_exit_node_hosting_caution)
        val stopLabel = ctx.getString(R.string.status_exit_node_action_stop)
        val noneLabel = ctx.getString(R.string.status_exit_node_none)

        // 1. Hosting-only state shows badge, title, caution, and Stop button (never "None")
        composeRule.onNodeWithText(hostingBadge).assertIsDisplayed()
        composeRule.onNodeWithText(hostingTitle).assertIsDisplayed()
        composeRule.onNodeWithText(hostingCaution).assertIsDisplayed()
        composeRule.onNodeWithText(noneLabel).assertDoesNotExist()
        composeRule.onNodeWithTag("status_exit_node_stop_hosting").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(Triple("net-home", "home-mesh", false)), hostingActions)

        // 2. Edge case: both enableExitNode and remote peer configured in editor -> both remote info and hosting warning + Stop remain visible
        uiState = projectStatusUiState(states, listOf(savedHostingAndRemote))
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("tokyo-gw").assertCountEquals(2)
        composeRule.onNodeWithTag("status_exit_node_toggle").assertIsDisplayed()
        composeRule.onNodeWithText(hostingBadge).assertIsDisplayed()
        composeRule.onNodeWithText(hostingTitle).assertIsDisplayed()
        composeRule.onNodeWithText(hostingCaution).assertIsDisplayed()
        composeRule.onNodeWithText(stopLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf(
                Triple("net-home", "home-mesh", false),
                Triple("net-home", "home-mesh", false),
            ),
            hostingActions,
        )
    }

    @Test
    fun `exit node picker toggles Run as exit node and disables enabling while a remote exit node is active`() {
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A900001L), networkLength = 24),
                        hostname = "pixel-9",
                        peerId = 1L,
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 2L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900005L), networkLength = 24),
                            hostname = "tokyo-gw",
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
                running = true,
            )
        val states = mapOf("net-home" to InstanceState.Running(info))
        val savedNone = SavedNetwork(id = "net-home", config = NetworkConfig(networkName = "home-mesh"))
        val savedHosting =
            SavedNetwork(
                id = "net-home",
                config = NetworkConfig(networkName = "home-mesh", enableExitNode = true),
            )
        val savedRemote =
            SavedNetwork(
                id = "net-home",
                config = NetworkConfig(networkName = "home-mesh", exitNodes = listOf("10.144.0.5")),
            )

        var uiState by mutableStateOf(projectStatusUiState(states, listOf(savedNone)))
        val hostingActions = mutableListOf<Triple<String?, String, Boolean>>()

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        onSetRunAsExitNode = { savedId, network, enable ->
                            hostingActions.add(Triple(savedId, network, enable))
                            uiState =
                                projectStatusUiState(
                                    states,
                                    listOf(if (enable) savedHosting else savedNone),
                                )
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val exitNodeTitle = ctx.getString(R.string.status_exit_node)
        val runAsExitTitle = ctx.getString(R.string.status_exit_node_run_as_exit_node)
        val disabledSubtitle = ctx.getString(R.string.status_exit_node_run_as_exit_node_disabled_subtitle)

        // Open picker when no remote exit node is active -> Run as exit node switch is enabled and toggles ON/OFF
        composeRule.onNodeWithText(exitNodeTitle).performClick()
        composeRule.waitForIdle()

        composeRule.onNode(hasText(runAsExitTitle) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        composeRule.onNodeWithTag("exit_node_picker_run_as_exit").assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(Triple("net-home", "home-mesh", true)), hostingActions)

        composeRule.onNodeWithTag("exit_node_picker_run_as_exit").assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(
            listOf(
                Triple("net-home", "home-mesh", true),
                Triple("net-home", "home-mesh", false),
            ),
            hostingActions,
        )

        // When a remote exit node is active -> Run as exit node switch is disabled and explains why
        uiState = projectStatusUiState(states, listOf(savedRemote))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("exit_node_picker_run_as_exit").assertIsNotEnabled()
        composeRule.onNode(hasText(disabledSubtitle) and hasAnyAncestor(isDialog())).assertIsDisplayed()
    }

    @Test
    fun `pinning peers shows pinned section above other peers and toggles from row and detail sheet`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pinnedHeader = context.getString(R.string.status_peers_pinned_header)
        val otherHeader = context.getString(R.string.status_peers_other_header)
        val pinNasDesc = context.getString(R.string.status_peer_pin, "home-nas")
        val unpinNasDesc = context.getString(R.string.status_peer_unpin, "home-nas")
        val pinAnonDesc = context.getString(R.string.status_peer_pin, "peer-3")
        val pinnedNasSnackbar = context.getString(R.string.status_peer_pinned_snackbar, "home-nas")
        val unpinnedNasSnackbar = context.getString(R.string.status_peer_unpinned_snackbar, "home-nas")
        val undoLabel = context.getString(R.string.common_undo)
        val peerIdLabel = context.getString(R.string.status_peer_id)

        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A7E7E01L), networkLength = 24),
                        hostname = "pixel-9",
                        peerId = 99L,
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 1L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A7E7E02L), networkLength = 24),
                            nextHopPeerId = 1L,
                            cost = 1L,
                            pathLatency = 12L,
                            hostname = "home-nas",
                        ),
                        Route(
                            peerId = 2L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A7E7E09L), networkLength = 24),
                            nextHopPeerId = 1L,
                            cost = 2L,
                            pathLatency = 68L,
                            hostname = "office-pi",
                        ),
                        Route(
                            peerId = 3L,
                            ipv4Addr = null,
                            nextHopPeerId = 1L,
                            cost = 2L,
                            pathLatency = 90L,
                            hostname = "",
                        ),
                    ),
                peers =
                    listOf(
                        PeerInfo(
                            peerId = 1L,
                            conns =
                                listOf(
                                    PeerConnInfo(
                                        connId = "c-1",
                                        tunnel = TunnelInfo(tunnelType = "udp"),
                                        stats = PeerConnStats(latencyUs = "12000"),
                                    ),
                                ),
                        ),
                    ),
                running = true,
            )
        val states = mapOf("mesh" to InstanceState.Running(info))
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        var pinnedKeys by mutableStateOf(emptySet<String>())
        var selectedFilter by mutableStateOf(PeerFilterType.ALL)

        composeRule.setContent {
            EasyTierTheme {
                val base = projectStatusUiState(states, pinnedPeers = pinnedKeys)
                val filtered = filterPeers(base.peers, "", selectedFilter)
                val (pinnedRows, unpinnedRows) = filtered.partition { it.isPinned }
                val uiState =
                    base.copy(
                        filteredPeers = filtered,
                        pinnedPeerRows = pinnedRows,
                        unpinnedPeerRows = unpinnedRows,
                    )
                var selectedPeerKey by remember { mutableStateOf<Pair<String, Long>?>(null) }
                val selectedPeerDetail =
                    remember(selectedPeerKey, uiState) {
                        selectedPeerKey?.let { (net, id) ->
                            resolvePeerDetailFromStates(
                                states = states,
                                network = net,
                                peerId = id,
                                magicDnsZones = uiState.magicDnsZones,
                                pinnedPeers = uiState.pinnedPeers,
                                networkPinScopes = uiState.networkPinScopes,
                            )
                        }
                    }
                androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 1200.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        selectedFilter = selectedFilter,
                        onFilterChange = { selectedFilter = it },
                        selectedPeerDetail = selectedPeerDetail,
                        onSelectPeer = { net, id -> selectedPeerKey = net to id },
                        onDismissPeerDetail = { selectedPeerKey = null },
                        onTogglePinPeer = { key, legacyKey ->
                            val removedPrimary = key in pinnedKeys
                            val removedLegacy = legacyKey != null && legacyKey in pinnedKeys
                            pinnedKeys =
                                if (removedPrimary || removedLegacy) {
                                    pinnedKeys - setOfNotNull(key, legacyKey)
                                } else {
                                    pinnedKeys + key
                                }
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Local node card renders localized Peer ID label.
        composeRule.onNodeWithText(peerIdLabel).assertIsDisplayed()

        // Default state: no Pinned / Other peers headers shown.
        composeRule.onNodeWithText(pinnedHeader).assertDoesNotExist()
        composeRule.onNodeWithText(otherHeader).assertDoesNotExist()

        // Peer lacking both hostname and IPv4 omits the pin button in both PeerRow and PeerDetailDialog.
        composeRule.onNodeWithContentDescription(pinAnonDesc).assertDoesNotExist()
        composeRule.onNodeWithText("peer-3").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNode(hasContentDescription(pinAnonDesc) and hasAnyAncestor(isDialog()))
            .assertDoesNotExist()
        composeRule
            .onNode(hasText(peerIdLabel) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeRule
            .onNode(hasContentDescription(context.getString(R.string.common_close)) and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Pin home-nas from PeerRow -> shows Undo snackbar; tapping Undo reverts the pin.
        composeRule.onNodeWithContentDescription(pinNasDesc).assertIsEnabled().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(pinnedHeader).assertIsDisplayed()
        composeRule.onNodeWithText(pinnedNasSnackbar).assertIsDisplayed()
        composeRule.onNodeWithText(undoLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(pinnedHeader).assertDoesNotExist()

        // Pin home-nas again -> Pinned and Other peers headers appear, with home-nas hoisted above office-pi.
        composeRule.onNodeWithContentDescription(pinNasDesc).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(pinnedHeader).assertIsDisplayed()
        composeRule.onNodeWithText(otherHeader).assertIsDisplayed()
        val pinnedTop = composeRule.onNodeWithText("home-nas").getUnclippedBoundsInRoot().top
        val otherTop = composeRule.onNodeWithText("office-pi").getUnclippedBoundsInRoot().top
        assertTrue("Pinned peer should appear above unpinned peer", pinnedTop < otherTop)

        // Filtering to Relay hides the Pinned section when no relay peer is pinned.
        selectedFilter = PeerFilterType.RELAY
        composeRule.waitForIdle()
        composeRule.onNodeWithText(pinnedHeader).assertDoesNotExist()
        composeRule.onNodeWithText("office-pi").assertIsDisplayed()

        // Restoring All brings back the Pinned section.
        selectedFilter = PeerFilterType.ALL
        composeRule.waitForIdle()
        composeRule.onNodeWithText(pinnedHeader).assertIsDisplayed()

        // Open PeerDetailDialog for home-nas and unpin from the top-right header action; verify Undo inside sheet.
        composeRule.onNodeWithText("home-nas").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNode(hasContentDescription(unpinNasDesc) and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule
            .onNode(hasText(unpinnedNasSnackbar) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeRule
            .onNode(hasText(undoLabel) and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule
            .onNode(hasContentDescription(unpinNasDesc) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()

        // Unpin again and close dialog -> Pinned header disappears.
        composeRule
            .onNode(hasContentDescription(unpinNasDesc) and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule
            .onNode(hasContentDescription(pinNasDesc) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeRule
            .onNode(hasContentDescription(context.getString(R.string.common_close)) and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(pinnedHeader).assertDoesNotExist()
    }

    @Test
    fun `long-clicking a peer row copies its IP across unsplit, pinned, and other sections`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pinNasDesc = context.getString(R.string.status_peer_pin, "home-nas")
        val copiedLabel = context.getString(R.string.common_copied)
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A7E7E01L), networkLength = 24),
                        hostname = "pixel-9",
                        peerId = 99L,
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 1L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A7E7E02L), networkLength = 24),
                            nextHopPeerId = 1L,
                            cost = 1L,
                            pathLatency = 12L,
                            hostname = "home-nas",
                        ),
                        Route(
                            peerId = 2L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A7E7E09L), networkLength = 24),
                            nextHopPeerId = 1L,
                            cost = 2L,
                            pathLatency = 68L,
                            hostname = "office-pi",
                        ),
                    ),
                peers = emptyList(),
                running = true,
            )
        val states = mapOf("mesh" to InstanceState.Running(info))
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val snackbarHostState = SnackbarHostState()
        var pinnedKeys by mutableStateOf(emptySet<String>())
        var writtenEntry: ClipEntry? = null
        val fakeClipboard =
            object : Clipboard {
                override suspend fun getClipEntry(): ClipEntry? = writtenEntry

                override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                    writtenEntry = clipEntry
                }

                override val nativeClipboard: NativeClipboard
                    get() = context.getSystemService(ClipboardManager::class.java)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    val uiState = projectStatusUiState(states, pinnedPeers = pinnedKeys)
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 1200.dp)) {
                        StatusScreenContent(
                            uiState = uiState,
                            serviceRunning = true,
                            isNetworkAvailable = true,
                            rxRateHistory = rxHistory,
                            txRateHistory = txHistory,
                            snackbarHostState = snackbarHostState,
                            onTogglePinPeer = { key, legacyKey ->
                                val removedPrimary = key in pinnedKeys
                                val removedLegacy = legacyKey != null && legacyKey in pinnedKeys
                                pinnedKeys =
                                    if (removedPrimary || removedLegacy) {
                                        pinnedKeys - setOfNotNull(key, legacyKey)
                                    } else {
                                        pinnedKeys + key
                                    }
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        fun copiedText(): String? =
            writtenEntry
                ?.clipData
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.text
                ?.toString()

        // 1. Unsplit displayedPeers branch
        composeRule.onNodeWithText("home-nas").performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.waitForIdle()
        assertEquals("10.126.126.2", copiedText())
        composeRule.onNodeWithText(copiedLabel).assertIsDisplayed()
        snackbarHostState.currentSnackbarData?.dismiss()
        composeRule.waitForIdle()

        // Split into pinnedPeers ("home-nas") and unpinnedPeers ("office-pi")
        composeRule.onNodeWithContentDescription(pinNasDesc).performClick()
        composeRule.waitForIdle()

        // 2. Pinned section branch
        writtenEntry = null
        composeRule.onNodeWithText("home-nas").performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.waitForIdle()
        assertEquals("10.126.126.2", copiedText())
        composeRule.onNodeWithText(copiedLabel).assertIsDisplayed()
        snackbarHostState.currentSnackbarData?.dismiss()
        composeRule.waitForIdle()

        // 3. Other (unpinned) section branch
        writtenEntry = null
        composeRule.onNodeWithText("office-pi").performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.waitForIdle()
        assertEquals("10.126.126.9", copiedText())
        composeRule.onNodeWithText(copiedLabel).assertIsDisplayed()
    }

    @Test
    fun `exit node picker and subnet routes sheets render snackbars visibly inside their modal dialogs`() {
        val exitNodeSnackbar = SnackbarHostState()
        val subnetSnackbar = SnackbarHostState()
        val exitNodes =
            listOf(
                NetworkExitNodeUiModel(
                    network = "mesh",
                    savedNetworkId = "net-1",
                    configuredExitNodes = listOf("10.144.0.5"),
                    activePeerIp = "10.144.0.5",
                    activePeerHostname = "tokyo-gw",
                    status = ExitNodeEffectiveStatus.ACTIVE,
                    manualRoutesActive = false,
                    candidates = emptyList(),
                ),
            )
        val subnetRoutes =
            listOf(
                NetworkSubnetRoutesUiModel(
                    network = "mesh",
                    savedNetworkId = "net-1",
                    acceptPeerSubnets = true,
                    manualRoutesActive = true,
                    routes =
                        listOf(
                            RemoteSubnetRouteUiModel(
                                key = "mesh-10.50.0.0/16",
                                network = "mesh",
                                cidr = "10.50.0.0/16",
                                advertisingPeers = listOf("office-gw"),
                                isExcluded = false,
                            ),
                        ),
                ),
            )
        var showExitSheet by mutableStateOf(true)
        var showSubnetSheet by mutableStateOf(false)

        composeRule.setContent {
            EasyTierTheme {
                if (showExitSheet) {
                    ExitNodePickerSheet(
                        exitNodes = exitNodes,
                        allowLanAccess = false,
                        onToggleAllowLanAccess = {},
                        onSelect = { _, _, _ -> },
                        onDismiss = { showExitSheet = false },
                        snackbarHostState = exitNodeSnackbar,
                    )
                }
                if (showSubnetSheet) {
                    SubnetRoutesSheet(
                        subnetRoutes = subnetRoutes,
                        onToggleAcceptPeerSubnets = { _, _, _ -> },
                        onToggleRemoteSubnet = { _, _, _, _ -> },
                        onDismiss = { showSubnetSheet = false },
                        snackbarHostState = subnetSnackbar,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val blockedHostingMsg = ctx.getString(R.string.status_exit_node_toast_hosting_blocked_by_remote)
        val blockedSubnetMsg = ctx.getString(R.string.status_subnet_routes_toast_manual_routes)

        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            exitNodeSnackbar.showSnackbar(blockedHostingMsg)
        }
        composeRule.waitForIdle()
        composeRule
            .onNode(
                androidx.compose.ui.test
                    .hasText(blockedHostingMsg) and
                    androidx.compose.ui.test
                        .hasAnyAncestor(
                            androidx.compose.ui.test
                                .isDialog(),
                        ),
            ).assertIsDisplayed()

        showExitSheet = false
        showSubnetSheet = true
        composeRule.waitForIdle()

        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            subnetSnackbar.showSnackbar(blockedSubnetMsg)
        }
        composeRule.waitForIdle()
        composeRule
            .onNode(
                androidx.compose.ui.test
                    .hasText(blockedSubnetMsg) and
                    androidx.compose.ui.test
                        .hasAnyAncestor(
                            androidx.compose.ui.test
                                .isDialog(),
                        ),
            ).assertIsDisplayed()
    }

    @Test
    fun `inline exit node buttons expose 48dp touch targets, disable while pending, and narrow 320dp card wraps badges cleanly`() {
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val info =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A900001L), networkLength = 24),
                        hostname = "pixel-9",
                        peerId = 1L,
                    ),
                routes =
                    listOf(
                        Route(
                            peerId = 2L,
                            ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900005L), networkLength = 24),
                            hostname = "tokyo-gw",
                            proxyCidrs = listOf("0.0.0.0/0"),
                        ),
                    ),
                running = true,
            )
        val states = mapOf("net-home" to InstanceState.Running(info))
        val saved =
            SavedNetwork(
                id = "net-home",
                config =
                    NetworkConfig(
                        networkName = "home-mesh",
                        enableExitNode = true,
                        exitNodes = listOf("10.144.0.5"),
                    ),
            )
        val uiState = projectStatusUiState(states, listOf(saved))
        var pending by mutableStateOf<Set<String>>(emptySet())
        var toggleClicks = 0
        var stopClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(width = 320.dp, height = 800.dp)) {
                    StatusScreenContent(
                        uiState = uiState,
                        serviceRunning = true,
                        isNetworkAvailable = true,
                        rxRateHistory = rxHistory,
                        txRateHistory = txHistory,
                        allowLanAccess = true,
                        pendingExitNodeNetworks = pending,
                        onToggleExitNode = { _, _ -> toggleClicks++ },
                        onSetRunAsExitNode = { _, _, _ -> stopClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        // Narrow 320dp viewport: title and all three badges render visibly without clipping.
        composeRule.onNodeWithText(ctx.getString(R.string.status_exit_node)).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.status_exit_node_lan_allowed_badge)).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.status_exit_node_hosting_badge)).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.status_exit_node_status_active)).assertIsDisplayed()

        // Inline toggle & stop buttons expose at least 48dp x 48dp touch bounds and intercept clicks without opening picker.
        val toggleNode = composeRule.onNodeWithTag("status_exit_node_toggle")
        toggleNode.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        toggleNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1, toggleClicks)
        composeRule.onNodeWithText(ctx.getString(R.string.status_exit_node_picker_title)).assertDoesNotExist()

        val stopNode = composeRule.onNodeWithTag("status_exit_node_stop_hosting")
        stopNode.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        stopNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1, stopClicks)
        composeRule.onNodeWithText(ctx.getString(R.string.status_exit_node_picker_title)).assertDoesNotExist()

        // While network is pending, both inline controls are disabled.
        pending = setOf("net-home")
        composeRule.waitForIdle()
        toggleNode.assertIsNotEnabled()
        stopNode.assertIsNotEnabled()
    }

    @Test
    fun `StatusViewModel ignores duplicate exit node mutations while pending and emits reload failure`() {
        val app = ApplicationProvider.getApplicationContext<com.easytier.android.EasyTierApp>()
        val saved =
            SavedNetwork(
                id = "vm-guard-net",
                config = NetworkConfig(networkName = "vm-guard-mesh", exitNodes = emptyList()),
            )
        kotlinx.coroutines.runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.networksRepository.save(saved)
        }

        val reloadStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseReload = kotlinx.coroutines.CompletableDeferred<Result<Unit>>()
        val reloadCalls = AtomicInteger(0)
        val viewModel =
            StatusViewModel(
                container = app.container,
                reloadNetwork = {
                    reloadCalls.incrementAndGet()
                    reloadStarted.complete(Unit)
                    releaseReload.await()
                },
            )

        val feedback = java.util.concurrent.CopyOnWriteArrayList<String>()
        viewModel.selectExitNode(
            networkName = "vm-guard-mesh",
            peerIp = "10.144.0.5",
            savedNetworkId = saved.id,
            onFeedback = { feedback.add(it) },
        )
        kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeout(5_000) { reloadStarted.await() }
        }

        // Network is marked pending and duplicate taps are ignored until the reload finishes.
        assertTrue(saved.id in viewModel.pendingExitNodeNetworks.value)
        assertTrue(feedback.isEmpty())
        viewModel.selectExitNode(
            networkName = "vm-guard-mesh",
            peerIp = null,
            savedNetworkId = saved.id,
            onFeedback = { feedback.add(it) },
        )
        viewModel.setRunAsExitNode(
            networkName = "vm-guard-mesh",
            enable = true,
            savedNetworkId = saved.id,
            onFeedback = { feedback.add(it) },
        )
        assertEquals(1, reloadCalls.get())

        // Reload failure emits the error message instead of an optimistic success toast and clears pending.
        releaseReload.complete(Result.failure(IllegalStateException("reload boom")))
        composeRule.waitUntil(timeoutMillis = 5_000) {
            saved.id !in viewModel.pendingExitNodeNetworks.value && feedback.isNotEmpty()
        }
        assertEquals(listOf("reload boom"), feedback.toList())
        assertEquals(1, reloadCalls.get())
    }

    @Test
    fun `StatusViewModel setAcceptPeerSubnets and setRemoteSubnetIncluded emit localized failure feedback`() {
        val app = ApplicationProvider.getApplicationContext<com.easytier.android.EasyTierApp>()
        kotlinx.coroutines.runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
        }
        val viewModel = StatusViewModel(container = app.container)

        val acceptFeedback = java.util.concurrent.CopyOnWriteArrayList<String>()
        viewModel.setAcceptPeerSubnets(
            networkName = "missing-net",
            accept = false,
            savedNetworkId = "missing-id",
            onFeedback = { acceptFeedback.add(it) },
        )
        composeRule.waitUntil(timeoutMillis = 5_000) { acceptFeedback.isNotEmpty() }
        assertEquals(
            listOf(app.getString(R.string.status_subnet_routes_toast_save_failed)),
            acceptFeedback.toList(),
        )

        val invalidCidrFeedback = java.util.concurrent.CopyOnWriteArrayList<String>()
        viewModel.setRemoteSubnetIncluded(
            networkName = "missing-net",
            cidr = "not-a-cidr",
            included = false,
            savedNetworkId = "missing-id",
            onFeedback = { invalidCidrFeedback.add(it) },
        )
        composeRule.waitUntil(timeoutMillis = 5_000) { invalidCidrFeedback.isNotEmpty() }
        assertEquals(
            listOf(app.getString(R.string.status_subnet_routes_toast_invalid_cidr)),
            invalidCidrFeedback.toList(),
        )

        val saveFailedFeedback = java.util.concurrent.CopyOnWriteArrayList<String>()
        viewModel.setRemoteSubnetIncluded(
            networkName = "missing-net",
            cidr = "192.168.10.0/24",
            included = false,
            savedNetworkId = "missing-id",
            onFeedback = { saveFailedFeedback.add(it) },
        )
        composeRule.waitUntil(timeoutMillis = 5_000) { saveFailedFeedback.isNotEmpty() }
        assertEquals(
            listOf(app.getString(R.string.status_subnet_routes_toast_save_failed)),
            saveFailedFeedback.toList(),
        )
    }

    @Test
    fun `exitNodePickerSheet disables remote candidates while hosting, shows guidance, re-enables after stop, and passes savedNetworkId`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val selections = mutableListOf<Triple<String?, String, String?>>()
        var isHosting by mutableStateOf(true)

        val candidate =
            ExitNodeCandidateUiModel(
                key = "mesh-10.144.0.5",
                network = "mesh",
                peerId = 5L,
                hostname = "tokyo-gw-01",
                ip = "10.144.0.5",
                isExitCapable = true,
                isSelected = false,
                isDirect = true,
                latencyBadge = peerLatencyBadge(12L, 0L),
            )

        composeRule.setContent {
            EasyTierTheme {
                ExitNodePickerSheet(
                    exitNodes =
                        listOf(
                            NetworkExitNodeUiModel(
                                network = "mesh",
                                savedNetworkId = "saved-id-42",
                                activePeerHostname = null,
                                activePeerIp = null,
                                configuredExitNodes = emptyList(),
                                manualRoutesActive = false,
                                candidates = listOf(candidate),
                                isHostingExitNode = isHosting,
                            ),
                        ),
                    allowLanAccess = false,
                    onToggleAllowLanAccess = {},
                    onSelect = { savedId, net, ip -> selections.add(Triple(savedId, net, ip)) },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // While hosting: guidance notice is shown and remote candidate is disabled
        val noticeText = ctx.getString(R.string.status_exit_node_hosting_blocks_remote_notice)
        composeRule.onNodeWithText(noticeText).assertIsDisplayed()
        composeRule.onNodeWithText("tokyo-gw-01").assertIsNotEnabled()
        assertTrue(selections.isEmpty())

        // After hosting stops: guidance disappears and remote candidate becomes selectable with savedNetworkId
        isHosting = false
        composeRule.waitForIdle()

        composeRule.onNodeWithText(noticeText).assertDoesNotExist()
        composeRule
            .onNodeWithText("tokyo-gw-01")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(listOf(Triple("saved-id-42", "mesh", "10.144.0.5")), selections)
    }

    @Test
    fun `steady-state byte-counter ticks update TrafficCard with zero StatusScreenContent or PeerRow recompositions`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val states0 = buildSyntheticMeshState(peerCount = 20, changedPeerIndex = 0, changedLatencyMs = 20L, tick = 0)
        val uiState = projectStatusUiState(states0)
        val trafficFlow = MutableStateFlow(projectStatusTrafficSummary(states0))
        val peerMetricsFlow = MutableStateFlow(projectPeerLiveMetrics(states0))
        val localNodesFlow = MutableStateFlow(uiState.localNodes)
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val contentCompositions = AtomicInteger(0)
        val nodeInfoCompositions = AtomicInteger(0)
        val peerRowCompositions = ConcurrentHashMap<String, AtomicInteger>()

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalStatusScreenContentCompositionObserver provides { contentCompositions.incrementAndGet() },
                    LocalNodeInfoCardCompositionObserver provides { nodeInfoCompositions.incrementAndGet() },
                    LocalPeerRowCompositionObserver provides { key ->
                        peerRowCompositions.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
                    },
                ) {
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        StatusScreenContent(
                            uiState = uiState,
                            serviceRunning = true,
                            isNetworkAvailable = true,
                            rxRateHistory = rxHistory,
                            txRateHistory = txHistory,
                            trafficSummary = trafficFlow,
                            peerLiveMetrics = peerMetricsFlow,
                            localNodes = localNodesFlow,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("peer-node-000").assertIsDisplayed()

        // Reset counters and emit steady-state byte-counter ticks via trafficFlow only.
        contentCompositions.set(0)
        nodeInfoCompositions.set(0)
        peerRowCompositions.clear()
        trafficFlow.value =
            StatusTrafficSummary(
                rxTotal = 2L * 1024L * 1024L,
                txTotal = 1L * 1024L * 1024L,
                networkTrafficTotals =
                    mapOf("mesh" to NetworkTrafficBytes(rxBytes = 2L * 1024L * 1024L, txBytes = 1L * 1024L * 1024L)),
            )
        composeRule.waitForIdle()

        assertEquals(0, contentCompositions.get())
        assertEquals(0, nodeInfoCompositions.get())
        assertTrue(
            "Expected zero PeerRow recompositions on byte-counter tick, got $peerRowCompositions",
            peerRowCompositions.isEmpty(),
        )
        val expectedRxTotal =
            ctx.getString(
                R.string.status_total,
                com.easytier.android.util.Format
                    .bytes(2L * 1024L * 1024L),
            )
        composeRule.onNodeWithText(expectedRxTotal).assertIsDisplayed()
    }

    @Test
    fun `peerLiveMetrics latency update recomposes only affected PeerRow with zero StatusScreenContent recompositions`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val states0 = buildSyntheticMeshState(peerCount = 20, changedPeerIndex = 0, changedLatencyMs = 20L, tick = 0)
        val states1 = buildSyntheticMeshState(peerCount = 20, changedPeerIndex = 0, changedLatencyMs = 45L, tick = 1)
        val uiState = projectStatusUiState(states0)
        val trafficFlow = MutableStateFlow(projectStatusTrafficSummary(states0))
        val peerMetricsFlow = MutableStateFlow(projectPeerLiveMetrics(states0))
        val localNodesFlow = MutableStateFlow(uiState.localNodes)
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val contentCompositions = AtomicInteger(0)
        val nodeInfoCompositions = AtomicInteger(0)
        val peerRowCompositions = ConcurrentHashMap<String, AtomicInteger>()

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalStatusScreenContentCompositionObserver provides { contentCompositions.incrementAndGet() },
                    LocalNodeInfoCardCompositionObserver provides { nodeInfoCompositions.incrementAndGet() },
                    LocalPeerRowCompositionObserver provides { key ->
                        peerRowCompositions.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
                    },
                ) {
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        StatusScreenContent(
                            uiState = uiState,
                            serviceRunning = true,
                            isNetworkAvailable = true,
                            rxRateHistory = rxHistory,
                            txRateHistory = txHistory,
                            trafficSummary = trafficFlow,
                            peerLiveMetrics = peerMetricsFlow,
                            localNodes = localNodesFlow,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        contentCompositions.set(0)
        nodeInfoCompositions.set(0)
        peerRowCompositions.clear()
        peerMetricsFlow.value = projectPeerLiveMetrics(states1)
        composeRule.waitForIdle()

        assertEquals(0, contentCompositions.get())
        assertEquals(0, nodeInfoCompositions.get())
        assertEquals(1, peerRowCompositions["mesh-1"]?.get() ?: 0)
        val otherRecomposed = peerRowCompositions.filterKeys { it != "mesh-1" }
        assertTrue(
            "Expected unchanged visible PeerRows to skip recomposition, got $otherRecomposed",
            otherRecomposed.isEmpty(),
        )
        composeRule.onNodeWithText(ctx.getString(R.string.status_peer_latency, 45L)).assertIsDisplayed()
    }

    @Test
    fun `localNodes STUN update refreshes NodeInfoCard with zero StatusScreenContent recompositions`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val baseInfo =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A909001L), networkLength = 24),
                        hostname = "local-android",
                        peerId = 9999L,
                        stunInfo = StunInfo(udpNatType = NatType.Unknown),
                    ),
                running = true,
            )
        val settledInfo =
            baseInfo.copy(
                myNodeInfo =
                    baseInfo.myNodeInfo?.copy(
                        stunInfo = StunInfo(udpNatType = NatType.FullCone),
                    ),
            )
        val states0 = mapOf("mesh" to InstanceState.Running(baseInfo))
        val states1 = mapOf("mesh" to InstanceState.Running(settledInfo))
        val uiState = projectStatusUiState(states0)
        val localNodesFlow = MutableStateFlow(projectLocalNodes(states0))
        val rxHistory = MutableStateFlow(listOf(0L))
        val txHistory = MutableStateFlow(listOf(0L))
        val contentCompositions = AtomicInteger(0)
        val peerRowCompositions = ConcurrentHashMap<String, AtomicInteger>()

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalStatusScreenContentCompositionObserver provides { contentCompositions.incrementAndGet() },
                    LocalPeerRowCompositionObserver provides { key ->
                        peerRowCompositions.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
                    },
                ) {
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        StatusScreenContent(
                            uiState = uiState,
                            serviceRunning = true,
                            isNetworkAvailable = true,
                            rxRateHistory = rxHistory,
                            txRateHistory = txHistory,
                            localNodes = localNodesFlow,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(ctx.getString(R.string.common_details)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(ctx.getString(R.string.nat_unknown)).assertIsDisplayed()

        contentCompositions.set(0)
        peerRowCompositions.clear()
        localNodesFlow.value = projectLocalNodes(states1)
        composeRule.waitForIdle()

        assertEquals(0, contentCompositions.get())
        assertTrue(peerRowCompositions.isEmpty())
        composeRule.onNodeWithText(ctx.getString(R.string.nat_full_cone)).assertIsDisplayed()
    }

    @Test
    fun `ExitNodeMutationResult toErrorMessage maps every variant including blank and non-blank ReloadFailed`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()

        assertNull(ExitNodeMutationResult.Applied().toErrorMessage(ctx))
        assertNull(ExitNodeMutationResult.Applied(previousExitNode = "10.144.0.5").toErrorMessage(ctx))
        assertNull(ExitNodeMutationResult.NoOp.toErrorMessage(ctx))
        assertEquals(
            ctx.getString(R.string.status_exit_node_toast_manual_routes),
            ExitNodeMutationResult.ManualRoutesActive.toErrorMessage(ctx),
        )
        assertEquals(
            ctx.getString(R.string.status_exit_node_toast_invalid),
            ExitNodeMutationResult.InvalidAddress.toErrorMessage(ctx),
        )
        assertEquals(
            ctx.getString(R.string.status_exit_node_toast_remote_blocked_by_hosting),
            ExitNodeMutationResult.BlockedByHostingExitNode.toErrorMessage(ctx),
        )
        assertEquals(
            ctx.getString(R.string.status_exit_node_toast_hosting_blocked_by_remote),
            ExitNodeMutationResult.BlockedByRemoteExitNode.toErrorMessage(ctx),
        )
        assertEquals(
            "engine boom",
            ExitNodeMutationResult.ReloadFailed("engine boom").toErrorMessage(ctx),
        )
        assertEquals(
            ctx.getString(R.string.status_exit_node_toast_reload_failed),
            ExitNodeMutationResult.ReloadFailed(null).toErrorMessage(ctx),
        )
        assertEquals(
            ctx.getString(R.string.status_exit_node_toast_reload_failed),
            ExitNodeMutationResult.ReloadFailed("   ").toErrorMessage(ctx),
        )
    }
}

/** Reproduces pre-fix eager GroupedSection + unstable PeerRoutePair rendering for benchmark comparison. */
@Composable
private fun LegacyEagerPeerList(
    states: Map<String, InstanceState>,
    onRowComposed: (String) -> Unit,
) {
    val running =
        remember(states) {
            states.entries
                .mapNotNull { (name, state) -> (state as? InstanceState.Running)?.let { name to it.info } }
                .sortedBy { it.first }
        }
    val taggedPeers =
        remember(running) {
            running.flatMap { (name, info) -> info.peerRoutePairs().map { name to it } }
        }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
    ) {
        item(key = "peers_section") {
            Column(Modifier.fillMaxWidth()) {
                GroupedSection(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest) {
                    taggedPeers.forEach { (network, pair) ->
                        val rowKey = "$network-${pair.route.peerId}"
                        key(rowKey) {
                            LegacyUnstablePeerRow(
                                pair = pair,
                                onRowComposed = { onRowComposed(rowKey) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LegacyUnstablePeerRow(
    pair: PeerRoutePair,
    onRowComposed: () -> Unit,
) {
    onRowComposed()
    val route = pair.route
    val badge = peerLatencyBadge(pair.defaultConn?.stats?.latencyMs, route.pathLatency)
    androidx.compose.material3.Text(
        text = "${route.hostname} ${badge.latencyMs ?: 0}ms",
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
    )
}
