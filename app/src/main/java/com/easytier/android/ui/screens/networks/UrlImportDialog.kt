package com.easytier.android.ui.screens.networks

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.easytier.android.R
import com.easytier.android.data.network.RemoteTomlFetchError
import com.easytier.android.data.network.RemoteTomlFetchResult
import com.easytier.android.data.network.RemoteTomlFetcher
import com.easytier.android.data.network.RemoteTomlUrlValidationError
import com.easytier.android.data.network.RemoteTomlUrlValidationResult
import com.easytier.android.data.network.validateRemoteTomlUrl
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.withGlobalSecurePolicy
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 从 HTTPS URL 拉取远程 `.toml` 配置的居中对话框。
 *
 * - 打开时自动聚焦 URL 输入框；
 * - 提交或粘贴时执行严格 HTTPS 校验，拦截非 HTTPS 或畸形链接；
 * - 拉取过程中展示内联进度，点击取消时中止拉取并保留输入，关闭对话框时立即取消协程并断开连接；
 * - 拉取成功后通过 [onFetched] 交由 `TomlIoScreen` 人工复核，不静默落库。
 */
@Composable
internal fun UrlImportDialog(
    onDismiss: () -> Unit,
    onFetched: (String) -> Unit,
    initialUrl: String = "",
    fetchToml: suspend (String) -> RemoteTomlFetchResult = remember { RemoteTomlFetcher()::fetch },
) {
    val resources = LocalResources.current
    val clipboard = LocalClipboard.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }

    var urlText by rememberSaveable(initialUrl) { mutableStateOf(initialUrl) }
    var isFetching by remember { mutableStateOf(false) }
    var fetchError by rememberSaveable(initialUrl) { mutableStateOf<String?>(null) }
    var canRetry by rememberSaveable(initialUrl) { mutableStateOf(false) }
    var showValidationError by rememberSaveable(initialUrl) { mutableStateOf(initialUrl.isNotBlank()) }

    val lifecycleHolder =
        remember {
            object {
                var fetchJob: Job? = null
                var dismissed: Boolean = false
            }
        }

    DisposableEffect(Unit) {
        onDispose {
            lifecycleHolder.dismissed = true
            lifecycleHolder.fetchJob?.cancel()
            lifecycleHolder.fetchJob = null
        }
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    val validationResult = remember(urlText) { validateRemoteTomlUrl(urlText) }
    val validationError =
        if (showValidationError && urlText.isNotBlank()) {
            when (validationResult) {
                is RemoteTomlUrlValidationResult.Valid -> {
                    null
                }

                is RemoteTomlUrlValidationResult.Invalid -> {
                    validationErrorMessage(resources, validationResult.error)
                }
            }
        } else {
            null
        }

    val displayError = validationError ?: fetchError
    val canSubmit = !isFetching && urlText.isNotBlank() && validationError == null

    fun cancelFetch() {
        lifecycleHolder.fetchJob?.cancel()
        lifecycleHolder.fetchJob = null
        isFetching = false
    }

    fun cancelAndDismiss() {
        lifecycleHolder.dismissed = true
        cancelFetch()
        onDismiss()
    }

    fun startFetch() {
        if (isFetching) return
        val trimmed = urlText.trim()
        when (validateRemoteTomlUrl(trimmed)) {
            is RemoteTomlUrlValidationResult.Invalid -> {
                showValidationError = true
                fetchError = null
                canRetry = false
                haptics.reject()
                return
            }

            is RemoteTomlUrlValidationResult.Valid -> {
                showValidationError = false
            }
        }
        fetchError = null
        canRetry = false
        isFetching = true
        lifecycleHolder.fetchJob?.cancel()
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val self = currentCoroutineContext()[Job]
                try {
                    val result = fetchToml(trimmed)
                    if (
                        lifecycleHolder.dismissed ||
                        !currentCoroutineContext().isActive ||
                        lifecycleHolder.fetchJob !== self
                    ) {
                        return@launch
                    }
                    when (result) {
                        is RemoteTomlFetchResult.Success -> {
                            isFetching = false
                            lifecycleHolder.dismissed = true
                            onFetched(result.tomlText)
                        }

                        is RemoteTomlFetchResult.Failure -> {
                            isFetching = false
                            fetchError = fetchErrorMessage(resources, result.error)
                            canRetry = result.error !is RemoteTomlFetchError.InvalidUrl
                            haptics.reject()
                        }
                    }
                } finally {
                    if (lifecycleHolder.fetchJob === self) {
                        lifecycleHolder.fetchJob = null
                        isFetching = false
                    }
                }
            }
        lifecycleHolder.fetchJob = job
        job.start()
    }

    Dialog(
        onDismissRequest = ::cancelAndDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false).withGlobalSecurePolicy(),
    ) {
        GlobalSecureWindowEffect()
        Surface(
            modifier =
                Modifier
                    .padding(horizontal = 24.dp)
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
            ) {
                Text(
                    text = stringResource(R.string.url_import_title),
                    style =
                        MaterialTheme.typography.titleMedium.copy(
                            fontSize = 18.sp,
                            lineHeight = 24.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.url_import_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                val fieldContentDescription = stringResource(R.string.url_import_field_label)
                OutlinedTextField(
                    value = urlText,
                    onValueChange = { next ->
                        urlText = next
                        showValidationError = false
                        fetchError = null
                        canRetry = false
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .testTag("url_import_input")
                            .semantics { contentDescription = fieldContentDescription },
                    enabled = !isFetching,
                    singleLine = true,
                    isError = displayError != null,
                    textStyle =
                        TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            letterSpacing = 0.sp,
                        ),
                    placeholder = {
                        Text(
                            text = stringResource(R.string.url_import_placeholder),
                            style =
                                TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp,
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            maxLines = 1,
                        )
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                scope.launch {
                                    val clipData = clipboard.getClipEntry()?.clipData
                                    val pasted =
                                        if (clipData != null && clipData.itemCount > 0) {
                                            clipData
                                                .getItemAt(0)
                                                .text
                                                ?.toString()
                                                ?.trim()
                                        } else {
                                            null
                                        }
                                    if (pasted.isNullOrEmpty()) {
                                        fetchError = resources.getString(R.string.url_import_clipboard_empty)
                                        showValidationError = false
                                        canRetry = false
                                        haptics.reject()
                                    } else {
                                        urlText = pasted
                                        fetchError = null
                                        canRetry = false
                                        val isInvalidPasted =
                                            validateRemoteTomlUrl(pasted) is RemoteTomlUrlValidationResult.Invalid
                                        showValidationError = isInvalidPasted
                                        if (isInvalidPasted) {
                                            haptics.reject()
                                        }
                                    }
                                }
                            },
                            enabled = !isFetching,
                        ) {
                            Icon(
                                imageVector = AppIcons.ContentPaste,
                                contentDescription = stringResource(R.string.url_import_paste_cd),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    },
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Done,
                            autoCorrectEnabled = false,
                        ),
                    keyboardActions =
                        KeyboardActions(
                            onDone = {
                                if (canSubmit) {
                                    startFetch()
                                }
                            },
                        ),
                    shape = MaterialTheme.shapes.medium,
                    colors =
                        OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            errorContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            errorBorderColor = MaterialTheme.colorScheme.error,
                        ),
                )
                Spacer(Modifier.height(8.dp))
                when {
                    isFetching -> {
                        Row(
                            modifier = Modifier.testTag("url_import_loading"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.url_import_fetching),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    displayError != null -> {
                        Text(
                            text = displayError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("url_import_error"),
                        )
                    }

                    else -> {
                        Text(
                            text = stringResource(R.string.url_import_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            if (isFetching) {
                                cancelFetch()
                            } else {
                                cancelAndDismiss()
                            }
                        },
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Text(
                            text = stringResource(R.string.common_cancel),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = ::startFetch,
                        enabled = canSubmit,
                        shape = MaterialTheme.shapes.medium,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        modifier = Modifier.testTag("url_import_submit"),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    if (canRetry) {
                                        R.string.url_import_action_retry
                                    } else {
                                        R.string.url_import_action_fetch
                                    },
                                ),
                        )
                    }
                }
            }
        }
    }
}

private fun validationErrorMessage(
    resources: Resources,
    error: RemoteTomlUrlValidationError,
): String =
    when (error) {
        RemoteTomlUrlValidationError.Empty -> resources.getString(R.string.url_import_error_invalid_url)
        RemoteTomlUrlValidationError.NotHttps -> resources.getString(R.string.url_import_error_https_required)
        RemoteTomlUrlValidationError.InvalidUrl -> resources.getString(R.string.url_import_error_invalid_url)
    }

private fun fetchErrorMessage(
    resources: Resources,
    error: RemoteTomlFetchError,
): String =
    when (error) {
        is RemoteTomlFetchError.InvalidUrl -> validationErrorMessage(resources, error.reason)
        RemoteTomlFetchError.RedirectToNonHttps -> resources.getString(R.string.url_import_error_redirect_non_https)
        RemoteTomlFetchError.TooManyRedirects -> resources.getString(R.string.url_import_error_too_many_redirects)
        is RemoteTomlFetchError.HttpError -> resources.getString(R.string.url_import_error_http, error.code)
        RemoteTomlFetchError.Timeout -> resources.getString(R.string.url_import_error_timeout)
        is RemoteTomlFetchError.ResponseTooLarge -> resources.getString(R.string.url_import_error_too_large)
        RemoteTomlFetchError.EmptyResponse -> resources.getString(R.string.url_import_error_empty)
        RemoteTomlFetchError.InvalidUtf8OrBinary -> resources.getString(R.string.url_import_error_invalid_content)
        is RemoteTomlFetchError.NetworkError -> resources.getString(R.string.url_import_error_network)
    }
