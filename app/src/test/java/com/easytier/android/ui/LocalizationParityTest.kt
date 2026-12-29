package com.easytier.android.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guards localization quality across Android string resources and Compose UI screens:
 * - Exact `<string>` key parity between default (`values/strings.xml`) and English (`values-en/strings.xml`)
 * - No CJK characters in English string resources
 * - Matching format specifiers between default and English resources
 * - No hardcoded CJK UI string literals in Compose files under `ui/`
 */
class LocalizationParityTest {
    private val cjkRegex = Regex("""[\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF]""")
    private val formatSpecifierRegex = Regex("""%(?:(\d+)\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z]""")

    private fun resolveAppModuleDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return when {
            File(cwd, "src/main/res/values/strings.xml").isFile -> cwd
            File(cwd, "app/src/main/res/values/strings.xml").isFile -> File(cwd, "app")
            else -> error("Could not locate app module directory from user.dir=${cwd.absolutePath}")
        }
    }

    private fun parseStringResources(xmlFile: File): Pair<LinkedHashMap<String, String>, List<String>> {
        val factory = DocumentBuilderFactory.newInstance()
        val document = factory.newDocumentBuilder().parse(xmlFile)
        val nodes = document.getElementsByTagName("string")
        val map = LinkedHashMap<String, String>()
        val duplicates = mutableListOf<String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            val name = element.getAttribute("name")
            if (name in map) {
                duplicates.add(name)
            }
            map[name] = element.textContent
        }
        return map to duplicates
    }

    private fun parsePluralsResources(xmlFile: File): Pair<LinkedHashMap<String, LinkedHashMap<String, String>>, List<String>> {
        val factory = DocumentBuilderFactory.newInstance()
        val document = factory.newDocumentBuilder().parse(xmlFile)
        val nodes = document.getElementsByTagName("plurals")
        val map = LinkedHashMap<String, LinkedHashMap<String, String>>()
        val duplicates = mutableListOf<String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            val name = element.getAttribute("name")
            if (name in map) {
                duplicates.add(name)
            }
            val items = LinkedHashMap<String, String>()
            val itemNodes = element.getElementsByTagName("item")
            for (j in 0 until itemNodes.length) {
                val item = itemNodes.item(j) as? Element ?: continue
                val quantity = item.getAttribute("quantity")
                if (quantity in items) {
                    duplicates.add("$name:$quantity")
                }
                items[quantity] = item.textContent
            }
            map[name] = items
        }
        return map to duplicates
    }

    @Test
    fun `default and English string resources have exact key parity`() {
        val moduleDir = resolveAppModuleDir()
        val defaultXml = File(moduleDir, "src/main/res/values/strings.xml")
        val englishXml = File(moduleDir, "src/main/res/values-en/strings.xml")

        val (defaultStrings, defaultDups) = parseStringResources(defaultXml)
        val (englishStrings, englishDups) = parseStringResources(englishXml)

        assertTrue("Duplicate keys in values/strings.xml: $defaultDups", defaultDups.isEmpty())
        assertTrue("Duplicate keys in values-en/strings.xml: $englishDups", englishDups.isEmpty())

        val missingInEnglish = defaultStrings.keys - englishStrings.keys
        val extraInEnglish = englishStrings.keys - defaultStrings.keys

        assertTrue(
            "Keys present in values/strings.xml but missing in values-en/strings.xml: $missingInEnglish",
            missingInEnglish.isEmpty(),
        )
        assertTrue(
            "Keys present in values-en/strings.xml but missing in values/strings.xml: $extraInEnglish",
            extraInEnglish.isEmpty(),
        )
    }

    @Test
    fun `English string resources contain no CJK characters`() {
        val moduleDir = resolveAppModuleDir()
        val englishXml = File(moduleDir, "src/main/res/values-en/strings.xml")
        val (englishStrings, _) = parseStringResources(englishXml)

        val violations =
            englishStrings.entries
                .filter { (_, value) -> cjkRegex.containsMatchIn(value) }
                .map { (key, value) -> "$key = \"$value\"" }

        assertTrue(
            "Found CJK characters in values-en/strings.xml:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `default and English string resources have matching format specifiers`() {
        val moduleDir = resolveAppModuleDir()
        val (defaultStrings, _) = parseStringResources(File(moduleDir, "src/main/res/values/strings.xml"))
        val (englishStrings, _) = parseStringResources(File(moduleDir, "src/main/res/values-en/strings.xml"))

        val mismatches = mutableListOf<String>()
        for ((key, defaultVal) in defaultStrings) {
            val englishVal = englishStrings[key] ?: continue
            val defaultSpecs = extractFormatSpecifiers(defaultVal)
            val englishSpecs = extractFormatSpecifiers(englishVal)
            if (defaultSpecs != englishSpecs) {
                mismatches.add("$key: default=$defaultSpecs vs en=$englishSpecs")
            }
        }

        assertTrue(
            "Format specifier mismatches between values/strings.xml and values-en/strings.xml:\n" +
                mismatches.joinToString("\n"),
            mismatches.isEmpty(),
        )
    }

    @Test
    fun `default and English plurals resources have key, quantity, CJK, and format specifier parity`() {
        val moduleDir = resolveAppModuleDir()
        val defaultXml = File(moduleDir, "src/main/res/values/strings.xml")
        val englishXml = File(moduleDir, "src/main/res/values-en/strings.xml")

        val (defaultPlurals, defaultDups) = parsePluralsResources(defaultXml)
        val (englishPlurals, englishDups) = parsePluralsResources(englishXml)

        assertTrue("Duplicate plurals in values/strings.xml: $defaultDups", defaultDups.isEmpty())
        assertTrue("Duplicate plurals in values-en/strings.xml: $englishDups", englishDups.isEmpty())
        assertTrue("Expected non-empty plurals resources", defaultPlurals.isNotEmpty())

        val missingInEnglish = defaultPlurals.keys - englishPlurals.keys
        val extraInEnglish = englishPlurals.keys - defaultPlurals.keys
        assertTrue("Plurals missing in values-en/strings.xml: $missingInEnglish", missingInEnglish.isEmpty())
        assertTrue("Extra plurals in values-en/strings.xml: $extraInEnglish", extraInEnglish.isEmpty())

        val violations = mutableListOf<String>()
        for ((name, defaultItems) in defaultPlurals) {
            if ("other" !in defaultItems) {
                violations.add("values/strings.xml plurals '$name' missing 'other' quantity")
            }
            val englishItems = englishPlurals[name] ?: continue
            if ("one" !in englishItems || "other" !in englishItems) {
                violations.add("values-en/strings.xml plurals '$name' must define 'one' and 'other' (found: ${englishItems.keys})")
            }
            val refSpecs = extractFormatSpecifiers(defaultItems["other"].orEmpty())
            for ((quantity, value) in englishItems) {
                if (cjkRegex.containsMatchIn(value)) {
                    violations.add("CJK character in values-en plurals '$name'[$quantity]: $value")
                }
                val itemSpecs = extractFormatSpecifiers(value)
                if (itemSpecs != refSpecs) {
                    violations.add("Format specifier mismatch in plurals '$name'[$quantity]: default=$refSpecs vs en=$itemSpecs")
                }
            }
        }
        assertTrue("Plurals parity violations:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun `UI source files contain no hardcoded CJK string literals`() {
        val moduleDir = resolveAppModuleDir()
        val uiRoot = File(moduleDir, "src/main/java/com/easytier/android/ui")
        assertTrue("UI source directory not found: ${uiRoot.absolutePath}", uiRoot.isDirectory)

        val violations = mutableListOf<String>()
        uiRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val relPath = file.relativeTo(moduleDir).path.replace('\\', '/')
                // Intentional bilingual search keyword table for editor settings
                if (relPath.endsWith("/EditorSettingRegistry.kt")) return@forEach

                val raw = file.readText(Charsets.UTF_8)
                val prepared =
                    if (relPath.endsWith("/SettingsScreen.kt")) {
                        blankOutAppSettingsMeta(raw)
                    } else {
                        raw
                    }
                val literals = extractStringLiterals(prepared)
                for ((line, literal) in literals) {
                    if (cjkRegex.containsMatchIn(literal)) {
                        violations.add("$relPath:$line: $literal")
                    }
                }
            }

        assertTrue(
            "Found hardcoded CJK string literals in UI source files:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `sleep copy reflects unlock wakeup and schedule validation strings exist in both locales`() {
        val moduleDir = resolveAppModuleDir()
        val (defaultStrings, _) = parseStringResources(File(moduleDir, "src/main/res/values/strings.xml"))
        val (englishStrings, _) = parseStringResources(File(moduleDir, "src/main/res/values-en/strings.xml"))

        val enSleepDesc = englishStrings["sleep_description"].orEmpty()
        val zhSleepDesc = defaultStrings["sleep_description"].orEmpty()
        assertTrue("English sleep_description should mention unlock: $enSleepDesc", enSleepDesc.contains("unlock", ignoreCase = true))
        assertTrue(
            "English sleep_description should not claim wakeup on traffic or screen on: $enSleepDesc",
            !enSleepDesc.contains("on traffic", ignoreCase = true) && !enSleepDesc.contains("screen on", ignoreCase = true),
        )
        assertTrue("Chinese sleep_description should mention 解锁: $zhSleepDesc", zhSleepDesc.contains("解锁"))
        assertTrue(
            "Chinese sleep_description should not claim wakeup on traffic or screen on: $zhSleepDesc",
            !zhSleepDesc.contains("有流量") && !zhSleepDesc.contains("唤醒屏幕"),
        )

        val enFgSleep = englishStrings["fg_state_sleeping"].orEmpty()
        val zhFgSleep = defaultStrings["fg_state_sleeping"].orEmpty()
        assertTrue("English fg_state_sleeping should mention unlock: $enFgSleep", enFgSleep.contains("unlock", ignoreCase = true))
        assertTrue(
            "English fg_state_sleeping should not mention screen on: $enFgSleep",
            !enFgSleep.contains("screen on", ignoreCase = true),
        )
        assertTrue("Chinese fg_state_sleeping should mention 解锁: $zhFgSleep", zhFgSleep.contains("解锁"))
        assertTrue("Chinese fg_state_sleeping should not mention 亮屏: $zhFgSleep", !zhFgSleep.contains("亮屏"))

        for (key in listOf("settings_sleep_schedule_same_time_error", "settings_sleep_schedule_invalid_notice")) {
            assertTrue("Missing or blank default string for $key", !defaultStrings[key].isNullOrBlank())
            assertTrue("Missing or blank English string for $key", !englishStrings[key].isNullOrBlank())
        }
    }

    private fun extractFormatSpecifiers(value: String): Set<String> {
        val withoutEscapedPercent = value.replace("%%", "")
        return formatSpecifierRegex
            .findAll(withoutEscapedPercent)
            .map { it.value }
            .toSet()
    }

    /**
     * Replaces the intentional bilingual search keyword table (`APP_SETTINGS_META`) in
     * `SettingsScreen.kt` with spaces/newlines of identical line count so line numbers are preserved.
     */
    private fun blankOutAppSettingsMeta(source: String): String {
        val marker = "private val APP_SETTINGS_META = listOf("
        val start = source.indexOf(marker)
        if (start < 0) return source

        var depth = 0
        var i = start + marker.length - 1 // points at '('
        var inString = false
        var escaped = false
        while (i < source.length) {
            val ch = source[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> {
                        inString = true
                    }

                    '(' -> {
                        depth++
                    }

                    ')' -> {
                        depth--
                        if (depth == 0) {
                            val end = i + 1
                            val blanked =
                                buildString(end - start) {
                                    for (k in start until end) {
                                        append(if (source[k] == '\n') '\n' else ' ')
                                    }
                                }
                            return source.substring(0, start) + blanked + source.substring(end)
                        }
                    }
                }
            }
            i++
        }
        return source
    }

    /**
     * Lexes Kotlin source code to extract string literals along with their 1-based starting line number,
     * skipping line comments (`// ...`) and (possibly nested) block comments (`/* ... */`).
     */
    private fun extractStringLiterals(source: String): List<Pair<Int, String>> {
        val results = mutableListOf<Pair<Int, String>>()
        val n = source.length
        var i = 0
        var line = 1

        while (i < n) {
            val ch = source[i]
            val next = if (i + 1 < n) source[i + 1] else '\u0000'

            when {
                // Line comment
                ch == '/' && next == '/' -> {
                    i += 2
                    while (i < n && source[i] != '\n') i++
                }

                // Block comment (supports Kotlin nesting)
                ch == '/' && next == '*' -> {
                    i += 2
                    var depth = 1
                    while (i < n && depth > 0) {
                        if (source[i] == '\n') {
                            line++
                            i++
                        } else if (source[i] == '/' && i + 1 < n && source[i + 1] == '*') {
                            depth++
                            i += 2
                        } else if (source[i] == '*' && i + 1 < n && source[i + 1] == '/') {
                            depth--
                            i += 2
                        } else {
                            i++
                        }
                    }
                }

                // Raw triple-quoted string
                ch == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    val startLine = line
                    val startIdx = i
                    i += 3
                    while (i < n) {
                        if (source[i] == '\n') {
                            line++
                            i++
                        } else if (source[i] == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
                            i += 3
                            break
                        } else {
                            i++
                        }
                    }
                    results.add(startLine to source.substring(startIdx, i))
                }

                // Standard double-quoted string
                ch == '"' -> {
                    val startLine = line
                    val startIdx = i
                    i++
                    while (i < n) {
                        val c = source[i]
                        if (c == '\\') {
                            if (i + 1 < n && source[i + 1] == '\n') line++
                            i += 2
                        } else if (c == '"') {
                            i++
                            break
                        } else {
                            if (c == '\n') line++
                            i++
                        }
                    }
                    results.add(startLine to source.substring(startIdx, i))
                }

                // Char literal
                ch == '\'' -> {
                    i++
                    while (i < n) {
                        if (source[i] == '\\') {
                            i += 2
                        } else if (source[i] == '\'') {
                            i++
                            break
                        } else {
                            if (source[i] == '\n') line++
                            i++
                        }
                    }
                }

                else -> {
                    if (ch == '\n') line++
                    i++
                }
            }
        }
        return results
    }
}
