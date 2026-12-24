package com.easytier.android.core.vpn

import android.content.pm.PackageManager
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.screens.settings.InstalledAppItem
import com.easytier.android.ui.screens.settings.filterAndSortInstalledApps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitTunnelVpnRulesTest {
    private val selfPkg = "com.easytier.android.native"

    @Test
    fun `off mode disallows only self package and never calls addAllowed`() {
        val allowed = mutableListOf<String>()
        val disallowed = mutableListOf<String>()

        EasyTierVpnService.applySplitTunnelRules(
            mode = SplitTunnelMode.Off,
            apps = listOf("com.bank.app", "com.media.app"),
            selfPackageName = selfPkg,
            addAllowed = { allowed.add(it) },
            addDisallowed = { disallowed.add(it) },
        )

        assertTrue(allowed.isEmpty())
        assertEquals(listOf(selfPkg), disallowed)
    }

    @Test
    fun `exclude mode disallows self and selected apps and ignores uninstalled packages`() {
        val allowed = mutableListOf<String>()
        val disallowed = mutableListOf<String>()
        val notFound = mutableListOf<String>()

        EasyTierVpnService.applySplitTunnelRules(
            mode = SplitTunnelMode.Exclude,
            apps = listOf("com.bank.app", "com.removed.app", selfPkg, "com.stream.app"),
            selfPackageName = selfPkg,
            addAllowed = { allowed.add(it) },
            addDisallowed = { pkg ->
                if (pkg == "com.removed.app") {
                    throw PackageManager.NameNotFoundException(pkg)
                }
                disallowed.add(pkg)
            },
            onPackageNotFound = { pkg, _ -> notFound.add(pkg) },
        )

        assertTrue(allowed.isEmpty())
        assertEquals(listOf(selfPkg, "com.bank.app", "com.stream.app"), disallowed)
        assertEquals(listOf("com.removed.app"), notFound)
    }

    @Test
    fun `include mode allows only selected non-self apps and never calls addDisallowed`() {
        val allowed = mutableListOf<String>()
        val disallowed = mutableListOf<String>()
        val notFound = mutableListOf<String>()

        EasyTierVpnService.applySplitTunnelRules(
            mode = SplitTunnelMode.Include,
            apps = listOf("com.rdp.client", selfPkg, "com.removed.app", "org.mozilla.firefox"),
            selfPackageName = selfPkg,
            addAllowed = { pkg ->
                if (pkg == "com.removed.app") {
                    throw PackageManager.NameNotFoundException(pkg)
                }
                allowed.add(pkg)
            },
            addDisallowed = { disallowed.add(it) },
            onPackageNotFound = { pkg, _ -> notFound.add(pkg) },
        )

        assertEquals(listOf("com.rdp.client", "org.mozilla.firefox"), allowed)
        assertTrue("Include mode must not call addDisallowed when apps applied", disallowed.isEmpty())
        assertEquals(listOf("com.removed.app"), notFound)
    }

    @Test
    fun `include mode with empty or all-uninstalled packages falls back to disallowing self`() {
        val allowed = mutableListOf<String>()
        val disallowed = mutableListOf<String>()
        val notFound = mutableListOf<String>()

        EasyTierVpnService.applySplitTunnelRules(
            mode = SplitTunnelMode.Include,
            apps = listOf("com.removed.one", selfPkg),
            selfPackageName = selfPkg,
            addAllowed = { pkg ->
                throw PackageManager.NameNotFoundException(pkg)
            },
            addDisallowed = { disallowed.add(it) },
            onPackageNotFound = { pkg, _ -> notFound.add(pkg) },
        )

        assertTrue(allowed.isEmpty())
        assertEquals(listOf(selfPkg), disallowed)
        assertEquals(listOf("com.removed.one"), notFound)
    }

    @Test
    fun `filterAndSortInstalledApps filters by label or package, hides system apps unless selected, and sorts selected first`() {
        val apps =
            listOf(
                InstalledAppItem("com.zebra.chat", "Zebra Chat", isSystemApp = false),
                InstalledAppItem("com.alpha.bank", "Alpha Bank", isSystemApp = false),
                InstalledAppItem("com.android.settings", "Settings", isSystemApp = true),
                InstalledAppItem("com.android.systemui", "System UI", isSystemApp = true),
            )

        // Default: hide system apps except already-selected system app; selected apps sorted first
        val defaultList =
            filterAndSortInstalledApps(
                apps = apps,
                query = "",
                showSystemApps = false,
                selectedPackages = setOf("com.zebra.chat", "com.android.settings"),
            )
        assertEquals(
            listOf("com.android.settings", "com.zebra.chat", "com.alpha.bank"),
            defaultList.map { it.packageName },
        )

        // Show system apps reveals System UI
        val withSystem =
            filterAndSortInstalledApps(
                apps = apps,
                query = "",
                showSystemApps = true,
                selectedPackages = emptySet(),
            )
        assertEquals(4, withSystem.size)

        // Search by package name substring
        val byPkg =
            filterAndSortInstalledApps(
                apps = apps,
                query = "bank",
                showSystemApps = false,
                selectedPackages = emptySet(),
            )
        assertEquals(listOf("com.alpha.bank"), byPkg.map { it.packageName })
    }

    @Test
    fun `filterAndSortInstalledApps presorted matches unsorted output across queries, toggles, and selections`() {
        val unsorted =
            listOf(
                InstalledAppItem("com.zebra.chat", "Zebra Chat", isSystemApp = false),
                InstalledAppItem("com.alpha.bank", "Alpha Bank", isSystemApp = false),
                InstalledAppItem("com.alpha.alt", "alpha bank", isSystemApp = false),
                InstalledAppItem("com.android.settings", "Settings", isSystemApp = true),
                InstalledAppItem("com.android.systemui", "System UI", isSystemApp = true),
                InstalledAppItem("org.mozilla.firefox", "Firefox", isSystemApp = false),
                InstalledAppItem("com.sys.dialer", "Dialer", isSystemApp = true),
            )
        val presorted =
            unsorted.sortedWith(
                compareBy<InstalledAppItem> { it.labelLower }.thenBy { it.packageName },
            )

        val queries = listOf("", "   ", "alpha", "  BANK ", "com.android", "FIRE", "no-match")
        val selectionSets =
            listOf(
                emptySet(),
                setOf("com.zebra.chat", "com.android.settings"),
                setOf("com.alpha.alt", "com.sys.dialer"),
                unsorted.map { it.packageName }.toSet(),
            )

        for (query in queries) {
            for (showSystemApps in listOf(false, true)) {
                for (selected in selectionSets) {
                    val expected =
                        filterAndSortInstalledApps(
                            apps = unsorted,
                            query = query,
                            showSystemApps = showSystemApps,
                            selectedPackages = selected,
                            presorted = false,
                        )
                    val actual =
                        filterAndSortInstalledApps(
                            apps = presorted,
                            query = query,
                            showSystemApps = showSystemApps,
                            selectedPackages = selected,
                            presorted = true,
                        )
                    assertEquals(
                        "Mismatch for query='$query', showSystemApps=$showSystemApps, selected=$selected",
                        expected,
                        actual,
                    )
                }
            }
        }
    }

    @Test
    fun `filterAndSortInstalledApps presorted matches unsorted over 500 synthetic apps`() {
        val unsorted =
            List(500) { i ->
                val idx = (i * 97 + 13) % 500
                InstalledAppItem(
                    packageName = "com.example.pkg$idx.app",
                    label = "App ${(idx % 26 + 'A'.code).toChar()}$idx",
                    isSystemApp = idx % 4 == 0,
                )
            }
        val presorted =
            unsorted.sortedWith(
                compareBy<InstalledAppItem> { it.labelLower }.thenBy { it.packageName },
            )
        val selected =
            unsorted
                .asSequence()
                .filterIndexed { i, _ -> i % 10 == 0 }
                .map { it.packageName }
                .toSet()

        for (query in listOf("", "app c", "pkg4", "nomatch")) {
            for (showSystemApps in listOf(false, true)) {
                val expected =
                    filterAndSortInstalledApps(
                        apps = unsorted,
                        query = query,
                        showSystemApps = showSystemApps,
                        selectedPackages = selected,
                        presorted = false,
                    )
                val actual =
                    filterAndSortInstalledApps(
                        apps = presorted,
                        query = query,
                        showSystemApps = showSystemApps,
                        selectedPackages = selected,
                        presorted = true,
                    )
                assertEquals(expected, actual)
            }
        }
    }
}
