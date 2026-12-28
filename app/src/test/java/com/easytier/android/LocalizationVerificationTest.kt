package com.easytier.android

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.ui.screens.settings.AppSettingId
import com.easytier.android.ui.screens.settings.buildAppSettingHaystacks
import com.easytier.android.ui.screens.settings.filterAppSettings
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
        assertEquals("12 lines · 1.2 KB", en.getString(R.string.toml_export_meta, 12, "1.2 KB"))
        assertEquals("12 行 · 1.2 KB", zh.getString(R.string.toml_export_meta, 12, "1.2 KB"))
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
            return errors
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
