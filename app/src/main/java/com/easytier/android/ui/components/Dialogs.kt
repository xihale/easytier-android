package com.easytier.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.easytier.android.R
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.rememberIsTelevisionDevice
import com.easytier.android.util.withGlobalSecurePolicy

/** 统一弹窗容器：遵循 DESIGN.md 16dp 圆角、纯净 surfaceContainerLowest 底色与 0dp 色调海拔。 */
@Composable
fun AppAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.large,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = 0.dp,
    properties: DialogProperties = DialogProperties(),
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = shape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = tonalElevation,
        properties = properties,
    )
}

/** 统一自定义弹窗表面：遵循 DESIGN.md 16dp 圆角、纯净 surfaceContainerLowest 底色与 0dp 色调海拔。 */
@Composable
fun AppDialogSurface(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    tonalElevation: Dp = 0.dp,
    maxWidth: Dp = 560.dp,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false),
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = properties,
    ) {
        Surface(
            shape = shape,
            color = containerColor,
            tonalElevation = tonalElevation,
            modifier =
                Modifier
                    .padding(horizontal = 24.dp)
                    .fillMaxWidth()
                    .widthIn(max = maxWidth)
                    .then(modifier),
            content = content,
        )
    }
}

/** 确认对话框。 */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmText: String? = null,
    dismissText: String? = null,
    destructive: Boolean = false,
) {
    // 默认按钮文案取资源（默认参数处不能调 Composable）
    val confirm = confirmText ?: stringResource(R.string.common_ok)
    val dismiss = dismissText ?: stringResource(R.string.common_cancel)
    AppAlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties().withGlobalSecurePolicy(),
        title = {
            GlobalSecureWindowEffect()
            Text(title)
        },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    confirm,
                    color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismiss) }
        },
    )
}

/** 文本输入对话框：支持自动聚焦、实时校验拦截错误提交、键盘类型与等宽字样。 */
@Composable
fun TextInputDialog(
    title: String,
    initialValue: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    label: String = "",
    placeholder: String = "",
    confirmText: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    monospace: Boolean = false,
    validator: ((String) -> String?)? = null,
) {
    var fieldValue by remember(initialValue) {
        mutableStateOf(TextFieldValue(initialValue, selection = TextRange(initialValue.length)))
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }
    val haptics = rememberHaptics()
    val confirm = confirmText ?: stringResource(R.string.common_ok)
    val cancel = stringResource(R.string.common_cancel)

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    fun trySubmit() {
        val trimmed = fieldValue.text.trim()
        val err = validator?.invoke(trimmed)
        if (err != null) {
            errorMessage = err
            haptics.reject()
            return
        }
        onConfirm(trimmed)
        onDismiss()
    }

    AppAlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties().withGlobalSecurePolicy(),
        title = {
            GlobalSecureWindowEffect()
            Text(title)
        },
        text = {
            OutlinedTextField(
                value = fieldValue,
                onValueChange = { next ->
                    fieldValue = next
                    if (errorMessage != null) {
                        errorMessage = validator?.invoke(next.text.trim())
                    }
                },
                label = if (label.isNotBlank()) ({ Text(label) }) else null,
                placeholder = if (placeholder.isNotBlank()) ({ Text(placeholder) }) else null,
                singleLine = true,
                isError = errorMessage != null,
                supportingText = errorMessage?.let { err -> { Text(err) } },
                textStyle =
                    if (monospace) {
                        MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace)
                    } else {
                        MaterialTheme.typography.bodyLarge
                    },
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = keyboardType,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions = KeyboardActions(onDone = { trySubmit() }),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
            )
        },
        confirmButton = {
            TextButton(onClick = ::trySubmit) { Text(confirm) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(cancel) }
        },
    )
}

/** 单选列表对话框：支持按需显示底部取消按钮。 */
@Composable
fun RadioChoiceDialog(
    title: String,
    options: List<Pair<String, Int>>,
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    showCancelButton: Boolean = false,
) {
    AppAlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties().withGlobalSecurePolicy(),
        title = {
            GlobalSecureWindowEffect()
            Text(title)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                options.forEach { (value, labelRes) ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .selectable(
                                    selected = value == selected,
                                    onClick = { onSelect(value) },
                                    role = Role.RadioButton,
                                ).padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = value == selected, onClick = null)
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (showCancelButton) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        },
    )
}

/**
 * 主题感知的 Compose Material 3 时间选择对话框：
 * 基于 [AppDialogSurface] 与 24 小时制 [TimePicker]/[TimeInput]，
 * 在 Android TV 或较矮横屏视口默认切换为紧凑键盘输入并支持一键互切，
 * 同时通过中部可滚动容器确保确认/取消按钮永不被裁切。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTimePickerDialog(
    initialHour: Int,
    initialMinute: Int,
    onConfirm: (hour: Int, minute: Int) -> Unit,
    onDismiss: () -> Unit,
    title: String? = null,
    is24Hour: Boolean = true,
    initialShowKeyboardInput: Boolean? = null,
) {
    val isTelevision = rememberIsTelevisionDevice()
    val windowHeight = LocalWindowInfo.current.containerDpSize.height
    val isCompactHeight = windowHeight > 0.dp && windowHeight < 560.dp
    val defaultKeyboardInput = initialShowKeyboardInput ?: (isTelevision || isCompactHeight)
    var showKeyboardInput by remember(defaultKeyboardInput) { mutableStateOf(defaultKeyboardInput) }
    val state =
        rememberTimePickerState(
            initialHour = initialHour.coerceIn(0, 23),
            initialMinute = initialMinute.coerceIn(0, 59),
            is24Hour = is24Hour,
        )
    val resolvedTitle = title ?: stringResource(R.string.time_picker_title)
    val pickerColors =
        TimePickerDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        )

    AppDialogSurface(
        onDismissRequest = onDismiss,
        maxWidth = 400.dp,
        modifier = Modifier.testTag("app_time_picker_dialog"),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = resolvedTitle,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (showKeyboardInput) {
                    TimeInput(
                        state = state,
                        modifier = Modifier.testTag("app_time_picker_input"),
                    )
                } else {
                    TimePicker(
                        state = state,
                        colors = pickerColors,
                        modifier = Modifier.testTag("app_time_picker_clock"),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { showKeyboardInput = !showKeyboardInput },
                    modifier = Modifier.testTag("app_time_picker_mode_toggle"),
                ) {
                    Icon(
                        imageVector = if (showKeyboardInput) AppIcons.Schedule else AppIcons.Keyboard,
                        contentDescription =
                            stringResource(
                                if (showKeyboardInput) {
                                    R.string.time_picker_switch_to_clock
                                } else {
                                    R.string.time_picker_switch_to_input
                                },
                            ),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("app_time_picker_cancel"),
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
                TextButton(
                    onClick = { onConfirm(state.hour, state.minute) },
                    modifier = Modifier.testTag("app_time_picker_confirm"),
                ) {
                    Text(stringResource(R.string.common_ok))
                }
            }
        }
    }
}
