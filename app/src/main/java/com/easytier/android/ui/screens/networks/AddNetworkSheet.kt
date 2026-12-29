package com.easytier.android.ui.screens.networks

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.easytier.android.R
import com.easytier.android.ui.components.AppModalBottomSheet
import com.easytier.android.ui.components.dpadFocusRing
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.util.hasCameraHardware
import com.easytier.android.util.isTelevisionDevice

/**
 * 统一添加网络底部弹窗：手动创建、扫码、导入文件、从 URL 导入与粘贴 TOML 五个清晰入口。
 * 遵循 Calm Instrument 规范：纯净 surface、圆角顶部、零水平分割线。
 */
@Composable
internal fun AddNetworkSheet(
    onDismiss: () -> Unit,
    onScanQr: () -> Unit,
    onImportFile: () -> Unit,
    onImportUrl: () -> Unit = {},
    onCreateManual: () -> Unit,
    onPasteToml: () -> Unit,
    isCameraAvailable: Boolean = hasCameraHardware(LocalContext.current),
    onCameraUnavailable: (() -> Unit)? = null,
) {
    AppModalBottomSheet(
        onDismissRequest = onDismiss,
    ) {
        AddNetworkSheetContent(
            onScanQr = {
                onDismiss()
                if (isCameraAvailable) {
                    onScanQr()
                } else {
                    onCameraUnavailable?.invoke() ?: onScanQr()
                }
            },
            onImportFile = {
                onDismiss()
                onImportFile()
            },
            onImportUrl = {
                onDismiss()
                onImportUrl()
            },
            onCreateManual = {
                onDismiss()
                onCreateManual()
            },
            onPasteToml = {
                onDismiss()
                onPasteToml()
            },
        )
    }
}

@Composable
internal fun AddNetworkSheetContent(
    onScanQr: () -> Unit,
    onImportFile: () -> Unit,
    onImportUrl: () -> Unit = {},
    onCreateManual: () -> Unit,
    onPasteToml: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val inputModeManager = LocalInputModeManager.current
    val firstActionFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (inputModeManager.inputMode != InputMode.Touch || isTelevisionDevice(context)) {
            try {
                firstActionFocusRequester.requestFocus()
            } catch (_: IllegalStateException) {
            }
        }
    }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
    ) {
        Text(
            text = stringResource(R.string.networks_add_sheet_title),
            style =
                MaterialTheme.typography.titleMedium.copy(
                    fontSize = 18.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            NetworkActionRow(
                icon = AppIcons.AddCircleOutline,
                title = stringResource(R.string.networks_add_create_manual),
                subtitle = stringResource(R.string.networks_add_create_manual_subtitle),
                onClick = onCreateManual,
                modifier = Modifier.focusRequester(firstActionFocusRequester),
            )
            NetworkActionRow(
                icon = AppIcons.QrCodeScanner,
                title = stringResource(R.string.networks_add_scan_qr),
                subtitle = stringResource(R.string.networks_add_scan_qr_subtitle),
                onClick = onScanQr,
            )
            NetworkActionRow(
                icon = AppIcons.FolderOpen,
                title = stringResource(R.string.networks_add_import_file),
                subtitle = stringResource(R.string.networks_add_import_file_subtitle),
                onClick = onImportFile,
            )
            NetworkActionRow(
                icon = AppIcons.Link,
                title = stringResource(R.string.networks_add_import_url),
                subtitle = stringResource(R.string.networks_add_import_url_subtitle),
                onClick = onImportUrl,
            )
            NetworkActionRow(
                icon = AppIcons.ContentPaste,
                title = stringResource(R.string.networks_add_paste_toml),
                subtitle = stringResource(R.string.networks_add_paste_toml_subtitle),
                onClick = onPasteToml,
            )
        }
    }
}

@Composable
internal fun NetworkActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rowShape = RoundedCornerShape(12.dp)
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .dpadFocusRing(shape = rowShape)
                .clip(rowShape)
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 56.dp)
                .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style =
                    MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}
