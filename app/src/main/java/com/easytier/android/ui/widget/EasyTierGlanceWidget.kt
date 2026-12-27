package com.easytier.android.ui.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.Switch
import androidx.glance.appwidget.SwitchDefaults
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R

class EasyTierGlanceWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode =
        SizeMode.Responsive(
            setOf(
                COMPACT_SIZE,
                ROW_SIZE,
                EXPANDED_SIZE,
            ),
        )

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val app = context.applicationContext as? EasyTierApp
        val snapshot =
            if (app != null) {
                readWidgetSnapshot(app)
            } else {
                WidgetSnapshot(
                    serviceActive = false,
                    status = WidgetStatus.NO_NETWORK,
                    activeNetworkCount = 0,
                    totalNetworkCount = 0,
                    networks = emptyList(),
                )
            }
        provideContent {
            EasyTierGlanceTheme {
                EasyTierWidgetContent(snapshot = snapshot)
            }
        }
    }

    companion object {
        internal val COMPACT_SIZE = DpSize(110.dp, 56.dp)
        internal val ROW_SIZE = DpSize(250.dp, 56.dp)
        internal val EXPANDED_SIZE = DpSize(250.dp, 180.dp)
    }
}

@Composable
internal fun EasyTierWidgetContent(snapshot: WidgetSnapshot) {
    val size = LocalSize.current
    when {
        size.height >= EasyTierGlanceWidget.EXPANDED_SIZE.height &&
            size.width >= EasyTierGlanceWidget.EXPANDED_SIZE.width -> {
            ExpandedCardWidget(snapshot = snapshot)
        }

        size.width >= EasyTierGlanceWidget.ROW_SIZE.width -> {
            RowWidget(snapshot = snapshot)
        }

        else -> {
            CompactWidget(snapshot = snapshot)
        }
    }
}

@Composable
private fun CompactWidget(snapshot: WidgetSnapshot) {
    val context = LocalContext.current
    val statusText = statusLabel(context, snapshot.status)
    val statusColor = statusTextColor(snapshot.status)
    val openAppCd = context.getString(R.string.widget_cd_open_app)

    Row(
        modifier =
            GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .cornerRadius(20.dp)
                .background(
                    imageProvider = ImageProvider(R.drawable.widget_bg_card),
                    contentScale = ContentScale.FillBounds,
                    colorFilter = ColorFilter.tint(WidgetSemanticColors.cardSurface),
                ).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier =
                GlanceModifier
                    .defaultWeight()
                    .clickable(actionStartActivity<MainActivity>())
                    .semantics { contentDescription = openAppCd },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = context.getString(R.string.widget_name),
                style =
                    TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                maxLines = 1,
            )
            Text(
                text = statusText,
                style =
                    TextStyle(
                        color = statusColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                maxLines = 1,
            )
        }
        Spacer(modifier = GlanceModifier.width(8.dp))
        GlobalPowerButton(
            serviceActive = snapshot.serviceActive,
            buttonSizeDp = 36,
            iconSizeDp = 18,
        )
    }
}

@Composable
private fun RowWidget(snapshot: WidgetSnapshot) {
    val context = LocalContext.current
    val statusText = statusLabel(context, snapshot.status)
    val summaryText =
        if (snapshot.totalNetworkCount > 0) {
            context.getString(
                R.string.widget_summary_networks,
                statusText,
                snapshot.activeNetworkCount,
                snapshot.totalNetworkCount,
            )
        } else {
            statusText
        }
    val statusColor = statusTextColor(snapshot.status)
    val openAppCd = context.getString(R.string.widget_cd_open_app)

    Row(
        modifier =
            GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .cornerRadius(20.dp)
                .background(
                    imageProvider = ImageProvider(R.drawable.widget_bg_card),
                    contentScale = ContentScale.FillBounds,
                    colorFilter = ColorFilter.tint(WidgetSemanticColors.cardSurface),
                ).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier =
                GlanceModifier
                    .defaultWeight()
                    .clickable(actionStartActivity<MainActivity>())
                    .semantics { contentDescription = openAppCd },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    GlanceModifier
                        .size(40.dp)
                        .background(
                            imageProvider = ImageProvider(R.drawable.widget_bg_circle),
                            contentScale = ContentScale.FillBounds,
                            colorFilter = ColorFilter.tint(WidgetSemanticColors.badgeSurface),
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_shield),
                    contentDescription = null,
                    modifier = GlanceModifier.size(22.dp),
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                )
            }
            Spacer(modifier = GlanceModifier.width(12.dp))
            Column(
                modifier = GlanceModifier.defaultWeight(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = context.getString(R.string.widget_name),
                    style =
                        TextStyle(
                            color = GlanceTheme.colors.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    maxLines = 1,
                )
                Text(
                    text = summaryText,
                    style =
                        TextStyle(
                            color = statusColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                    maxLines = 1,
                )
            }
        }
        Spacer(modifier = GlanceModifier.width(10.dp))
        GlobalPowerButton(
            serviceActive = snapshot.serviceActive,
            buttonSizeDp = 40,
            iconSizeDp = 20,
        )
    }
}

@Composable
private fun ExpandedCardWidget(snapshot: WidgetSnapshot) {
    val context = LocalContext.current
    val openAppCd = context.getString(R.string.widget_cd_open_app)

    Column(
        modifier =
            GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .cornerRadius(20.dp)
                .background(
                    imageProvider = ImageProvider(R.drawable.widget_bg_card),
                    contentScale = ContentScale.FillBounds,
                    colorFilter = ColorFilter.tint(WidgetSemanticColors.cardSurface),
                ).padding(14.dp),
    ) {
        // Header Row
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    GlanceModifier
                        .defaultWeight()
                        .clickable(actionStartActivity<MainActivity>())
                        .semantics { contentDescription = openAppCd },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        GlanceModifier
                            .size(42.dp)
                            .background(
                                imageProvider = ImageProvider(R.drawable.widget_bg_row),
                                contentScale = ContentScale.FillBounds,
                                colorFilter = ColorFilter.tint(WidgetSemanticColors.badgeSurface),
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_shield),
                        contentDescription = null,
                        modifier = GlanceModifier.size(22.dp),
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                    )
                }
                Spacer(modifier = GlanceModifier.width(10.dp))
                Text(
                    text = context.getString(R.string.widget_name),
                    style =
                        TextStyle(
                            color = GlanceTheme.colors.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    maxLines = 1,
                )
                Spacer(modifier = GlanceModifier.width(8.dp))
                StatusPill(status = snapshot.status)
            }
            Spacer(modifier = GlanceModifier.width(8.dp))
            GlobalPowerButton(
                serviceActive = snapshot.serviceActive,
                buttonSizeDp = 42,
                iconSizeDp = 20,
            )
        }

        Spacer(modifier = GlanceModifier.height(10.dp))

        // Subtle Horizontal Divider
        Box(
            modifier =
                GlanceModifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(WidgetSemanticColors.divider),
        ) {}

        Spacer(modifier = GlanceModifier.height(10.dp))

        if (snapshot.networks.isEmpty()) {
            EmptyNetworksPlaceholder()
        } else {
            LazyColumn(
                modifier = GlanceModifier.fillMaxSize(),
            ) {
                items(
                    items = snapshot.networks,
                    itemId = { item -> item.id.hashCode().toLong() and 0x7FFFFFFFL },
                ) { item ->
                    Column(modifier = GlanceModifier.fillMaxWidth()) {
                        NetworkRowItem(item = item)
                        Spacer(modifier = GlanceModifier.height(8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(status: WidgetStatus) {
    val context = LocalContext.current
    val pillBg =
        when (status) {
            WidgetStatus.RUNNING -> WidgetSemanticColors.successContainer
            WidgetStatus.STARTING, WidgetStatus.OFFLINE, WidgetStatus.SLEEPING -> WidgetSemanticColors.warningContainer
            WidgetStatus.OFF, WidgetStatus.NO_NETWORK -> WidgetSemanticColors.badgeSurface
        }
    val dotColor = statusTextColor(status)
    val labelColor =
        when (status) {
            WidgetStatus.RUNNING -> WidgetSemanticColors.onSuccessContainer
            WidgetStatus.STARTING, WidgetStatus.OFFLINE, WidgetStatus.SLEEPING -> WidgetSemanticColors.onWarningContainer
            WidgetStatus.OFF, WidgetStatus.NO_NETWORK -> WidgetSemanticColors.mutedText
        }

    Row(
        modifier =
            GlanceModifier
                .background(
                    imageProvider = ImageProvider(R.drawable.widget_bg_pill),
                    contentScale = ContentScale.FillBounds,
                    colorFilter = ColorFilter.tint(pillBg),
                ).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                GlanceModifier
                    .size(6.dp)
                    .background(
                        imageProvider = ImageProvider(R.drawable.widget_bg_circle),
                        contentScale = ContentScale.FillBounds,
                        colorFilter = ColorFilter.tint(dotColor),
                    ),
        ) {}
        Spacer(modifier = GlanceModifier.width(5.dp))
        Text(
            text = statusLabel(context, status),
            style =
                TextStyle(
                    color = labelColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                ),
            maxLines = 1,
        )
    }
}

@Composable
private fun GlobalPowerButton(
    serviceActive: Boolean,
    buttonSizeDp: Int,
    iconSizeDp: Int,
) {
    val context = LocalContext.current
    val bgColor =
        if (serviceActive) {
            GlanceTheme.colors.primary
        } else {
            WidgetSemanticColors.powerInactiveBg
        }
    val iconColor =
        if (serviceActive) {
            GlanceTheme.colors.onPrimary
        } else {
            WidgetSemanticColors.mutedText
        }
    val toggleCd =
        context.getString(
            if (serviceActive) {
                R.string.widget_cd_toggle_service_off
            } else {
                R.string.widget_cd_toggle_service_on
            },
        )

    Box(
        modifier =
            GlanceModifier
                .size(buttonSizeDp.dp)
                .background(
                    imageProvider = ImageProvider(R.drawable.widget_bg_circle),
                    contentScale = ContentScale.FillBounds,
                    colorFilter = ColorFilter.tint(bgColor),
                ).clickable(actionRunCallback<ToggleGlobalVpnAction>())
                .semantics { contentDescription = toggleCd },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_widget_power),
            contentDescription = null,
            modifier = GlanceModifier.size(iconSizeDp.dp),
            colorFilter = ColorFilter.tint(iconColor),
        )
    }
}

@Composable
private fun NetworkRowItem(item: WidgetNetworkItem) {
    val context = LocalContext.current
    val subtitle = networkSubtitle(context, item)
    val subtitleColor = networkSubtitleColor(item.status)
    val toggleCd = context.getString(R.string.widget_cd_toggle_network, item.name)

    Row(
        modifier =
            GlanceModifier
                .fillMaxWidth()
                .background(
                    imageProvider = ImageProvider(R.drawable.widget_bg_row),
                    contentScale = ContentScale.FillBounds,
                    colorFilter = ColorFilter.tint(WidgetSemanticColors.rowSurface),
                ).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier =
                GlanceModifier
                    .defaultWeight()
                    .clickable(actionStartActivity<MainActivity>()),
        ) {
            Text(
                text = item.name,
                style =
                    TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                maxLines = 1,
            )
            Text(
                text = subtitle,
                style =
                    TextStyle(
                        color = subtitleColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                maxLines = 1,
            )
        }
        Spacer(modifier = GlanceModifier.width(8.dp))
        Switch(
            checked = item.enabled,
            onCheckedChange =
                actionRunCallback<ToggleNetworkAction>(
                    actionParametersOf(ToggleNetworkAction.KEY_NETWORK_ID to item.id),
                ),
            modifier = GlanceModifier.semantics { contentDescription = toggleCd },
            colors =
                SwitchDefaults.colors(
                    checkedThumbColor = WidgetSemanticColors.switchCheckedThumb,
                    uncheckedThumbColor = WidgetSemanticColors.switchUncheckedThumb,
                    checkedTrackColor = WidgetSemanticColors.switchCheckedTrack,
                    uncheckedTrackColor = WidgetSemanticColors.switchUncheckedTrack,
                ),
        )
    }
}

@Composable
private fun EmptyNetworksPlaceholder() {
    val context = LocalContext.current
    Column(
        modifier =
            GlanceModifier
                .fillMaxSize()
                .clickable(actionStartActivity<MainActivity>())
                .padding(horizontal = 8.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = context.getString(R.string.widget_empty_title),
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
            maxLines = 1,
        )
        Spacer(modifier = GlanceModifier.height(4.dp))
        Text(
            text = context.getString(R.string.widget_empty_hint),
            style =
                TextStyle(
                    color = WidgetSemanticColors.mutedText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Normal,
                ),
            maxLines = 2,
        )
    }
}

private fun statusLabel(
    context: Context,
    status: WidgetStatus,
): String =
    context.getString(
        when (status) {
            WidgetStatus.RUNNING -> R.string.widget_status_running
            WidgetStatus.STARTING -> R.string.widget_status_starting
            WidgetStatus.OFFLINE -> R.string.widget_status_offline
            WidgetStatus.SLEEPING -> R.string.widget_status_sleeping
            WidgetStatus.NO_NETWORK -> R.string.widget_status_no_network
            WidgetStatus.OFF -> R.string.widget_status_off
        },
    )

private fun statusTextColor(status: WidgetStatus): ColorProvider =
    when (status) {
        WidgetStatus.RUNNING -> WidgetSemanticColors.success
        WidgetStatus.STARTING, WidgetStatus.OFFLINE, WidgetStatus.SLEEPING -> WidgetSemanticColors.warning
        WidgetStatus.OFF, WidgetStatus.NO_NETWORK -> WidgetSemanticColors.mutedText
    }

private fun networkSubtitle(
    context: Context,
    item: WidgetNetworkItem,
): String =
    when (item.status) {
        WidgetNetworkStatus.RUNNING -> {
            val runningText = context.getString(R.string.widget_status_running)
            val ip = item.virtualIp
            if (!ip.isNullOrBlank()) {
                context.getString(R.string.widget_network_running_with_ip, runningText, ip)
            } else {
                runningText
            }
        }

        WidgetNetworkStatus.STARTING -> {
            context.getString(R.string.widget_status_starting)
        }

        WidgetNetworkStatus.SLEEPING -> {
            context.getString(R.string.widget_status_sleeping)
        }

        WidgetNetworkStatus.ERROR -> {
            context.getString(R.string.widget_status_error)
        }

        WidgetNetworkStatus.OFF -> {
            context.getString(R.string.widget_status_off)
        }
    }

private fun networkSubtitleColor(status: WidgetNetworkStatus): ColorProvider =
    when (status) {
        WidgetNetworkStatus.RUNNING -> WidgetSemanticColors.success
        WidgetNetworkStatus.STARTING, WidgetNetworkStatus.SLEEPING -> WidgetSemanticColors.warning
        WidgetNetworkStatus.ERROR -> WidgetSemanticColors.error
        WidgetNetworkStatus.OFF -> WidgetSemanticColors.mutedText
    }
