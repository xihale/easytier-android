package com.easytier.android.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.easytier.android.R

/** 数字输入框：本地持有文本，合法才提交；range 外/空值给 isError 提示，不再把非法输入静默改成默认值。 */
@Composable
fun IntField(
    value: Int?,
    onValueChange: (Int?) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    range: ClosedRange<Int>? = null,
    supporting: String? = null,
    allowEmpty: Boolean = false,
    fieldKey: String? = null,
    externalError: String? = null,
    rawText: String? = null,
    onRawTextChange: ((String?) -> Unit)? = null,
    onErrorChange: ((String?) -> Unit)? = null,
) {
    NumberFieldImpl(
        value = value,
        onValueChange = onValueChange,
        label = label,
        modifier = modifier,
        range = range,
        supporting = supporting,
        allowEmpty = allowEmpty,
        fieldKey = fieldKey,
        externalError = externalError,
        rawText = rawText,
        onRawTextChange = onRawTextChange,
        onErrorChange = onErrorChange,
        parse = String::toIntOrNull,
    )
}

/** 同 [IntField] 的 Long 版本（带宽限制等大数场景）。 */
@Composable
fun LongField(
    value: Long?,
    onValueChange: (Long?) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    range: ClosedRange<Long>? = null,
    supporting: String? = null,
    allowEmpty: Boolean = false,
    fieldKey: String? = null,
    externalError: String? = null,
    rawText: String? = null,
    onRawTextChange: ((String?) -> Unit)? = null,
    onErrorChange: ((String?) -> Unit)? = null,
) {
    NumberFieldImpl(
        value = value,
        onValueChange = onValueChange,
        label = label,
        modifier = modifier,
        range = range,
        supporting = supporting,
        allowEmpty = allowEmpty,
        fieldKey = fieldKey,
        externalError = externalError,
        rawText = rawText,
        onRawTextChange = onRawTextChange,
        onErrorChange = onErrorChange,
        parse = String::toLongOrNull,
    )
}

/** 数字输入的通用实现：Int/Long 仅解析器不同。 */
@Composable
private fun <T : Comparable<T>> NumberFieldImpl(
    value: T?,
    onValueChange: (T?) -> Unit,
    label: String,
    modifier: Modifier,
    range: ClosedRange<T>?,
    supporting: String?,
    allowEmpty: Boolean,
    fieldKey: String?,
    externalError: String?,
    rawText: String?,
    onRawTextChange: ((String?) -> Unit)?,
    onErrorChange: ((String?) -> Unit)?,
    parse: (String) -> T?,
) {
    // 以外部 fieldKey + value 为 key：提交成功才重置文本；非法暂存期间（未提交）保留用户输入，
    // 且切换 Tab 重新组合时可从 rawText 恢复用户尚未修正的非法文本。
    var text by remember(fieldKey, value) { mutableStateOf(rawText ?: value?.toString() ?: "") }
    var localError by remember(fieldKey, value) { mutableStateOf<String?>(null) }
    val displayedError = localError ?: externalError
    // 预先解析文案：submit 是普通 lambda，不能调用 Composable stringResource
    val errEmpty = stringResource(R.string.number_err_empty)
    val errNan = stringResource(R.string.number_err_nan)
    val errRange =
        range?.let {
            stringResource(R.string.number_err_range, it.start.toString(), it.endInclusive.toString())
        }

    fun submit(raw: String) {
        val parsed = parse(raw)
        when {
            raw.isEmpty() -> {
                if (allowEmpty) {
                    localError = null
                    onRawTextChange?.invoke(null)
                    onErrorChange?.invoke(null)
                    onValueChange(null)
                } else {
                    localError = errEmpty
                    onRawTextChange?.invoke(raw)
                    onErrorChange?.invoke(errEmpty)
                }
            }

            parsed == null -> {
                localError = errNan
                onRawTextChange?.invoke(raw)
                onErrorChange?.invoke(errNan)
            }

            range != null && parsed !in range -> {
                localError = errRange
                onRawTextChange?.invoke(raw)
                onErrorChange?.invoke(errRange)
            }

            else -> {
                localError = null
                onRawTextChange?.invoke(null)
                onErrorChange?.invoke(null)
                onValueChange(parsed)
            }
        }
    }

    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            submit(it)
        },
        label = { Text(label) },
        isError = displayedError != null,
        supportingText = {
            val msg = displayedError ?: supporting
            if (msg != null) {
                Text(
                    msg,
                    color =
                        if (displayedError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}
