package com.easytier.android.ui.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.R
import com.easytier.android.core.vpn.formatMinutesOfDay
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.AppTimePickerDialog
import com.easytier.android.ui.components.BackTopBar
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.RadioChoiceDialog
import com.easytier.android.ui.components.SettingsSectionLabel
import com.easytier.android.ui.components.SwitchRow
import com.easytier.android.ui.components.rememberHaptics
import kotlinx.coroutines.launch

private val IDLE_SLEEP_OPTIONS =
    listOf(
        "0" to R.string.idle_sleep_off,
        "5" to R.string.sleep_delay_5m,
        "10" to R.string.sleep_delay_10m,
        "15" to R.string.sleep_delay_15m,
        "30" to R.string.idle_sleep_30m,
        "60" to R.string.idle_sleep_60m,
    )

private data class SleepTimePickerRequest(
    val title: String,
    val initialHour: Int,
    val initialMinute: Int,
    val onPicked: (Int, Int) -> Unit,
)

/** 休眠设置页：配置无流量自动休眠时长、生效时段与豁免条件。 */
@Composable
fun SleepSettingsScreen(onBack: () -> Unit) {
    val vm: SettingsViewModel = viewModel()
    val s by vm.settings.collectAsStateWithLifecycle()

    SleepSettingsContent(
        idleSleepMinutes = s.idleSleepMinutes,
        sleepScheduleEnabled = s.sleepScheduleEnabled,
        sleepScheduleStartMinutes = s.sleepScheduleStartMinutes,
        sleepScheduleEndMinutes = s.sleepScheduleEndMinutes,
        keepAwakeWhileCharging = s.keepAwakeWhileCharging,
        keepAwakeOnWirelessDebugging = s.keepAwakeOnWirelessDebugging,
        onIdleSleepMinutesChange = vm::setIdleSleepMinutes,
        onSleepScheduleEnabledChange = vm::setSleepScheduleEnabled,
        onSleepScheduleWindowChange = vm::setSleepScheduleWindow,
        onKeepAwakeWhileChargingChange = vm::setKeepAwakeWhileCharging,
        onKeepAwakeOnWirelessDebuggingChange = vm::setKeepAwakeOnWirelessDebugging,
        onBack = onBack,
    )
}

@Composable
internal fun SleepSettingsContent(
    idleSleepMinutes: Int,
    sleepScheduleEnabled: Boolean,
    sleepScheduleStartMinutes: Int,
    sleepScheduleEndMinutes: Int,
    keepAwakeWhileCharging: Boolean,
    keepAwakeOnWirelessDebugging: Boolean,
    onIdleSleepMinutesChange: (Int) -> Unit,
    onSleepScheduleEnabledChange: (Boolean) -> Unit,
    onSleepScheduleWindowChange: (Int, Int) -> Unit,
    onKeepAwakeWhileChargingChange: (Boolean) -> Unit,
    onKeepAwakeOnWirelessDebuggingChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onShowTimePicker: ((initialHour: Int, initialMinute: Int, onPicked: (Int, Int) -> Unit) -> Unit)? = null,
) {
    val haptics = rememberHaptics()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val sameTimeErrorMessage = stringResource(R.string.settings_sleep_schedule_same_time_error)
    val startTimePickerTitle = stringResource(R.string.settings_sleep_schedule_start_title)
    val endTimePickerTitle = stringResource(R.string.settings_sleep_schedule_end_title)

    var showIdleSleepDialog by remember { mutableStateOf(false) }
    var pendingTimePicker by remember { mutableStateOf<SleepTimePickerRequest?>(null) }

    val idleSleepLabel =
        IDLE_SLEEP_OPTIONS
            .firstOrNull { it.first == idleSleepMinutes.toString() }
            ?.let { stringResource(it.second) }
            ?: stringResource(R.string.sleep_delay_generic, idleSleepMinutes)
    val scheduleStartLabel = formatMinutesOfDay(sleepScheduleStartMinutes)
    val scheduleEndLabel = formatMinutesOfDay(sleepScheduleEndMinutes)
    val enabled = idleSleepMinutes > 0
    val hasInvalidScheduleWindow = sleepScheduleStartMinutes == sleepScheduleEndMinutes

    fun openTimePicker(
        title: String,
        initialHour: Int,
        initialMinute: Int,
        onPicked: (Int, Int) -> Unit,
    ) {
        if (onShowTimePicker != null) {
            onShowTimePicker(initialHour, initialMinute, onPicked)
        } else {
            pendingTimePicker =
                SleepTimePickerRequest(
                    title = title,
                    initialHour = initialHour,
                    initialMinute = initialMinute,
                    onPicked = onPicked,
                )
        }
    }

    fun showSameTimeError() {
        haptics.reject()
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(
                message = sameTimeErrorMessage,
                duration = SnackbarDuration.Short,
            )
        }
    }

    Scaffold(
        snackbarHost = { AppSnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            BackTopBar(
                title = stringResource(R.string.settings_sleep_entry),
                onBack = onBack,
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.sleep_description),
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        lineHeight = 19.sp,
                        letterSpacing = 0.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )

            Spacer(Modifier.height(16.dp))

            SettingsSectionLabel(stringResource(R.string.sleep_section_policy))
            GroupedSection(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest) {
                SleepValueRow(
                    title = stringResource(R.string.settings_idle_sleep),
                    value = idleSleepLabel,
                    monospaceValue = false,
                    onClick = { showIdleSleepDialog = true },
                )
                AnimatedVisibility(
                    visible = enabled,
                    enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(160)),
                    exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) + fadeOut(tween(100)),
                ) {
                    Column {
                        SwitchRow(
                            title = stringResource(R.string.settings_sleep_schedule),
                            subtitle =
                                if (sleepScheduleEnabled) {
                                    stringResource(
                                        R.string.settings_sleep_schedule_on_subtitle,
                                        scheduleStartLabel,
                                        scheduleEndLabel,
                                    )
                                } else {
                                    stringResource(R.string.settings_sleep_schedule_off_subtitle)
                                },
                            checked = sleepScheduleEnabled,
                            onCheckedChange = onSleepScheduleEnabledChange,
                        )
                        AnimatedVisibility(
                            visible = sleepScheduleEnabled,
                            enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(160)),
                            exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) + fadeOut(tween(100)),
                        ) {
                            Column {
                                SleepValueRow(
                                    title = stringResource(R.string.settings_sleep_schedule_start),
                                    value = scheduleStartLabel,
                                    monospaceValue = true,
                                    onClick = {
                                        openTimePicker(
                                            title = startTimePickerTitle,
                                            initialHour = sleepScheduleStartMinutes / 60,
                                            initialMinute = sleepScheduleStartMinutes % 60,
                                        ) { hour, minute ->
                                            val pickedMinutes = hour * 60 + minute
                                            if (pickedMinutes == sleepScheduleEndMinutes) {
                                                showSameTimeError()
                                            } else {
                                                onSleepScheduleWindowChange(
                                                    pickedMinutes,
                                                    sleepScheduleEndMinutes,
                                                )
                                            }
                                        }
                                    },
                                )
                                SleepValueRow(
                                    title = stringResource(R.string.settings_sleep_schedule_end),
                                    value = scheduleEndLabel,
                                    monospaceValue = true,
                                    onClick = {
                                        openTimePicker(
                                            title = endTimePickerTitle,
                                            initialHour = sleepScheduleEndMinutes / 60,
                                            initialMinute = sleepScheduleEndMinutes % 60,
                                        ) { hour, minute ->
                                            val pickedMinutes = hour * 60 + minute
                                            if (pickedMinutes == sleepScheduleStartMinutes) {
                                                showSameTimeError()
                                            } else {
                                                onSleepScheduleWindowChange(
                                                    sleepScheduleStartMinutes,
                                                    pickedMinutes,
                                                )
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = enabled && sleepScheduleEnabled && hasInvalidScheduleWindow,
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
                        text = stringResource(R.string.settings_sleep_schedule_invalid_notice),
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                }
            }

            AnimatedVisibility(
                visible = enabled,
                enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) + fadeOut(tween(100)),
            ) {
                Column {
                    Spacer(Modifier.height(24.dp))
                    SettingsSectionLabel(stringResource(R.string.sleep_section_exemptions))
                    GroupedSection(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest) {
                        SwitchRow(
                            title = stringResource(R.string.settings_keep_awake_charging),
                            checked = keepAwakeWhileCharging,
                            onCheckedChange = onKeepAwakeWhileChargingChange,
                        )
                        SwitchRow(
                            title = stringResource(R.string.settings_keep_awake_wireless_debug),
                            subtitle = stringResource(R.string.settings_keep_awake_wireless_debug_subtitle),
                            checked = keepAwakeOnWirelessDebugging,
                            onCheckedChange = onKeepAwakeOnWirelessDebuggingChange,
                        )
                    }
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }

    if (showIdleSleepDialog) {
        RadioChoiceDialog(
            title = stringResource(R.string.settings_idle_sleep),
            options = IDLE_SLEEP_OPTIONS,
            selected = idleSleepMinutes.toString(),
            onSelect = {
                it.toIntOrNull()?.let(onIdleSleepMinutesChange)
                showIdleSleepDialog = false
            },
            onDismiss = { showIdleSleepDialog = false },
            showCancelButton = true,
        )
    }

    val timePickerRequest = pendingTimePicker
    if (timePickerRequest != null) {
        AppTimePickerDialog(
            title = timePickerRequest.title,
            initialHour = timePickerRequest.initialHour,
            initialMinute = timePickerRequest.initialMinute,
            onConfirm = { hour, minute ->
                pendingTimePicker = null
                timePickerRequest.onPicked(hour, minute)
            },
            onDismiss = { pendingTimePicker = null },
        )
    }
}

@Composable
private fun SleepValueRow(
    title: String,
    value: String,
    monospaceValue: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            style =
                MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.sp,
                ),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style =
                MaterialTheme.typography.bodyMedium.copy(
                    fontSize = if (monospaceValue) 14.sp else 14.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = if (monospaceValue) FontFamily.Monospace else null,
                    fontFeatureSettings = if (monospaceValue) "tnum" else null,
                    letterSpacing = 0.sp,
                ),
            color =
                if (monospaceValue) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
        )
    }
}
