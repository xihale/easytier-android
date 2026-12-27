package com.easytier.android.ui.screens.settings

import android.content.ClipData
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.R
import com.easytier.android.core.vpn.AutomationContract
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.BackTopBar
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.SettingsSectionLabel
import com.easytier.android.ui.components.SwitchRow
import com.easytier.android.ui.icons.AppIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 外部自动化设置页：控制导出组件开关并展示可一键复制的 Intent 契约。 */
@Composable
fun AutomationSettingsScreen(onBack: () -> Unit) {
    val vm: SettingsViewModel = viewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current

    AutomationSettingsContent(
        allowAutomationIntents = settings.allowAutomationIntents,
        packageName = context.packageName,
        onToggleAutomation = { enabled -> vm.setAllowAutomationIntents(context, enabled) },
        onBack = onBack,
    )
}

@Composable
internal fun AutomationSettingsContent(
    allowAutomationIntents: Boolean,
    packageName: String,
    onToggleAutomation: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copiedMessage = stringResource(R.string.automation_copied_snackbar)
    var recentlyCopiedKey by remember { mutableStateOf<String?>(null) }
    val controlVpnPermission =
        remember(packageName) { AutomationContract.controlVpnPermission(packageName) }

    LaunchedEffect(recentlyCopiedKey) {
        if (recentlyCopiedKey != null) {
            delay(1_200L)
            recentlyCopiedKey = null
        }
    }

    fun copyValue(
        key: String,
        value: String,
    ) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(key, value)))
            recentlyCopiedKey = key
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(
                message = copiedMessage,
                duration = SnackbarDuration.Short,
            )
        }
    }

    Scaffold(
        snackbarHost = { AppSnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            BackTopBar(
                title = stringResource(R.string.settings_automation),
                onBack = onBack,
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(4.dp))

            // 1. Primary Opt-In Switch Card
            GroupedSection(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                SwitchRow(
                    title = stringResource(R.string.automation_enable_title),
                    subtitle = stringResource(R.string.automation_enable_subtitle),
                    icon = AppIcons.Bolt,
                    iconTint =
                        if (allowAutomationIntents) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    checked = allowAutomationIntents,
                    onCheckedChange = onToggleAutomation,
                )
            }

            Spacer(Modifier.height(16.dp))

            // 2. Security Info Banner
            AutomationSecurityBanner(
                permission = controlVpnPermission,
                copied = recentlyCopiedKey == controlVpnPermission,
                copyContentDescription = stringResource(R.string.automation_copy_permission_cd),
                onCopy = { copyValue(controlVpnPermission, controlVpnPermission) },
            )

            Spacer(Modifier.height(20.dp))

            // 3. Target Package
            SettingsSectionLabel(stringResource(R.string.automation_section_target_package))
            GroupedSection(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentPadding = PaddingValues(0.dp),
            ) {
                val packageTitle = stringResource(R.string.automation_package_title)
                AutomationCopyRow(
                    title = packageTitle,
                    codeText = packageName,
                    helperText = stringResource(R.string.automation_package_hint),
                    copied = recentlyCopiedKey == packageName,
                    copyContentDescription = stringResource(R.string.automation_copy_cd, packageTitle),
                    onCopy = { copyValue(packageName, packageName) },
                )
            }

            Spacer(Modifier.height(20.dp))

            // 4. Intent Actions
            SettingsSectionLabel(stringResource(R.string.automation_section_actions))
            GroupedSection(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentPadding = PaddingValues(0.dp),
            ) {
                val connectTitle = stringResource(R.string.automation_action_connect)
                val disconnectTitle = stringResource(R.string.automation_action_disconnect)
                val toggleTitle = stringResource(R.string.automation_action_toggle)
                val useExitNodeTitle = stringResource(R.string.automation_action_use_exit_node)

                AutomationCopyRow(
                    title = connectTitle,
                    codeText = AutomationContract.ACTION_CONNECT,
                    copied = recentlyCopiedKey == AutomationContract.ACTION_CONNECT,
                    copyContentDescription = stringResource(R.string.automation_copy_cd, connectTitle),
                    onCopy = { copyValue(AutomationContract.ACTION_CONNECT, AutomationContract.ACTION_CONNECT) },
                )
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
                AutomationCopyRow(
                    title = disconnectTitle,
                    codeText = AutomationContract.ACTION_DISCONNECT,
                    copied = recentlyCopiedKey == AutomationContract.ACTION_DISCONNECT,
                    copyContentDescription = stringResource(R.string.automation_copy_cd, disconnectTitle),
                    onCopy = { copyValue(AutomationContract.ACTION_DISCONNECT, AutomationContract.ACTION_DISCONNECT) },
                )
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
                AutomationCopyRow(
                    title = toggleTitle,
                    codeText = AutomationContract.ACTION_TOGGLE,
                    copied = recentlyCopiedKey == AutomationContract.ACTION_TOGGLE,
                    copyContentDescription = stringResource(R.string.automation_copy_cd, toggleTitle),
                    onCopy = { copyValue(AutomationContract.ACTION_TOGGLE, AutomationContract.ACTION_TOGGLE) },
                )
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
                AutomationCopyRow(
                    title = useExitNodeTitle,
                    codeText = AutomationContract.ACTION_USE_EXIT_NODE,
                    helperText = stringResource(R.string.automation_action_use_exit_node_hint),
                    copied = recentlyCopiedKey == AutomationContract.ACTION_USE_EXIT_NODE,
                    copyContentDescription = stringResource(R.string.automation_copy_cd, useExitNodeTitle),
                    onCopy = {
                        copyValue(
                            AutomationContract.ACTION_USE_EXIT_NODE,
                            AutomationContract.ACTION_USE_EXIT_NODE,
                        )
                    },
                )
            }

            Spacer(Modifier.height(20.dp))

            // 5. Optional Extras
            SettingsSectionLabel(stringResource(R.string.automation_section_optional_extra))
            GroupedSection(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentPadding = PaddingValues(0.dp),
            ) {
                val targetNetworkTitle = stringResource(R.string.automation_extra_network_title)
                val exitNodeTitle = stringResource(R.string.automation_extra_exit_node_title)
                val allowLanAccessTitle = stringResource(R.string.automation_extra_allow_lan_access_title)

                AutomationCopyRow(
                    title = targetNetworkTitle,
                    codeText = stringResource(R.string.automation_extra_network_value),
                    helperText = stringResource(R.string.automation_extra_network_hint),
                    copied = recentlyCopiedKey == AutomationContract.EXTRA_NETWORK,
                    copyContentDescription = stringResource(R.string.automation_copy_cd, targetNetworkTitle),
                    onCopy = { copyValue(AutomationContract.EXTRA_NETWORK, AutomationContract.EXTRA_NETWORK) },
                )
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
                AutomationCopyRow(
                    title = exitNodeTitle,
                    codeText = stringResource(R.string.automation_extra_exit_node_value),
                    helperText = stringResource(R.string.automation_extra_exit_node_hint),
                    copied = recentlyCopiedKey == AutomationContract.EXTRA_EXIT_NODE,
                    copyContentDescription = stringResource(R.string.automation_copy_cd, exitNodeTitle),
                    onCopy = { copyValue(AutomationContract.EXTRA_EXIT_NODE, AutomationContract.EXTRA_EXIT_NODE) },
                )
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
                AutomationCopyRow(
                    title = allowLanAccessTitle,
                    codeText = stringResource(R.string.automation_extra_allow_lan_access_value),
                    helperText = stringResource(R.string.automation_extra_allow_lan_access_hint),
                    copied = recentlyCopiedKey == AutomationContract.EXTRA_ALLOW_LAN_ACCESS,
                    copyContentDescription = stringResource(R.string.automation_copy_cd, allowLanAccessTitle),
                    onCopy = {
                        copyValue(
                            AutomationContract.EXTRA_ALLOW_LAN_ACCESS,
                            AutomationContract.EXTRA_ALLOW_LAN_ACCESS,
                        )
                    },
                )
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun AutomationSecurityBanner(
    permission: String,
    copied: Boolean,
    copyContentDescription: String,
    onCopy: () -> Unit,
) {
    val prefix = stringResource(R.string.automation_security_notice_prefix)
    val suffix = stringResource(R.string.automation_security_notice_suffix)
    val noticeText =
        remember(prefix, permission, suffix) {
            buildAnnotatedString {
                append(prefix)
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    ),
                ) {
                    append(permission)
                }
                append(suffix)
            }
        }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = AppIcons.Shield,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier =
                    Modifier
                        .padding(top = 5.dp)
                        .size(18.dp),
            )
            Text(
                text = noticeText,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(vertical = 4.dp),
            )
            IconButton(onClick = onCopy) {
                Icon(
                    imageVector = if (copied) AppIcons.Check else AppIcons.ContentCopy,
                    contentDescription = copyContentDescription,
                    tint =
                        if (copied) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun AutomationCopyRow(
    title: String,
    codeText: String,
    copied: Boolean,
    copyContentDescription: String,
    onCopy: () -> Unit,
    helperText: String? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onCopy)
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = codeText,
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (helperText != null) {
                Text(
                    text = helperText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        IconButton(onClick = onCopy) {
            Icon(
                imageVector = if (copied) AppIcons.Check else AppIcons.ContentCopy,
                contentDescription = copyContentDescription,
                tint =
                    if (copied) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
