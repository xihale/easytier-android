package com.easytier.android.ui.screens.settings

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.R
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.components.EmptyState
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.PillBadge
import com.easytier.android.ui.components.SectionHeader
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
    val labelLower: String = label.lowercase(),
    val packageNameLower: String = packageName.lowercase(),
)

private val SPLIT_TUNNEL_MODES =
    listOf(
        Triple(SplitTunnelMode.Off, R.string.split_tunnel_mode_off, R.string.split_tunnel_mode_off_desc),
        Triple(SplitTunnelMode.Exclude, R.string.split_tunnel_mode_exclude, R.string.split_tunnel_mode_exclude_desc),
        Triple(SplitTunnelMode.Include, R.string.split_tunnel_mode_include, R.string.split_tunnel_mode_include_desc),
    )

/** 分应用代理设置页：配置模式（关闭 / 排除 / 仅代理）并搜索勾选已安装应用。 */
@Composable
fun SplitTunnelSettingsScreen(onBack: () -> Unit) {
    val vm: SettingsViewModel = viewModel()
    val s by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showSystemApps by rememberSaveable { mutableStateOf(false) }
    var installedApps by remember { mutableStateOf<List<InstalledAppItem>?>(null) }
    val iconCache = remember { LruCache<String, ImageBitmap>(120) }

    LaunchedEffect(context) {
        installedApps = loadInstalledApps(context)
    }

    val filteredApps =
        remember(installedApps, searchQuery, showSystemApps, s.splitTunnelApps) {
            val all = installedApps ?: return@remember emptyList()
            filterAndSortInstalledApps(
                apps = all,
                query = searchQuery,
                showSystemApps = showSystemApps,
                selectedPackages = s.splitTunnelApps,
                presorted = true,
            )
        }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.common_back),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = stringResource(R.string.settings_split_tunnel),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (s.splitTunnelMode != SplitTunnelMode.Off && s.splitTunnelApps.isNotEmpty()) {
                    TextButton(onClick = { vm.setSplitTunnelApps(emptySet()) }) {
                        Text(stringResource(R.string.split_tunnel_clear))
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
        ) {
            item(key = "mode_header") {
                SectionHeader(
                    title = stringResource(R.string.split_tunnel_mode_section),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            item(key = "mode_selector") {
                GroupedSection {
                    SPLIT_TUNNEL_MODES.forEach { (mode, titleRes, descRes) ->
                        val selected = s.splitTunnelMode == mode
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = selected,
                                        onClick = { vm.setSplitTunnelMode(mode) },
                                        role = Role.RadioButton,
                                    ).padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(titleRes),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(descRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            if (s.splitTunnelMode == SplitTunnelMode.Off) {
                item(key = "off_hint") {
                    Text(
                        text = stringResource(R.string.split_tunnel_off_hint),
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp),
                    )
                }
            } else {
                item(key = "include_empty_warning") {
                    AnimatedVisibility(
                        visible = s.splitTunnelMode == SplitTunnelMode.Include && s.splitTunnelApps.isEmpty(),
                        enter = expandVertically(tween(180, easing = FastOutSlowInEasing)) + fadeIn(tween(150)),
                        exit = shrinkVertically(tween(150, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
                    ) {
                        Surface(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Text(
                                text = stringResource(R.string.split_tunnel_include_empty_warn),
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            )
                        }
                    }
                }

                item(key = "search_and_filter") {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 16.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AppSearchField(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                        )
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text =
                                    stringResource(
                                        R.string.split_tunnel_selected_count,
                                        s.splitTunnelApps.size,
                                    ),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilterChip(
                                selected = showSystemApps,
                                onClick = { showSystemApps = !showSystemApps },
                                label = { Text(stringResource(R.string.split_tunnel_show_system)) },
                                leadingIcon =
                                    if (showSystemApps) {
                                        {
                                            Icon(
                                                imageVector = AppIcons.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                            )
                        }
                    }
                }

                when {
                    installedApps == null -> {
                        item(key = "loading") {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(strokeWidth = 2.5.dp)
                            }
                        }
                    }

                    filteredApps.isEmpty() -> {
                        item(key = "empty") {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 36.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                EmptyState(
                                    icon = Icons.Filled.Search,
                                    title = stringResource(R.string.split_tunnel_empty_title),
                                    hint = stringResource(R.string.split_tunnel_empty_hint),
                                )
                            }
                        }
                    }

                    else -> {
                        items(
                            items = filteredApps,
                            key = { it.packageName },
                        ) { app ->
                            val isSelected = app.packageName in s.splitTunnelApps
                            InstalledAppRow(
                                app = app,
                                selected = isSelected,
                                iconCache = iconCache,
                                onToggle = { vm.toggleSplitTunnelApp(app.packageName) },
                            )
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.split_tunnel_search_placeholder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle =
                        MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.common_clear),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun InstalledAppRow(
    app: InstalledAppItem,
    selected: Boolean,
    iconCache: LruCache<String, ImageBitmap>,
    onToggle: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val iconSizePx = with(LocalDensity.current) { 40.dp.roundToPx() }
    val iconBitmap by produceState<ImageBitmap?>(
        initialValue = iconCache.get(app.packageName),
        key1 = app.packageName,
    ) {
        if (value != null) return@produceState
        val loaded =
            withContext(Dispatchers.IO) {
                runCatching {
                    val drawable = context.packageManager.getApplicationIcon(app.packageName)
                    drawable.toBitmap(width = iconSizePx, height = iconSizePx).asImageBitmap()
                }.getOrNull()
            }
        if (loaded != null) {
            iconCache.put(app.packageName, loaded)
            value = loaded
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Checkbox) {
                        haptics.toggle(!selected)
                        onToggle()
                    }.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap!!,
                    contentDescription = null,
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp)),
                )
            } else {
                Box(
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = app.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (app.isSystemApp) {
                        PillBadge(
                            text = stringResource(R.string.split_tunnel_system_badge),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Checkbox(checked = selected, onCheckedChange = null)
        }
    }
}

private suspend fun loadInstalledApps(context: Context): List<InstalledAppItem> {
    val rawItems =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val selfPkg = context.packageName
            runCatching {
                pm
                    .getInstalledApplications(0)
                    .mapNotNull { info ->
                        if (info.packageName == selfPkg) return@mapNotNull null
                        val label =
                            runCatching { pm.getApplicationLabel(info).toString() }
                                .getOrNull()
                                ?.takeIf(String::isNotBlank)
                                ?: info.packageName
                        val isSystem =
                            (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                        InstalledAppItem(
                            packageName = info.packageName,
                            label = label,
                            isSystemApp = isSystem,
                        )
                    }
            }.getOrDefault(emptyList())
        }
    if (rawItems.isEmpty()) return emptyList()
    return withContext(Dispatchers.Default) {
        rawItems
            .distinctBy { it.packageName }
            .sortedWith(compareBy<InstalledAppItem> { it.labelLower }.thenBy { it.packageName })
    }
}

internal fun filterAndSortInstalledApps(
    apps: List<InstalledAppItem>,
    query: String,
    showSystemApps: Boolean,
    selectedPackages: Set<String>,
    presorted: Boolean = false,
): List<InstalledAppItem> {
    val needle = query.trim().lowercase()
    if (presorted) {
        val selected = ArrayList<InstalledAppItem>(selectedPackages.size.coerceAtMost(apps.size))
        val unselected = ArrayList<InstalledAppItem>(apps.size)
        for (app in apps) {
            val isSelected = app.packageName in selectedPackages
            if (!showSystemApps && app.isSystemApp && !isSelected) continue
            if (needle.isNotEmpty() && !app.labelLower.contains(needle) && !app.packageNameLower.contains(needle)) {
                continue
            }
            if (isSelected) {
                selected.add(app)
            } else {
                unselected.add(app)
            }
        }
        if (selected.isEmpty()) return unselected
        if (unselected.isEmpty()) return selected
        selected.addAll(unselected)
        return selected
    }
    return apps
        .asSequence()
        .filter { app ->
            showSystemApps || !app.isSystemApp || app.packageName in selectedPackages
        }.filter { app ->
            needle.isEmpty() ||
                app.labelLower.contains(needle) ||
                app.packageNameLower.contains(needle)
        }.sortedWith(
            compareByDescending<InstalledAppItem> { it.packageName in selectedPackages }
                .thenBy { it.labelLower }
                .thenBy { it.packageName },
        ).toList()
}
