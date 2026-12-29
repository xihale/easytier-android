package com.easytier.android

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.ui.screens.settings.AppSettingId
import com.easytier.android.ui.screens.settings.buildAppSettingHaystacks
import com.easytier.android.ui.screens.settings.filterAppSettings
import com.easytier.android.ui.screens.settings.formatDnsSummary
import com.easytier.android.ui.screens.settings.formatHostsBatchSkippedMessage
import com.easytier.android.ui.screens.settings.shouldShowQuickSettingsTilePrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Automated localization verification:
 * 1. Key parity & format specifier parity between values/strings.xml and values-en/strings.xml.
 * 2. Zero hardcoded CJK string literals in @Composable UI Kotlin files (comments & Log.* allowed).
 * 3. Negative tests confirming the audit catches missing English keys and hardcoded CJK literals.
 * 4. Runtime bilingual resource checks & localized settings search checks in English and Chinese.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalizationVerificationTest {
    private fun appDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return when {
            File(cwd, "src/main/res/values/strings.xml").isFile -> cwd
            File(cwd, "app/src/main/res/values/strings.xml").isFile -> File(cwd, "app")
            else -> error("Cannot locate app module directory from ${cwd.absolutePath}")
        }
    }

    private fun localizedContext(locale: Locale): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val config =
            Configuration(base.resources.configuration).apply {
                setLocale(locale)
            }
        return base.createConfigurationContext(config)
    }

    @Test
    fun `strings xml key parity and format placeholders match between default and English`() {
        val root = appDir()
        val zhXml = File(root, "src/main/res/values/strings.xml")
        val enXml = File(root, "src/main/res/values-en/strings.xml")
        val errors = verifyStringXmlParity(zhXml.readText(), enXml.readText())
        assertTrue("Expected zero XML parity errors, got:\n${errors.joinToString("\n")}", errors.isEmpty())
    }

    @Test
    fun `compose UI files contain zero hardcoded Chinese string literals`() {
        val uiDir = File(appDir(), "src/main/java/com/easytier/android/ui")
        val findings = mutableListOf<String>()
        uiDir
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val content = file.readText()
                if (!content.contains("@Composable")) return@forEach
                for ((line, literal) in findHardcodedCjkLiterals(content)) {
                    findings += "${file.relativeTo(uiDir).path}:$line -> $literal"
                }
            }
        assertTrue(
            "Found hardcoded CJK UI literals in Compose files:\n${findings.joinToString("\n")}",
            findings.isEmpty(),
        )
    }

    @Test
    fun `parity audit fails when an English key is missing or format placeholder differs`() {
        val zhXml =
            """
            <resources>
                <string name="greeting">你好 %1${'$'}s</string>
                <string name="only_zh">仅中文</string>
            </resources>
            """.trimIndent()
        val enXml =
            """
            <resources>
                <string name="greeting">Hello %1${'$'}d</string>
            </resources>
            """.trimIndent()

        val errors = verifyStringXmlParity(zhXml, enXml)
        assertTrue(
            "Expected missing key error, got: $errors",
            errors.any { "only_zh" in it },
        )
        assertTrue(
            "Expected format specifier mismatch error, got: $errors",
            errors.any { "greeting" in it },
        )
    }

    @Test
    fun `parity audit fails on missing plurals key, missing English quantity, or plurals format drift`() {
        val zhXml =
            """
            <resources>
                <plurals name="only_zh_plurals">
                    <item quantity="other">%1${'$'}d 项</item>
                </plurals>
                <plurals name="missing_one">
                    <item quantity="other">%1${'$'}d 个网络</item>
                </plurals>
                <plurals name="bad_spec">
                    <item quantity="other">%1${'$'}d 个节点</item>
                </plurals>
            </resources>
            """.trimIndent()
        val enXml =
            """
            <resources>
                <plurals name="missing_one">
                    <item quantity="other">%1${'$'}d networks</item>
                </plurals>
                <plurals name="bad_spec">
                    <item quantity="one">%1${'$'}s node</item>
                    <item quantity="other">%1${'$'}d nodes</item>
                </plurals>
            </resources>
            """.trimIndent()

        val errors = verifyStringXmlParity(zhXml, enXml)
        assertTrue("Expected missing plurals key error, got: $errors", errors.any { "only_zh_plurals" in it })
        assertTrue("Expected missing English 'one' quantity error, got: $errors", errors.any { "missing_one" in it && "one" in it })
        assertTrue("Expected plurals format specifier mismatch error, got: $errors", errors.any { "bad_spec" in it })
    }

    @Test
    fun `hardcoded literal audit flags CJK UI text while ignoring comments and debug logs`() {
        val sampleCompose =
            """
            package sample
            import android.util.Log
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            // 中文行注释应忽略
            /* 中文块注释应忽略 /* 嵌套注释 */ */
            @Composable
            fun Demo() {
                Log.d("Tag", "调试日志不应报错")
                android.util.Log.w("Tag", "警告日志也不应报错")
                Text("未翻译按钮")
            }
            """.trimIndent()

        val findings = findHardcodedCjkLiterals(sampleCompose)
        assertEquals(1, findings.size)
        assertEquals("\"未翻译按钮\"", findings.single().second)
    }

    @Test
    fun `extracted resources render localized English and Chinese text`() {
        val en = localizedContext(Locale.ENGLISH)
        val zh = localizedContext(Locale.SIMPLIFIED_CHINESE)

        assertEquals("Relay (2)", en.getString(R.string.status_cost_relay, 2))
        assertEquals("中转(2)", zh.getString(R.string.status_cost_relay, 2))

        assertEquals("Hops", en.getString(R.string.status_hops))
        assertEquals("跳数", zh.getString(R.string.status_hops))
        assertEquals("Connection details", en.getString(R.string.status_section_connection))
        assertEquals("连接详情", zh.getString(R.string.status_section_connection))
        assertEquals("Node info", en.getString(R.string.status_section_node_info))
        assertEquals("节点信息", zh.getString(R.string.status_section_node_info))
        assertEquals("Network", en.getString(R.string.status_network))
        assertEquals("所属网络", zh.getString(R.string.status_network))

        assertEquals("Import & export", en.getString(R.string.toml_io_title))
        assertEquals("导入与导出", zh.getString(R.string.toml_io_title))
        assertEquals("Export", en.getString(R.string.common_export))
        assertEquals("导出", zh.getString(R.string.common_export))
        assertEquals("Clipboard is empty", en.getString(R.string.toml_clipboard_empty))
        assertEquals("剪贴板为空", zh.getString(R.string.toml_clipboard_empty))
        assertEquals("12 lines · 1.2 KB", en.resources.getQuantityString(R.plurals.toml_export_meta, 12, 12, "1.2 KB"))
        assertEquals("12 行 · 1.2 KB", zh.resources.getQuantityString(R.plurals.toml_export_meta, 12, 12, "1.2 KB"))
        assertEquals("Detected network: office", en.getString(R.string.toml_detected_network, "office"))
        assertEquals("已识别网络：office", zh.getString(R.string.toml_detected_network, "office"))

        val enPlaceholder = en.getString(R.string.toml_import_placeholder)
        val zhPlaceholder = zh.getString(R.string.toml_import_placeholder)
        assertTrue(enPlaceholder.startsWith("# Paste TOML config here\n"))
        assertTrue(enPlaceholder.contains("network_name = \"office-mesh\""))
        assertTrue(zhPlaceholder.startsWith("# 在此粘贴 TOML 配置\n"))
        assertTrue(zhPlaceholder.contains("network_name = \"office-mesh\""))

        assertEquals("Add server", en.getString(R.string.dns_add_server))
        assertEquals("添加服务器", zh.getString(R.string.dns_add_server))
        assertEquals("Reset to defaults", en.getString(R.string.dns_reset_default))
        assertEquals("恢复默认", zh.getString(R.string.dns_reset_default))
        assertEquals("Drag to reorder", en.getString(R.string.dns_drag_reorder_cd))
        assertEquals("拖动调整顺序", zh.getString(R.string.dns_drag_reorder_cd))

        assertEquals("Sleep policy", en.getString(R.string.sleep_section_policy))
        assertEquals("休眠策略", zh.getString(R.string.sleep_section_policy))
        assertEquals("Exemptions", en.getString(R.string.sleep_section_exemptions))
        assertEquals("豁免条件", zh.getString(R.string.sleep_section_exemptions))
        assertFalse(en.getString(R.string.sleep_description).any { it.code in 0x4E00..0x9FFF })
    }

    @Test
    fun `pluralized helpers and resources render natural singular and plural forms in English and Chinese`() {
        val enRes = localizedContext(Locale.ENGLISH).resources
        val zhRes = localizedContext(Locale.SIMPLIFIED_CHINESE).resources

        // Home hero summaries & bulk delete
        assertEquals("Running · 0/1 network", enRes.getQuantityString(R.plurals.networks_hero_running, 1, 0, 1))
        assertEquals("Running · 1/1 network", enRes.getQuantityString(R.plurals.networks_hero_running, 1, 1, 1))
        assertEquals("Running · 1/2 networks", enRes.getQuantityString(R.plurals.networks_hero_running, 2, 1, 2))
        assertEquals("运行中 · 1/1 个网络", zhRes.getQuantityString(R.plurals.networks_hero_running, 1, 1, 1))

        assertEquals("0 nodes", enRes.getQuantityString(R.plurals.networks_hero_nodes, 0, 0))
        assertEquals("1 node", enRes.getQuantityString(R.plurals.networks_hero_nodes, 1, 1))
        assertEquals("2 nodes", enRes.getQuantityString(R.plurals.networks_hero_nodes, 2, 2))
        assertEquals("1 个节点", zhRes.getQuantityString(R.plurals.networks_hero_nodes, 1, 1))

        assertEquals("1 network running", enRes.getQuantityString(R.plurals.networks_hero_multi_running, 1, 1))
        assertEquals("2 networks running", enRes.getQuantityString(R.plurals.networks_hero_multi_running, 2, 2))

        assertEquals("Delete 1 selected network?", enRes.getQuantityString(R.plurals.networks_delete_bulk_message, 1, 1))
        assertEquals("Delete 2 selected networks?", enRes.getQuantityString(R.plurals.networks_delete_bulk_message, 2, 2))
        assertEquals(
            "Delete 2 selected networks? This will immediately stop 1 active VPN connection.",
            enRes.getString(
                R.string.networks_delete_bulk_active_message,
                enRes.getQuantityString(R.plurals.networks_delete_bulk_message, 2, 2),
                enRes.getQuantityString(R.plurals.networks_delete_bulk_active_warning, 1, 1),
            ),
        )
        assertEquals(
            "确定删除选中的 2 个网络吗？其中 1 个处于活跃状态，删除将立即断开对应的 VPN 连接。",
            zhRes.getString(
                R.string.networks_delete_bulk_active_message,
                zhRes.getQuantityString(R.plurals.networks_delete_bulk_message, 2, 2),
                zhRes.getQuantityString(R.plurals.networks_delete_bulk_active_warning, 1, 1),
            ),
        )

        // Widget & Quick Settings tile
        assertEquals("Running · 1/1 network", enRes.getQuantityString(R.plurals.widget_summary_networks, 1, "Running", 1, 1))
        assertEquals("Running · 1/2 networks", enRes.getQuantityString(R.plurals.widget_summary_networks, 2, "Running", 1, 2))
        assertEquals("运行中 · 1/1 网络", zhRes.getQuantityString(R.plurals.widget_summary_networks, 1, "运行中", 1, 1))
        assertEquals("1 network", enRes.getQuantityString(R.plurals.tile_label_multi_networks, 1, 1))
        assertEquals("2 networks", enRes.getQuantityString(R.plurals.tile_label_multi_networks, 2, 2))

        // Split Tunnel & DNS summaries
        assertEquals("Exclude · 0 apps", enRes.getQuantityString(R.plurals.settings_split_tunnel_summary_exclude, 0, 0))
        assertEquals("Exclude · 1 app", enRes.getQuantityString(R.plurals.settings_split_tunnel_summary_exclude, 1, 1))
        assertEquals("Exclude · 2 apps", enRes.getQuantityString(R.plurals.settings_split_tunnel_summary_exclude, 2, 2))
        assertEquals("1 app", enRes.getQuantityString(R.plurals.split_tunnel_apps_count, 1, 1))
        assertEquals("2 apps", enRes.getQuantityString(R.plurals.split_tunnel_apps_count, 2, 2))

        assertEquals(
            "Core built-in defaults (plain UDP)",
            formatDnsSummary(enRes, emptyList(), customHostsCount = 0),
        )
        assertEquals(
            "Core built-in defaults (plain UDP) · 1 host",
            formatDnsSummary(enRes, emptyList(), customHostsCount = 1),
        )
        assertEquals(
            "2 upstream servers configured · 2 hosts",
            formatDnsSummary(enRes, listOf("udp://1.1.1.1:53", "udp://8.8.8.8:53"), customHostsCount = 2),
        )
        assertEquals(
            "已配置 2 个上游服务器 · 1 条 Hosts",
            formatDnsSummary(zhRes, listOf("udp://1.1.1.1:53", "udp://8.8.8.8:53"), customHostsCount = 1),
        )

        assertEquals(
            "Active on 1 of 1 enabled network. DNS upstream and custom hosts reload automatically.",
            enRes.getQuantityString(R.plurals.dns_magic_status_active_body, 1, 1, 1),
        )
        assertEquals(
            "Active on 1 of 2 enabled networks. DNS upstream and custom hosts reload automatically.",
            enRes.getQuantityString(R.plurals.dns_magic_status_active_body, 2, 1, 2),
        )

        // Hosts batch skip formatting
        assertEquals(
            "Saved; skipped 1 comment line",
            formatHostsBatchSkippedMessage(enRes, skippedCommentCount = 1, skippedDuplicateCount = 0),
        )
        assertEquals(
            "Saved; skipped 2 comment lines",
            formatHostsBatchSkippedMessage(enRes, skippedCommentCount = 2, skippedDuplicateCount = 0),
        )
        assertEquals(
            "Saved; skipped 1 duplicate entry",
            formatHostsBatchSkippedMessage(enRes, skippedCommentCount = 0, skippedDuplicateCount = 1),
        )
        assertEquals(
            "Saved; skipped 2 duplicate entries",
            formatHostsBatchSkippedMessage(enRes, skippedCommentCount = 0, skippedDuplicateCount = 2),
        )
        assertEquals(
            "Saved; skipped 1 comment line and 1 duplicate entry",
            formatHostsBatchSkippedMessage(enRes, skippedCommentCount = 1, skippedDuplicateCount = 1),
        )
        assertEquals(
            "Saved; skipped 1 comment line and 2 duplicate entries",
            formatHostsBatchSkippedMessage(enRes, skippedCommentCount = 1, skippedDuplicateCount = 2),
        )
        assertEquals(
            "已保存，跳过 1 行纯注释与 2 条重复条目",
            formatHostsBatchSkippedMessage(zhRes, skippedCommentCount = 1, skippedDuplicateCount = 2),
        )

        // TOML & batch import formatting
        assertEquals("1 line · 42 B", enRes.getQuantityString(R.plurals.toml_export_meta, 1, 1, "42 B"))
        assertEquals("1 network · 1.0 KB", enRes.getQuantityString(R.plurals.toml_zip_export_meta, 1, 1, "1.0 KB"))
        assertEquals("Import 0 networks", enRes.getQuantityString(R.plurals.toml_zip_import_action, 0, 0))
        assertEquals("Import 1 network", enRes.getQuantityString(R.plurals.toml_zip_import_action, 1, 1))
        assertEquals("Import 2 networks", enRes.getQuantityString(R.plurals.toml_zip_import_action, 2, 2))
        assertEquals(
            "Imported 1 new network and replaced 1 existing network",
            formatBatchImportResultMessage(enRes, createdCount = 1, replacedCount = 1, totalSavedCount = 2, skippedCount = 0),
        )
        assertEquals(
            "Imported 1 new network and replaced 2 existing networks",
            formatBatchImportResultMessage(enRes, createdCount = 1, replacedCount = 2, totalSavedCount = 3, skippedCount = 0),
        )
        assertEquals(
            "已导入 1 个新网络，替换 2 个现有网络",
            formatBatchImportResultMessage(zhRes, createdCount = 1, replacedCount = 2, totalSavedCount = 3, skippedCount = 0),
        )
        assertEquals(
            "Replaced 1 existing network",
            formatBatchImportResultMessage(enRes, createdCount = 0, replacedCount = 1, totalSavedCount = 1, skippedCount = 0),
        )
        assertEquals(
            "Imported 1 network",
            formatBatchImportResultMessage(enRes, createdCount = 1, replacedCount = 0, totalSavedCount = 1, skippedCount = 0),
        )
        assertEquals(
            "Imported 1 network (2 skipped)",
            formatBatchImportResultMessage(enRes, createdCount = 1, replacedCount = 0, totalSavedCount = 1, skippedCount = 2),
        )

        // Diagnostic logs
        assertEquals("Copied 1 log entry", enRes.getQuantityString(R.plurals.logs_copied, 1, 1))
        assertEquals("Copied 2 log entries", enRes.getQuantityString(R.plurals.logs_copied, 2, 2))
        assertEquals(
            "This will permanently remove 1 buffered log entry.",
            enRes.getQuantityString(R.plurals.logs_clear_confirm_message, 1, 1),
        )
        assertEquals(
            "This will permanently remove all 2 buffered log entries.",
            enRes.getQuantityString(R.plurals.logs_clear_confirm_message, 2, 2),
        )
    }

    @Test
    fun `settings search matches entries using localized English and Chinese keyword resources`() {
        val en = localizedContext(Locale.ENGLISH)
        val zh = localizedContext(Locale.SIMPLIFIED_CHINESE)

        val enHaystacks = buildAppSettingHaystacks(en.resources)
        val zhHaystacks = buildAppSettingHaystacks(zh.resources)

        assertTrue(
            filterAppSettings("backup", enableSocks5 = true, staticHaystacks = enHaystacks)
                .any { it.id == AppSettingId.TomlIo },
        )
        assertTrue(
            filterAppSettings("upstream", enableSocks5 = true, staticHaystacks = enHaystacks)
                .any { it.id == AppSettingId.DnsUpstream },
        )
        assertTrue(
            filterAppSettings("恢复", enableSocks5 = true, staticHaystacks = zhHaystacks)
                .any { it.id == AppSettingId.TomlIo },
        )
        assertTrue(
            filterAppSettings("休眠", enableSocks5 = true, staticHaystacks = zhHaystacks)
                .any { it.id == AppSettingId.Sleep },
        )
        assertTrue(
            filterAppSettings("app lock", enableSocks5 = true, staticHaystacks = enHaystacks)
                .any { it.id == AppSettingId.Security },
        )
        assertTrue(
            filterAppSettings("screenshot", enableSocks5 = true, staticHaystacks = enHaystacks)
                .any { it.id == AppSettingId.Security },
        )
        assertTrue(
            filterAppSettings("应用锁", enableSocks5 = true, staticHaystacks = zhHaystacks)
                .any { it.id == AppSettingId.Security },
        )
        assertTrue(
            filterAppSettings("防截屏", enableSocks5 = true, staticHaystacks = zhHaystacks)
                .any { it.id == AppSettingId.Security },
        )
        assertTrue(
            filterAppSettings("notification", enableSocks5 = true, staticHaystacks = enHaystacks)
                .any { it.id == AppSettingId.Permissions },
        )
        assertTrue(
            filterAppSettings("通知", enableSocks5 = true, staticHaystacks = zhHaystacks)
                .any { it.id == AppSettingId.Permissions },
        )
        assertTrue(
            filterAppSettings("电池", enableSocks5 = true, staticHaystacks = zhHaystacks)
                .any { it.id == AppSettingId.Permissions },
        )
        assertTrue(
            filterAppSettings("always on", enableSocks5 = true, staticHaystacks = enHaystacks)
                .any { it.id == AppSettingId.AlwaysOnVpn },
        )
        assertTrue(
            filterAppSettings("kill switch", enableSocks5 = true, staticHaystacks = enHaystacks)
                .any { it.id == AppSettingId.AlwaysOnVpn },
        )
        assertTrue(
            filterAppSettings("vpn", enableSocks5 = true, staticHaystacks = enHaystacks)
                .any { it.id == AppSettingId.AlwaysOnVpn },
        )
        assertTrue(
            filterAppSettings("始终开启", enableSocks5 = true, staticHaystacks = zhHaystacks)
                .any { it.id == AppSettingId.AlwaysOnVpn },
        )
        assertTrue(
            filterAppSettings("断网保护", enableSocks5 = true, staticHaystacks = zhHaystacks)
                .any { it.id == AppSettingId.AlwaysOnVpn },
        )
        assertTrue(
            filterAppSettings(
                "tile",
                enableSocks5 = true,
                staticHaystacks = enHaystacks,
                showQuickSettingsTile = true,
            ).any { it.id == AppSettingId.QuickSettingsTile },
        )
        assertTrue(
            filterAppSettings(
                "磁贴",
                enableSocks5 = true,
                staticHaystacks = zhHaystacks,
                showQuickSettingsTile = true,
            ).any { it.id == AppSettingId.QuickSettingsTile },
        )
        assertFalse(
            filterAppSettings(
                "tile",
                enableSocks5 = true,
                staticHaystacks = enHaystacks,
                showQuickSettingsTile = false,
            ).any { it.id == AppSettingId.QuickSettingsTile },
        )
        assertFalse(
            filterAppSettings(
                "",
                enableSocks5 = true,
                staticHaystacks = enHaystacks,
                showQuickSettingsTile = false,
            ).any { it.id == AppSettingId.QuickSettingsTile },
        )
        assertFalse(
            shouldShowQuickSettingsTilePrompt(
                sdkInt = Build.VERSION_CODES.S_V2,
                quickTileAdded = false,
            ),
        )
        assertTrue(
            shouldShowQuickSettingsTilePrompt(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                quickTileAdded = false,
            ),
        )
        assertFalse(
            shouldShowQuickSettingsTilePrompt(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                quickTileAdded = true,
            ),
        )
        // English haystacks should not contain hardcoded Chinese keywords
        assertTrue(
            enHaystacks.values.none { text -> text.any { it.code in 0x4E00..0x9FFF } },
        )
    }

    companion object {
        private val FORMAT_SPEC_REGEX = Regex("""%\d+\$[a-zA-Z]""")
        private val DEBUG_LOG_LINE_REGEX = Regex("""^\s*(?:android\.util\.)?Log\.[vdiwe]|^\s*(?:android\.util\.)?Log\.wtf\b""")

        fun verifyStringXmlParity(
            zhXmlContent: String,
            enXmlContent: String,
        ): List<String> {
            val errors = mutableListOf<String>()
            val zhMap = parseXmlStrings(zhXmlContent, "values/strings.xml", errors)
            val enMap = parseXmlStrings(enXmlContent, "values-en/strings.xml", errors)

            val missingInEn = (zhMap.keys - enMap.keys).sorted()
            val missingInZh = (enMap.keys - zhMap.keys).sorted()
            if (missingInEn.isNotEmpty()) {
                errors += "Missing in values-en/strings.xml: ${missingInEn.joinToString(", ")}"
            }
            if (missingInZh.isNotEmpty()) {
                errors += "Missing in values/strings.xml: ${missingInZh.joinToString(", ")}"
            }
            for (key in (zhMap.keys intersect enMap.keys).sorted()) {
                val zhSpecs =
                    FORMAT_SPEC_REGEX
                        .findAll(zhMap.getValue(key))
                        .map { it.value }
                        .sorted()
                        .toList()
                val enSpecs =
                    FORMAT_SPEC_REGEX
                        .findAll(enMap.getValue(key))
                        .map { it.value }
                        .sorted()
                        .toList()
                if (zhSpecs != enSpecs) {
                    errors += "Format specifier mismatch for '$key': values=$zhSpecs vs values-en=$enSpecs"
                }
            }

            val zhPlurals = parseXmlPlurals(zhXmlContent, "values/strings.xml", errors)
            val enPlurals = parseXmlPlurals(enXmlContent, "values-en/strings.xml", errors)
            val missingPluralsInEn = (zhPlurals.keys - enPlurals.keys).sorted()
            val missingPluralsInZh = (enPlurals.keys - zhPlurals.keys).sorted()
            if (missingPluralsInEn.isNotEmpty()) {
                errors += "Plurals missing in values-en/strings.xml: ${missingPluralsInEn.joinToString(", ")}"
            }
            if (missingPluralsInZh.isNotEmpty()) {
                errors += "Plurals missing in values/strings.xml: ${missingPluralsInZh.joinToString(", ")}"
            }
            for ((name, items) in zhPlurals) {
                if (!items.containsKey("other")) {
                    errors += "Default <plurals name='$name'> in values/strings.xml missing 'other' quantity"
                }
            }
            for ((name, items) in enPlurals) {
                val missingQuantities = listOf("one", "other").filterNot(items::containsKey)
                if (missingQuantities.isNotEmpty()) {
                    errors += "English <plurals name='$name'> missing required quantity ${missingQuantities.joinToString(", ")}"
                }
            }
            for (name in (zhPlurals.keys intersect enPlurals.keys).sorted()) {
                val zhItems = zhPlurals.getValue(name)
                val enItems = enPlurals.getValue(name)
                val refText = zhItems["other"] ?: zhItems.values.firstOrNull() ?: continue
                val refSpecs =
                    FORMAT_SPEC_REGEX
                        .findAll(refText)
                        .map { it.value }
                        .sorted()
                        .toList()
                for ((quantity, text) in enItems) {
                    val specs =
                        FORMAT_SPEC_REGEX
                            .findAll(text)
                            .map { it.value }
                            .sorted()
                            .toList()
                    if (specs != refSpecs) {
                        errors += "Format specifier mismatch for plurals '$name' ($quantity): values=$refSpecs vs values-en=$specs"
                    }
                }
            }
            return errors
        }

        private fun parseXmlPlurals(
            xmlContent: String,
            label: String,
            errors: MutableList<String>,
        ): Map<String, Map<String, String>> {
            val doc =
                DocumentBuilderFactory
                    .newInstance()
                    .newDocumentBuilder()
                    .parse(xmlContent.byteInputStream(Charsets.UTF_8))
            val result = linkedMapOf<String, Map<String, String>>()
            val children = doc.documentElement.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i)
                if (node.nodeType != Node.ELEMENT_NODE) continue
                val elem = node as Element
                if (elem.tagName != "plurals") continue
                if (elem.getAttribute("translatable") == "false") continue
                val name = elem.getAttribute("name")
                if (name.isBlank()) continue
                if (result.containsKey(name)) {
                    errors += "Duplicate plurals key '$name' in $label"
                }
                val items = linkedMapOf<String, String>()
                val itemNodes = elem.childNodes
                for (j in 0 until itemNodes.length) {
                    val itemNode = itemNodes.item(j)
                    if (itemNode.nodeType != Node.ELEMENT_NODE) continue
                    val itemElem = itemNode as Element
                    if (itemElem.tagName != "item") continue
                    val quantity = itemElem.getAttribute("quantity")
                    if (quantity.isBlank()) {
                        errors += "Plurals '$name' in $label has <item> without quantity"
                        continue
                    }
                    items[quantity] = itemElem.textContent.orEmpty()
                }
                result[name] = items
            }
            return result
        }

        private fun parseXmlStrings(
            xmlContent: String,
            label: String,
            errors: MutableList<String>,
        ): Map<String, String> {
            val doc =
                DocumentBuilderFactory
                    .newInstance()
                    .newDocumentBuilder()
                    .parse(xmlContent.byteInputStream(Charsets.UTF_8))
            val result = linkedMapOf<String, String>()
            val children = doc.documentElement.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i)
                if (node.nodeType != Node.ELEMENT_NODE) continue
                val elem = node as Element
                if (elem.tagName != "string" && elem.tagName != "string-array") continue
                if (elem.getAttribute("translatable") == "false") continue
                val name = elem.getAttribute("name")
                if (name.isBlank()) continue
                val mapKey = "${elem.tagName}:$name"
                if (result.containsKey(mapKey)) {
                    errors += "Duplicate ${elem.tagName} key '$name' in $label"
                }
                result[mapKey] = elem.textContent.orEmpty()
            }
            return result
        }

        fun findHardcodedCjkLiterals(source: String): List<Pair<Int, String>> {
            val findings = mutableListOf<Pair<Int, String>>()
            val lines = source.lines()
            var i = 0
            var line = 1
            var blockCommentDepth = 0
            val n = source.length

            fun isCjk(ch: Char): Boolean {
                val code = ch.code
                return (code in 0x4E00..0x9FFF) || (code in 0x3400..0x4DBF)
            }

            while (i < n) {
                val c = source[i]
                if (c == '\n') {
                    line++
                    i++
                    continue
                }
                if (blockCommentDepth > 0) {
                    if (c == '/' && i + 1 < n && source[i + 1] == '*') {
                        blockCommentDepth++
                        i += 2
                    } else if (c == '*' && i + 1 < n && source[i + 1] == '/') {
                        blockCommentDepth--
                        i += 2
                    } else {
                        i++
                    }
                    continue
                }
                if (c == '/' && i + 1 < n && source[i + 1] == '/') {
                    while (i < n && source[i] != '\n') i++
                    continue
                }
                if (c == '/' && i + 1 < n && source[i + 1] == '*') {
                    blockCommentDepth = 1
                    i += 2
                    continue
                }
                if (c == '"') {
                    val startLine = line
                    val isRaw = i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"'
                    val sb = StringBuilder()
                    if (isRaw) {
                        i += 3
                        while (i < n) {
                            if (source[i] == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
                                i += 3
                                break
                            }
                            if (source[i] == '\n') line++
                            sb.append(source[i])
                            i++
                        }
                    } else {
                        i++
                        while (i < n && source[i] != '\n') {
                            val ch = source[i]
                            if (ch == '\\' && i + 1 < n) {
                                sb.append(ch).append(source[i + 1])
                                i += 2
                                continue
                            }
                            if (ch == '"') {
                                i++
                                break
                            }
                            sb.append(ch)
                            i++
                        }
                    }
                    val literal = sb.toString()
                    val lineText = lines.getOrNull(startLine - 1).orEmpty()
                    if (literal.any(::isCjk) && !DEBUG_LOG_LINE_REGEX.containsMatchIn(lineText)) {
                        findings += startLine to "\"$literal\""
                    }
                    continue
                }
                i++
            }
            return findings
        }
    }
}
