plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// 版本号由 git tag 派生，避免 build.gradle 与 tag 手工同步漂移：
// versionName = git describe 去 v 前缀——精确打在 tag 上时是干净 semver（如 0.1.2），
//   tag 之后形如 0.1.2-1-g<sha>，工作区有未提交改动再加 -dirty；
// versionCode = major*100_000_000 + minor*1_000_000 + patch*10_000 + preSlot*100 + tag 后提交数（封顶 99），
//   其中 preSlot：alpha=0..29、beta=30..59、rc=60..89、正式版=90，保证预发布与正式版严格单调递增
fun runGit(vararg args: String): String? =
    runCatching {
        val execOutput =
            providers.exec {
                commandLine("git", *args)
                workingDir = rootDir
                isIgnoreExitValue = true
            }
        val exitCode = execOutput.result.get().exitValue
        execOutput.standardOutput.asText
            .get()
            .trim()
            .takeIf { exitCode == 0 }
    }.getOrNull()

object AppVersionParser {
    private val describeRegex =
        Regex(
            """^v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-(alpha|beta|rc)(?:\.(0|[1-9]\d*))?)?(?:-(\d+)-g[0-9a-f]+)?(-dirty)?$""",
        )

    fun parseAppVersion(describe: String?): Pair<String, Int>? {
        val raw = describe?.trim().orEmpty()
        val match = describeRegex.find(raw) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].toIntOrNull() ?: return null
        val preStage = match.groupValues[4]
        val preNumRaw = match.groupValues[5]
        val preNum =
            if (preNumRaw.isEmpty()) {
                0
            } else {
                preNumRaw.toIntOrNull() ?: return null
            }
        if (major !in 0..20 || minor !in 0..99 || patch !in 0..99 || preNum !in 0..29) {
            return null
        }
        val commitsAfterRaw = match.groupValues[6]
        val commitsAfter =
            if (commitsAfterRaw.isEmpty()) {
                0
            } else {
                commitsAfterRaw.toIntOrNull() ?: return null
            }
        val preSlot =
            when (preStage) {
                "alpha" -> 0 + preNum
                "beta" -> 30 + preNum
                "rc" -> 60 + preNum
                "" -> 90
                else -> return null
            }
        // 精确在 tag 上时去掉 --long 的 -0-g<sha> 尾巴，发布产物拿到干净 semver
        val name =
            raw.removePrefix("v").let {
                if (commitsAfter == 0) it.replace(Regex("""-0-g[0-9a-f]+"""), "") else it
            }
        val code =
            (
                major * 100_000_000 +
                    minor * 1_000_000 +
                    patch * 10_000 +
                    preSlot * 100 +
                    commitsAfter.coerceAtMost(99)
            ).coerceAtLeast(1)
        return name to code
    }
}

fun parseAppVersion(describe: String?): Pair<String, Int>? = AppVersionParser.parseAppVersion(describe)

// 仅匹配 v* 版本 tag，避免 jni-* 等辅助 tag 遮蔽版本号导致回退 0.0.0
val gitDescribeOutput: String? =
    runGit("describe", "--tags", "--match", "v[0-9]*", "--long", "--dirty", "--always")
val parsedAppVersion: Pair<String, Int>? = parseAppVersion(gitDescribeOutput)
val appVersion: Pair<String, Int> =
    parsedAppVersion ?: run {
        logger.warn("无法从 git describe 解析版本号（describe=$gitDescribeOutput），回退 0.0.0")
        "0.0.0" to 1
    }

// 正式签名必须从环境变量提供；缺失时 release 构建直接失败，不再回退 debug 签名。
// debug 签名包与正式包签名不同，会被系统视为另一个发布者，后续无法覆盖安装。
val signingEnvVars =
    listOf(
        "SIGNING_KEYSTORE_FILE",
        "SIGNING_KEYSTORE_PASSWORD",
        "SIGNING_KEY_ALIAS",
        "SIGNING_KEY_PASSWORD",
    )
val signingEnv =
    signingEnvVars.associateWith { name ->
        providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }
    }
val missingSigningEnv = signingEnvVars.filter { signingEnv[it] == null }
val hasReleaseSigning = missingSigningEnv.isEmpty()

val easytierCoreVersion: String =
    runCatching {
        val lockText =
            providers
                .fileContents(
                    rootProject.layout.projectDirectory.file(".github/actions/fetch-jni/jni-lock.json"),
                ).asText
                .orNull
        Regex(""""tag"\s*:\s*"([^"]+)"""")
            .find(lockText.orEmpty())
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.removePrefix("jni-")
            ?.takeIf { it.isNotBlank() }
    }.getOrNull() ?: "unknown"

val escapedEasytierCoreVersion: String =
    easytierCoreVersion
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")

android {
    namespace = "com.easytier.android"
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 2
            }
    }

    defaultConfig {
        // 加 .native 后缀与原版（com.kkrainbow.easytier，Tauri 版）区分，可并排安装；
        // namespace 保持不变（native 是 Java 关键字，不能用作代码包名）
        applicationId = "com.easytier.android.native"
        minSdk = 24
        targetSdk = 36
        versionCode = appVersion.second
        versionName = appVersion.first
        buildConfigField("String", "EASYTIER_CORE_VERSION", "\"$escapedEasytierCoreVersion\"")

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // 正式签名只在环境变量齐全时创建；缺失时产物无签名，由下方 taskGraph 校验直接报错
    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(signingEnv.getValue("SIGNING_KEYSTORE_FILE")!!)
                check(storeFile!!.exists()) {
                    "签名 keystore 不存在：${storeFile!!.absolutePath}（SIGNING_KEYSTORE_FILE）"
                }
                storePassword = signingEnv.getValue("SIGNING_KEYSTORE_PASSWORD")
                keyAlias = signingEnv.getValue("SIGNING_KEY_ALIAS")
                keyPassword = signingEnv.getValue("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // 未配置签名时产物不带签名，由下方 taskGraph 校验直接报错
            signingConfig =
                if (hasReleaseSigning) {
                    signingConfigs.getByName("release")
                } else {
                    null
                }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            // 与 release 版（com.easytier.android.native）区分，可并排安装
            applicationIdSuffix = ".debug"
            isJniDebuggable = true
            packaging {
                jniLibs.keepDebugSymbols += "**/libeasytier*.so"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    androidResources {
        localeFilters += listOf("en", "zh-rCN")
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        resources.excludes +=
            listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/**/LICENSE.txt",
                "/META-INF/*.version",
                "DebugProbesKt.bin",
            )
        // 压缩 .so（默认 Stored 直读），APK 减 ~1/3；安装后解压到本地，运行时无差异
        jniLibs.useLegacyPackaging = true
    }
}

// release 变体缺少签名环境变量时直接失败，避免静默产出 debug 签名/无签名包；
// 仅拦截 APK/Bundle 打包与签名任务，允许 minifyReleaseWithR8 / lintVitalRelease 等无签名校验任务运行
val projectPathPrefix = if (path == ":") ":" else "$path:"
val releaseSigningTaskNames =
    setOf(
        "assembleRelease",
        "bundleRelease",
        "packageRelease",
        "packageReleaseBundle",
    )
gradle.taskGraph.whenReady {
    val releaseTask =
        allTasks.firstOrNull { task ->
            task.path.startsWith(projectPathPrefix) &&
                (task.name in releaseSigningTaskNames || task.name.startsWith("signRelease"))
        }
    if (releaseTask != null) {
        if (parsedAppVersion == null) {
            throw GradleException(
                "无法从 git describe 解析有效发布版本号（describe=$gitDescribeOutput）。" +
                    "发布标签必须符合 vMAJOR.MINOR.PATCH[-(alpha|beta|rc)[.N]]，" +
                    "且满足 major<=20、minor<=99、patch<=99、preNum<=29。",
            )
        }
        if (!hasReleaseSigning) {
            throw GradleException(
                "缺少签名环境变量：${missingSigningEnv.joinToString("、")}。" +
                    "release 构建不再回退 debug 签名，请按 README「发布签名」配置后重试。",
            )
        }
    }
}

// Kotlin 2.4 默认 JVM target 21，与 compileOptions 17 对齐
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

abstract class VerifyLocalizationTask : DefaultTask() {
    @get:InputFile
    abstract val defaultStringsXml: RegularFileProperty

    @get:InputFile
    abstract val englishStringsXml: RegularFileProperty

    @get:InputDirectory
    abstract val uiSourceDir: DirectoryProperty

    @TaskAction
    fun verify() {
        val errors = mutableListOf<String>()

        val defaultFile = defaultStringsXml.get().asFile
        val englishFile = englishStringsXml.get().asFile

        val zhStrings = parseStringResources(defaultFile, errors)
        val enStrings = parseStringResources(englishFile, errors)

        val missingInEn = (zhStrings.keys - enStrings.keys).sorted()
        val missingInZh = (enStrings.keys - zhStrings.keys).sorted()
        if (missingInEn.isNotEmpty()) {
            errors += "Keys in values/strings.xml missing from values-en/strings.xml: ${missingInEn.joinToString(", ")}"
        }
        if (missingInZh.isNotEmpty()) {
            errors += "Keys in values-en/strings.xml missing from values/strings.xml: ${missingInZh.joinToString(", ")}"
        }

        val formatSpecRegex = Regex("""%\d+\$[a-zA-Z]""")
        for (key in (zhStrings.keys intersect enStrings.keys).sorted()) {
            val zhSpecs =
                formatSpecRegex
                    .findAll(zhStrings.getValue(key))
                    .map { it.value }
                    .sorted()
                    .toList()
            val enSpecs =
                formatSpecRegex
                    .findAll(enStrings.getValue(key))
                    .map { it.value }
                    .sorted()
                    .toList()
            if (zhSpecs != enSpecs) {
                errors += "Format specifier mismatch for '$key': values=$zhSpecs vs values-en=$enSpecs"
            }
        }

        val zhPlurals = parsePluralsResources(defaultFile, errors)
        val enPlurals = parsePluralsResources(englishFile, errors)

        val missingPluralsInEn = (zhPlurals.keys - enPlurals.keys).sorted()
        val missingPluralsInZh = (enPlurals.keys - zhPlurals.keys).sorted()
        if (missingPluralsInEn.isNotEmpty()) {
            errors += "Plurals in values/strings.xml missing from values-en/strings.xml: ${missingPluralsInEn.joinToString(", ")}"
        }
        if (missingPluralsInZh.isNotEmpty()) {
            errors += "Plurals in values-en/strings.xml missing from values/strings.xml: ${missingPluralsInZh.joinToString(", ")}"
        }

        for ((name, items) in zhPlurals) {
            if (!items.containsKey("other")) {
                errors +=
                    "Default <plurals name='$name'> in values/strings.xml must define 'other' quantity (found: ${items.keys.sorted()})"
            }
        }
        for ((name, items) in enPlurals) {
            val missingQuantities = listOf("one", "other").filterNot(items::containsKey)
            if (missingQuantities.isNotEmpty()) {
                errors +=
                    "English <plurals name='$name'> in values-en/strings.xml missing required quantity ${missingQuantities.joinToString(
                        ", ",
                    )}"
            }
        }
        for (name in (zhPlurals.keys intersect enPlurals.keys).sorted()) {
            val zhItems = zhPlurals.getValue(name)
            val enItems = enPlurals.getValue(name)
            val referenceText = zhItems["other"] ?: zhItems.values.firstOrNull() ?: continue
            val referenceSpecs =
                formatSpecRegex
                    .findAll(referenceText)
                    .map { it.value }
                    .sorted()
                    .toList()
            for ((quantity, text) in zhItems) {
                val specs =
                    formatSpecRegex
                        .findAll(text)
                        .map { it.value }
                        .sorted()
                        .toList()
                if (specs != referenceSpecs) {
                    errors +=
                        "Format specifier mismatch for plurals '$name' (values quantity='$quantity'): expected=$referenceSpecs vs actual=$specs"
                }
            }
            for ((quantity, text) in enItems) {
                val specs =
                    formatSpecRegex
                        .findAll(text)
                        .map { it.value }
                        .sorted()
                        .toList()
                if (specs != referenceSpecs) {
                    errors +=
                        "Format specifier mismatch for plurals '$name' (values-en quantity='$quantity'): values=$referenceSpecs vs values-en=$specs"
                }
            }
        }

        val uiRoot = uiSourceDir.get().asFile
        uiRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val content = file.readText()
                if (!content.contains("@Composable")) return@forEach
                val findings = findHardcodedCjkLiterals(content)
                for ((lineNum, literal) in findings) {
                    val relPath = file.relativeTo(uiRoot.parentFile.parentFile.parentFile).path
                    errors += "Hardcoded CJK UI literal in $relPath:$lineNum -> $literal"
                }
            }

        if (errors.isNotEmpty()) {
            throw GradleException(
                "Localization verification failed (${errors.size} issue(s)):\n" +
                    errors.joinToString("\n") { "  - $it" },
            )
        }
    }

    private fun parseStringResources(
        file: File,
        errors: MutableList<String>,
    ): Map<String, String> {
        val doc =
            javax.xml.parsers.DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(file)
        val result = linkedMapOf<String, String>()
        val root = doc.documentElement
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType != org.w3c.dom.Node.ELEMENT_NODE) continue
            val elem = node as org.w3c.dom.Element
            if (elem.tagName != "string" && elem.tagName != "string-array") continue
            if (elem.getAttribute("translatable") == "false") continue
            val name = elem.getAttribute("name")
            if (name.isBlank()) continue
            val mapKey = "${elem.tagName}:$name"
            if (result.containsKey(mapKey)) {
                errors += "Duplicate ${elem.tagName} key '$name' in ${file.parentFile.name}/${file.name}"
            }
            result[mapKey] = elem.textContent.orEmpty()
        }
        return result
    }

    private fun parsePluralsResources(
        file: File,
        errors: MutableList<String>,
    ): Map<String, Map<String, String>> {
        val doc =
            javax.xml.parsers.DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(file)
        val result = linkedMapOf<String, Map<String, String>>()
        val root = doc.documentElement
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType != org.w3c.dom.Node.ELEMENT_NODE) continue
            val elem = node as org.w3c.dom.Element
            if (elem.tagName != "plurals") continue
            if (elem.getAttribute("translatable") == "false") continue
            val name = elem.getAttribute("name")
            if (name.isBlank()) continue
            if (result.containsKey(name)) {
                errors += "Duplicate plurals key '$name' in ${file.parentFile.name}/${file.name}"
            }
            val items = linkedMapOf<String, String>()
            val itemNodes = elem.childNodes
            for (j in 0 until itemNodes.length) {
                val itemNode = itemNodes.item(j)
                if (itemNode.nodeType != org.w3c.dom.Node.ELEMENT_NODE) continue
                val itemElem = itemNode as org.w3c.dom.Element
                if (itemElem.tagName != "item") continue
                val quantity = itemElem.getAttribute("quantity")
                if (quantity.isBlank()) {
                    errors += "Plurals '$name' in ${file.parentFile.name}/${file.name} has an <item> without a quantity attribute"
                    continue
                }
                if (items.containsKey(quantity)) {
                    errors += "Duplicate quantity '$quantity' in plurals '$name' in ${file.parentFile.name}/${file.name}"
                }
                items[quantity] = itemElem.textContent.orEmpty()
            }
            if (items.isEmpty()) {
                errors += "Plurals '$name' in ${file.parentFile.name}/${file.name} defines no <item> entries"
            }
            result[name] = items
        }
        return result
    }

    private fun findHardcodedCjkLiterals(source: String): List<Pair<Int, String>> {
        val findings = mutableListOf<Pair<Int, String>>()
        val lines = source.lines()
        val debugLogLineRegex = Regex("""^\s*(?:android\.util\.)?Log\.[vdiwe]|^\s*(?:android\.util\.)?Log\.wtf\b""")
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
                if (literal.any(::isCjk) && !debugLogLineRegex.containsMatchIn(lineText)) {
                    findings += startLine to "\"$literal\""
                }
                continue
            }
            i++
        }
        return findings
    }
}

val verifyLocalization =
    tasks.register<VerifyLocalizationTask>("verifyLocalization") {
        group = "verification"
        description =
            "Verifies string key parity between values/strings.xml and values-en/strings.xml and checks Compose UI files for hardcoded Chinese literals."
        defaultStringsXml.set(layout.projectDirectory.file("src/main/res/values/strings.xml"))
        englishStringsXml.set(layout.projectDirectory.file("src/main/res/values-en/strings.xml"))
        uiSourceDir.set(layout.projectDirectory.dir("src/main/java/com/easytier/android/ui"))
    }

abstract class VerifyAppVersionTask : DefaultTask() {
    @TaskAction
    fun verify() {
        val expectedOrdered =
            listOf(
                "v0.2.8" to ("0.2.8" to 2_089_000),
                "v0.3.0-alpha" to ("0.3.0-alpha" to 3_000_000),
                "v0.3.0-alpha.1" to ("0.3.0-alpha.1" to 3_000_100),
                "v0.3.0-beta" to ("0.3.0-beta" to 3_003_000),
                "v0.3.0-beta.1" to ("0.3.0-beta.1" to 3_003_100),
                "v0.3.0-beta.1-493-g14fa52a" to ("0.3.0-beta.1-493-g14fa52a" to 3_003_199),
                "v0.3.0-beta.2" to ("0.3.0-beta.2" to 3_003_200),
                "v0.3.0-rc.1" to ("0.3.0-rc.1" to 3_006_100),
                "v0.3.0" to ("0.3.0" to 3_009_000),
                "v0.3.1" to ("0.3.1" to 3_019_000),
                "v1.0.0" to ("1.0.0" to 100_009_000),
                "v20.99.99-99-gabcdef0" to ("20.99.99-99-gabcdef0" to 2_099_999_099),
            )

        var previousCode = 30_099
        for ((input, expected) in expectedOrdered) {
            val actual =
                AppVersionParser.parseAppVersion(input)
                    ?: throw GradleException("Expected '$input' to parse as $expected, but got null")
            if (actual != expected) {
                throw GradleException("parseAppVersion('$input') returned $actual, expected $expected")
            }
            if (actual.second <= previousCode) {
                throw GradleException(
                    "versionCode must strictly increase: '$input' produced ${actual.second} <= $previousCode",
                )
            }
            previousCode = actual.second
        }

        val maxSupportedCode = expectedOrdered.last().second.second
        if (maxSupportedCode >= 2_100_000_000) {
            throw GradleException("Maximum versionCode $maxSupportedCode must stay below 2100000000")
        }

        val exactTagDescribe = AppVersionParser.parseAppVersion("v0.3.0-beta.1-0-g14fa52a")
        if (exactTagDescribe != ("0.3.0-beta.1" to 3_003_100)) {
            throw GradleException("Expected clean versionName on 0-commit describe, got $exactTagDescribe")
        }

        val minClamped = AppVersionParser.parseAppVersion("v0.0.0-alpha")
        if (minClamped != ("0.0.0-alpha" to 1)) {
            throw GradleException("Expected minimum versionCode clamp to 1, got $minClamped")
        }

        val invalidInputs =
            listOf(
                null,
                "",
                "v0.3",
                "v0.3.0-hotfix.1",
                "v0.3.0-beta.30",
                "v21.0.0",
                "v0.100.0",
                "v0.0.100",
                "v01.0.0",
                "v0.3.0-beta.01",
            )
        for (invalid in invalidInputs) {
            val actual = AppVersionParser.parseAppVersion(invalid)
            if (actual != null) {
                throw GradleException("Expected invalid input '$invalid' to return null, but got $actual")
            }
        }
    }
}

val verifyAppVersion =
    tasks.register<VerifyAppVersionTask>("verifyAppVersion") {
        group = "verification"
        description =
            "Verifies parseAppVersion prerelease ordering, bounds checks, and invalid-tag fallback behavior."
    }

tasks.named("check") {
    dependsOn(verifyAppVersion)
    dependsOn(verifyLocalization)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.fragment:fragment-ktx:1.9.2")
    implementation("androidx.biometric:biometric:1.4.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.datastore:datastore-preferences:1.1.7")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    // TOML 解析（导入配置用）；checker-qual 为 tomlj 编译期注解依赖
    implementation("org.tomlj:tomlj:2.2.0")
    implementation("org.checkerframework:checker-qual:4.5.0")

    // 轻量二维码编解码（纯 Java，无原生 ML 模型）与 CameraX 实时扫码
    implementation("com.google.zxing:core:3.6.0")
    val cameraxVersion = "1.4.2"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    // 仅引入实际用到的扩展图标（core 集缺少这些）
    implementation("androidx.compose.material:material-icons-core")

    // Jetpack Glance 桌面小组件
    val glanceVersion = "1.2.0"
    implementation("androidx.glance:glance-appwidget:$glanceVersion")
    implementation("androidx.glance:glance-material3:$glanceVersion")

    testImplementation(composeBom)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.glance:glance-testing:$glanceVersion")
    testImplementation("androidx.glance:glance-appwidget-testing:$glanceVersion")
    testImplementation("org.robolectric:robolectric:4.18.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Robolectric 在测试运行期才通过自带的 Maven fetcher 去 Maven Central 下载
// android-all jar（不经过 Gradle 依赖缓存），CI runner 上该下载偶发网络失败
// 会同时挂掉所有 Robolectric 测试。改为由 Gradle 解析一次、测试运行期用
// Robolectric offline 模式直接读本地目录，彻底去掉测试对网络的依赖。
// 缓存的 SDK 覆盖单元测试中显式声明的所有 @Config(sdk=[24]/[29]/[32]/[33]/[34])，
// 以及未显式指定 SDK 的测试按 targetSdk 36 回退到 Robolectric 4.14.1 支持的最高 SDK 35。
// 同一 module 的不同版本放在一个 configuration 里会被版本冲突裁决成最高版，
// 所以每个 SDK 各建一个 configuration。
val robolectricOfflineSdks =
    mapOf(
        24 to "org.robolectric:android-all-instrumented:7.0.0_r1-robolectric-r1-i7",
        29 to "org.robolectric:android-all-instrumented:10-robolectric-5803371-i7",
        32 to "org.robolectric:android-all-instrumented:12.1-robolectric-8229987-i7",
        33 to "org.robolectric:android-all-instrumented:13-robolectric-9030017-i7",
        34 to "org.robolectric:android-all-instrumented:14-robolectric-10818077-i7",
        35 to "org.robolectric:android-all-instrumented:15-robolectric-12650502-i7",
    )

val robolectricSdkConfigurations =
    robolectricOfflineSdks.map { (sdk, coordinate) ->
        val configuration =
            configurations.create("robolectricSdk$sdk") {
                isTransitive = false
                isCanBeConsumed = false
                isCanBeResolved = true
            }
        dependencies.add(configuration.name, coordinate)
        configuration
    }

abstract class VerifyRobolectricOfflineSdksTask : DefaultTask() {
    @get:InputDirectory
    abstract val testSourceDir: DirectoryProperty

    @get:Input
    abstract val configuredSdks: SetProperty<Int>

    @TaskAction
    fun verify() {
        val allowedSdks = configuredSdks.get()
        val testRoot = testSourceDir.get().asFile
        val missingReferences = mutableListOf<String>()
        val sdkParamRegex = Regex("""\bsdk\s*=\s*(?:\[([^\]]*)\]|\{([^}]*)\})""")
        val intLiteralRegex = Regex("""\d+""")

        testRoot
            .walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .sortedBy { it.path }
            .forEach { file ->
                val content = file.readText()
                if (!content.contains("Config")) return@forEach
                val relPath = "app/src/test/java/${file.relativeTo(testRoot).invariantSeparatorsPath}"
                for ((lineNum, argsText) in findConfigAnnotationArgs(content)) {
                    for (sdkMatch in sdkParamRegex.findAll(argsText)) {
                        val arrayBody = sdkMatch.groupValues[1].ifEmpty { sdkMatch.groupValues[2] }
                        for (intMatch in intLiteralRegex.findAll(arrayBody)) {
                            val sdk = intMatch.value.toInt()
                            if (sdk !in allowedSdks) {
                                missingReferences += "SDK $sdk in $relPath:$lineNum"
                            }
                        }
                    }
                }
            }

        if (missingReferences.isNotEmpty()) {
            val configuredList = allowedSdks.sorted().joinToString(", ")
            throw GradleException(
                "Robolectric offline SDK verification failed (${missingReferences.size} issue(s)).\n" +
                    "Configured offline SDKs: [$configuredList].\n" +
                    missingReferences.joinToString("\n") { "  - $it" } +
                    "\nAdd missing SDKs to robolectricOfflineSdks in app/build.gradle.kts.",
            )
        }
    }

    private fun findConfigAnnotationArgs(source: String): List<Pair<Int, String>> {
        val results = mutableListOf<Pair<Int, String>>()
        var i = 0
        var line = 1
        val n = source.length
        while (i < n) {
            when {
                source[i] == '\n' -> {
                    line++
                    i++
                }

                source[i] == '/' && i + 1 < n && source[i + 1] == '/' -> {
                    i += 2
                    while (i < n && source[i] != '\n') i++
                }

                source[i] == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    i += 2
                    var depth = 1
                    while (i < n && depth > 0) {
                        when {
                            source[i] == '/' && i + 1 < n && source[i + 1] == '*' -> {
                                depth++
                                i += 2
                            }

                            source[i] == '*' && i + 1 < n && source[i + 1] == '/' -> {
                                depth--
                                i += 2
                            }

                            else -> {
                                if (source[i] == '\n') line++
                                i++
                            }
                        }
                    }
                }

                source[i] == '"' -> {
                    val (nextIdx, nextLine) = skipStringLiteral(source, i, line)
                    i = nextIdx
                    line = nextLine
                }

                source[i] == '\'' -> {
                    i++
                    while (i < n && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < n) {
                            i += 2
                            continue
                        }
                        if (source[i] == '\'') {
                            i++
                            break
                        }
                        i++
                    }
                }

                source[i] == '@' -> {
                    val startLine = line
                    var j = i + 1
                    while (j < n && (source[j].isLetterOrDigit() || source[j] == '_' || source[j] == '.')) {
                        j++
                    }
                    val annotationName = source.substring(i + 1, j)
                    val isConfigAnnotation =
                        annotationName == "Config" || annotationName.endsWith(".Config")
                    var k = j
                    var tempLine = line
                    while (k < n && source[k].isWhitespace()) {
                        if (source[k] == '\n') tempLine++
                        k++
                    }
                    if (isConfigAnnotation && k < n && source[k] == '(') {
                        val argsStart = k + 1
                        var parenDepth = 1
                        var p = argsStart
                        var scanLine = tempLine
                        while (p < n && parenDepth > 0) {
                            when {
                                source[p] == '\n' -> {
                                    scanLine++
                                    p++
                                }

                                source[p] == '/' && p + 1 < n && source[p + 1] == '/' -> {
                                    p += 2
                                    while (p < n && source[p] != '\n') p++
                                }

                                source[p] == '/' && p + 1 < n && source[p + 1] == '*' -> {
                                    p += 2
                                    var depth = 1
                                    while (p < n && depth > 0) {
                                        when {
                                            source[p] == '/' && p + 1 < n && source[p + 1] == '*' -> {
                                                depth++
                                                p += 2
                                            }

                                            source[p] == '*' && p + 1 < n && source[p + 1] == '/' -> {
                                                depth--
                                                p += 2
                                            }

                                            else -> {
                                                if (source[p] == '\n') scanLine++
                                                p++
                                            }
                                        }
                                    }
                                }

                                source[p] == '"' -> {
                                    val (nextIdx, nextLine) = skipStringLiteral(source, p, scanLine)
                                    p = nextIdx
                                    scanLine = nextLine
                                }

                                source[p] == '(' -> {
                                    parenDepth++
                                    p++
                                }

                                source[p] == ')' -> {
                                    parenDepth--
                                    p++
                                }

                                else -> {
                                    p++
                                }
                            }
                        }
                        val argsEnd = if (parenDepth == 0) p - 1 else p
                        results += startLine to source.substring(argsStart, argsEnd)
                        i = p
                        line = scanLine
                    } else {
                        i = j
                    }
                }

                else -> {
                    i++
                }
            }
        }
        return results
    }

    private fun skipStringLiteral(
        source: String,
        start: Int,
        startLine: Int,
    ): Pair<Int, Int> {
        val n = source.length
        var i = start
        var line = startLine
        if (i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
            i += 3
            while (i < n) {
                if (i + 2 < n && source[i] == '"' && source[i + 1] == '"' && source[i + 2] == '"') {
                    i += 3
                    break
                }
                if (source[i] == '\n') line++
                i++
            }
        } else {
            i++
            while (i < n && source[i] != '\n') {
                if (source[i] == '\\' && i + 1 < n) {
                    i += 2
                    continue
                }
                if (source[i] == '"') {
                    i++
                    break
                }
                i++
            }
        }
        return i to line
    }
}

val verifyRobolectricOfflineSdks =
    tasks.register<VerifyRobolectricOfflineSdksTask>("verifyRobolectricOfflineSdks") {
        group = "verification"
        description =
            "Verifies that every @Config(sdk = [...]) level in unit tests is pre-cached in robolectricOfflineSdks."
        testSourceDir.set(layout.projectDirectory.dir("src/test/java"))
        configuredSdks.set(robolectricOfflineSdks.keys)
    }

tasks.named("check") {
    dependsOn(verifyRobolectricOfflineSdks)
}

val robolectricOfflineDir = layout.buildDirectory.dir("robolectric-offline")
val prepareRobolectricOffline =
    tasks.register<Sync>("prepareRobolectricOffline") {
        from(robolectricSdkConfigurations)
        into(robolectricOfflineDir)
        include("*.jar")
    }

tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
    forkEvery = 20L
    dependsOn(verifyRobolectricOfflineSdks)
    dependsOn(prepareRobolectricOffline)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricOfflineDir.get().asFile.absolutePath)
}
