package com.easytier.android.ui.screens.settings

import android.app.TimePickerDialog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.R
import com.easytier.android.core.vpn.formatMinutesOfDay
import com.easytier.android.ui.components.AppCard
import com.easytier.android.ui.components.CardDivider
import com.easytier.android.ui.components.ChoiceRow
import com.easytier.android.ui.components.SectionHeader
import com.easytier.android.ui.components.SwitchRow

private val IDLE_SLEEP_OPTIONS = listOf(
    "0" to R.string.idle_sleep_off,
    "5" to R.string.sleep_delay_5m,
    "10" to R.string.sleep_delay_10m,
    "15" to R.string.sleep_delay_15m,
    "30" to R.string.idle_sleep_30m,
    "60" to R.string.idle_sleep_60m,
)

/** 休眠设置页：配置无流量自动休眠时长、充电策略与可选生效时段。 */
@Composable
fun SleepSettingsScreen(onBack: () -> Unit) {
    val vm: SettingsViewModel = viewModel()
    val s by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var showIdleSleepDialog by remember { mutableStateOf(false) }

    val idleSleepLabel = IDLE_SLEEP_OPTIONS
        .firstOrNull { it.first == s.idleSleepMinutes.toString() }
        ?.let { stringResource(it.second) }
        ?: stringResource(R.string.sleep_delay_generic, s.idleSleepMinutes)
    val scheduleStartLabel = formatMinutesOfDay(s.sleepScheduleStartMinutes)
    val scheduleEndLabel = formatMinutesOfDay(s.sleepScheduleEndMinutes)
    val enabled = s.idleSleepMinutes > 0

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
                }
                Text(
                    stringResource(R.string.settings_sleep_entry),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.sleep_section_rules),
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            AppCard {
                Column {
                    ChoiceRow(
                        title = stringResource(R.string.settings_idle_sleep),
                        value = idleSleepLabel,
                        onClick = { showIdleSleepDialog = true },
                    )
                    AnimatedVisibility(
                        visible = enabled,
                        enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(160)),
                        exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) + fadeOut(tween(100)),
                    ) {
                        Column {
                            CardDivider()
                            SwitchRow(
                                title = stringResource(R.string.settings_keep_awake_charging),
                                checked = s.keepAwakeWhileCharging,
                                onCheckedChange = { vm.setKeepAwakeWhileCharging(it) },
                            )
                            CardDivider()
                            SwitchRow(
                                title = stringResource(R.string.settings_keep_awake_wireless_debug),
                                subtitle = stringResource(R.string.settings_keep_awake_wireless_debug_subtitle),
                                checked = s.keepAwakeOnWirelessDebugging,
                                onCheckedChange = { vm.setKeepAwakeOnWirelessDebugging(it) },
                            )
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
                    SectionHeader(
                        title = stringResource(R.string.sleep_section_window),
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    AppCard {
                        Column {
                            SwitchRow(
                                title = stringResource(R.string.settings_sleep_schedule),
                                subtitle = if (s.sleepScheduleEnabled) {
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
                                    CardDivider()
                                    ChoiceRow(
                                        title = stringResource(R.string.settings_sleep_schedule_start),
                                        value = scheduleStartLabel,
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
                                    CardDivider()
                                    ChoiceRow(
                                        title = stringResource(R.string.settings_sleep_schedule_end),
                                        value = scheduleEndLabel,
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
            }

            Spacer(Modifier.height(32.dp))
        }
    }

    if (showIdleSleepDialog) {
        SleepChoiceDialog(
            title = stringResource(R.string.settings_idle_sleep),
            options = IDLE_SLEEP_OPTIONS,
            selected = s.idleSleepMinutes.toString(),
            onSelect = {
                it.toIntOrNull()?.let { mins -> vm.setIdleSleepMinutes(mins) }
                showIdleSleepDialog = false
            },
            onDismiss = { showIdleSleepDialog = false },
        )
    }
}

@Composable
private fun SleepChoiceDialog(
    title: String,
    options: List<Pair<String, Int>>,
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (value, labelRes) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = value == selected,
                                onClick = { onSelect(value) },
                                role = Role.RadioButton,
                            )
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == selected, onClick = null)
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
