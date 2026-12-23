package com.easytier.android.ui.screens.settings

import android.app.TimePickerDialog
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.R
import com.easytier.android.core.vpn.formatMinutesOfDay
import com.easytier.android.ui.components.BackTopBar
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.RadioChoiceDialog
import com.easytier.android.ui.components.SettingsSectionLabel
import com.easytier.android.ui.components.SwitchRow

private val IDLE_SLEEP_OPTIONS =
    listOf(
        "0" to R.string.idle_sleep_off,
        "5" to R.string.sleep_delay_5m,
        "10" to R.string.sleep_delay_10m,
        "15" to R.string.sleep_delay_15m,
        "30" to R.string.idle_sleep_30m,
        "60" to R.string.idle_sleep_60m,
    )

/** 休眠设置页：配置无流量自动休眠时长、生效时段与豁免条件。 */
@Composable
fun SleepSettingsScreen(onBack: () -> Unit) {
    val vm: SettingsViewModel = viewModel()
    val s by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var showIdleSleepDialog by remember { mutableStateOf(false) }

    val idleSleepLabel =
        IDLE_SLEEP_OPTIONS
            .firstOrNull { it.first == s.idleSleepMinutes.toString() }
            ?.let { stringResource(it.second) }
            ?: stringResource(R.string.sleep_delay_generic, s.idleSleepMinutes)
    val scheduleStartLabel = formatMinutesOfDay(s.sleepScheduleStartMinutes)
    val scheduleEndLabel = formatMinutesOfDay(s.sleepScheduleEndMinutes)
    val enabled = s.idleSleepMinutes > 0

    Scaffold(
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
                                if (s.sleepScheduleEnabled) {
                                    stringResource(
                                        R.string.settings_sleep_schedule_on_subtitle,
                                        scheduleStartLabel,
                                        scheduleEndLabel,
                                    )
                                } else {
                                    stringResource(R.string.settings_sleep_schedule_off_subtitle)
                                },
                            checked = s.sleepScheduleEnabled,
                            onCheckedChange = { vm.setSleepScheduleEnabled(it) },
                        )
                        AnimatedVisibility(
                            visible = s.sleepScheduleEnabled,
                            enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(160)),
                            exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) + fadeOut(tween(100)),
                        ) {
                            Column {
                                SleepValueRow(
                                    title = stringResource(R.string.settings_sleep_schedule_start),
                                    value = scheduleStartLabel,
                                    monospaceValue = true,
                                    onClick = {
                                        TimePickerDialog(
                                            context,
                                            { _, hour, minute ->
                                                vm.setSleepScheduleWindow(
                                                    hour * 60 + minute,
                                                    s.sleepScheduleEndMinutes,
                                                )
                                            },
                                            s.sleepScheduleStartMinutes / 60,
                                            s.sleepScheduleStartMinutes % 60,
                                            true,
                                        ).show()
                                    },
                                )
                                SleepValueRow(
                                    title = stringResource(R.string.settings_sleep_schedule_end),
                                    value = scheduleEndLabel,
                                    monospaceValue = true,
                                    onClick = {
                                        TimePickerDialog(
                                            context,
                                            { _, hour, minute ->
                                                vm.setSleepScheduleWindow(
                                                    s.sleepScheduleStartMinutes,
                                                    hour * 60 + minute,
                                                )
                                            },
                                            s.sleepScheduleEndMinutes / 60,
                                            s.sleepScheduleEndMinutes % 60,
                                            true,
                                        ).show()
                                    },
                                )
                            }
                        }
                    }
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
                            checked = s.keepAwakeWhileCharging,
                            onCheckedChange = { vm.setKeepAwakeWhileCharging(it) },
                        )
                        SwitchRow(
                            title = stringResource(R.string.settings_keep_awake_wireless_debug),
                            subtitle = stringResource(R.string.settings_keep_awake_wireless_debug_subtitle),
                            checked = s.keepAwakeOnWirelessDebugging,
                            onCheckedChange = { vm.setKeepAwakeOnWirelessDebugging(it) },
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
            selected = s.idleSleepMinutes.toString(),
            onSelect = {
                it.toIntOrNull()?.let { mins -> vm.setIdleSleepMinutes(mins) }
                showIdleSleepDialog = false
            },
            onDismiss = { showIdleSleepDialog = false },
            showCancelButton = true,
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
