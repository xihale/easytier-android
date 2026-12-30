package com.easytier.android.ui.components

import android.content.res.Resources
import androidx.annotation.RawRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.easytier.android.R
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.withGlobalSecurePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 开源许可条目：组件名（资源，i18n）+ 协议 + 主页 + res/raw 内的许可证全文。 */
internal data class OssLicense(
    @StringRes val nameRes: Int,
    val license: String,
    val url: String,
    @RawRes val textRes: Int,
)

private val OSS_LICENSES =
    listOf(
        // EasyTier 核心以预编译 .so 形式动态链接，LGPLv3 §4a 要求随分发副本附带显著声明与许可全文
        OssLicense(
            nameRes = R.string.lic_core_name,
            license = "LGPL-3.0",
            url = "github.com/EasyTier/EasyTier",
            textRes = R.raw.license_lgpl_3,
        ),
        OssLicense(
            nameRes = R.string.lic_app_name,
            license = "MIT",
            url = "github.com/xihale/easytier-android",
            textRes = R.raw.license_mit,
        ),
    )

/** 开源许可对话框：先列组件清单，点进查看许可证全文。 */
@Composable
fun OssLicensesDialog(onDismiss: () -> Unit) {
    var viewing by remember { mutableStateOf<OssLicense?>(null) }
    val entry = viewing
    if (entry == null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties().withGlobalSecurePolicy(),
            title = {
                GlobalSecureWindowEffect()
                Text(stringResource(R.string.lic_title))
            },
            text = {
                Column {
                    OSS_LICENSES.forEach { e ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { viewing = e }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(e.nameRes), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${e.license} · ${e.url}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
            },
        )
    } else {
        LicenseTextDialog(entry = entry, onBack = { viewing = null })
    }
}

internal suspend fun loadRawTextResource(
    resources: Resources,
    @RawRes resId: Int,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): String =
    withContext(dispatcher) {
        try {
            resources
                .openRawResource(resId)
                .bufferedReader()
                .use { it.readText() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Resources.NotFoundException) {
            ""
        } catch (_: Exception) {
            ""
        }
    }

/** 许可证全文查看：限高滚动；在 Dispatchers.IO 异步读取原始文本资源，避免阻塞主线程组合。 */
@Composable
internal fun LicenseTextDialog(
    entry: OssLicense,
    onBack: () -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val resources = LocalResources.current
    val text by
        produceState(initialValue = "", key1 = resources, key2 = entry.textRes, key3 = ioDispatcher) {
            value =
                loadRawTextResource(
                    resources = resources,
                    resId = entry.textRes,
                    dispatcher = ioDispatcher,
                )
        }
    AlertDialog(
        onDismissRequest = onBack,
        properties = DialogProperties().withGlobalSecurePolicy(),
        title = {
            GlobalSecureWindowEffect()
            Column {
                Text(stringResource(entry.nameRes))
                Text(
                    entry.license,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                modifier =
                    Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(onClick = onBack) { Text(stringResource(R.string.common_back)) }
        },
    )
}
