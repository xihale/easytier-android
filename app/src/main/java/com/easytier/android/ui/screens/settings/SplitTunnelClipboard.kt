package com.easytier.android.ui.screens.settings

private val PACKAGE_SPLIT_REGEX = Regex("[\\s,;]+")
private val ANDROID_PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

internal data class ParsedSplitTunnelPackages(
    val valid: List<String>,
    val invalidCount: Int,
)

internal data class MatchedSplitTunnelPackages(
    val matched: Set<String>,
    val skippedCount: Int,
)

/**
 * Formats package names for clipboard export: deduplicated, sorted alphabetically,
 * one package per line.
 */
internal fun formatSplitTunnelPackages(packages: Collection<String>): String =
    packages
        .asSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
        .sorted()
        .joinToString(separator = "\n")

/**
 * Parses clipboard text separated by whitespace, commas, or semicolons, retaining
 * distinct valid Android package names in encounter order and counting distinct
 * non-empty malformed tokens.
 */
internal fun parseSplitTunnelPackages(text: String): ParsedSplitTunnelPackages {
    val tokens =
        text
            .trim()
            .split(PACKAGE_SPLIT_REGEX)
            .asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
    val valid = mutableListOf<String>()
    var invalidCount = 0
    for (token in tokens) {
        if (ANDROID_PACKAGE_NAME_REGEX.matches(token)) {
            valid.add(token)
        } else {
            invalidCount++
        }
    }
    return ParsedSplitTunnelPackages(valid = valid, invalidCount = invalidCount)
}

/**
 * Matches parsed package names against currently installed apps while always excluding
 * the host application package.
 */
internal fun matchInstalledPackages(
    parsedPackages: Collection<String>,
    installedApps: List<InstalledAppItem>,
    selfPackageName: String? = null,
): MatchedSplitTunnelPackages {
    val distinctParsed =
        parsedPackages
            .asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .toList()
    if (distinctParsed.isEmpty()) {
        return MatchedSplitTunnelPackages(matched = emptySet(), skippedCount = 0)
    }
    val installedNames = installedApps.mapTo(HashSet(installedApps.size)) { it.packageName }
    val matched = LinkedHashSet<String>()
    var skipped = 0
    for (pkg in distinctParsed) {
        if (pkg != selfPackageName && pkg in installedNames) {
            matched.add(pkg)
        } else {
            skipped++
        }
    }
    return MatchedSplitTunnelPackages(matched = matched, skippedCount = skipped)
}
