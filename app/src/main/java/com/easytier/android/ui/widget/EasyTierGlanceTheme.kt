package com.easytier.android.ui.widget

import androidx.compose.runtime.Composable
import androidx.glance.GlanceTheme
import androidx.glance.color.ColorProvider
import androidx.glance.material3.ColorProviders
import com.easytier.android.ui.theme.DarkColors
import com.easytier.android.ui.theme.ErrorC
import com.easytier.android.ui.theme.ErrorDark
import com.easytier.android.ui.theme.LightColors
import com.easytier.android.ui.theme.OnPrimary
import com.easytier.android.ui.theme.OnPrimaryDark
import com.easytier.android.ui.theme.OnStatusSuccessContainer
import com.easytier.android.ui.theme.OnStatusSuccessContainerDark
import com.easytier.android.ui.theme.OnStatusWarningContainer
import com.easytier.android.ui.theme.OnStatusWarningContainerDark
import com.easytier.android.ui.theme.OnSurfaceVariant
import com.easytier.android.ui.theme.OnSurfaceVariantDark
import com.easytier.android.ui.theme.OutlineVariant
import com.easytier.android.ui.theme.OutlineVariantDark
import com.easytier.android.ui.theme.Primary
import com.easytier.android.ui.theme.PrimaryDark
import com.easytier.android.ui.theme.StatusSuccess
import com.easytier.android.ui.theme.StatusSuccessContainer
import com.easytier.android.ui.theme.StatusSuccessContainerDark
import com.easytier.android.ui.theme.StatusSuccessDark
import com.easytier.android.ui.theme.StatusWarning
import com.easytier.android.ui.theme.StatusWarningContainer
import com.easytier.android.ui.theme.StatusWarningContainerDark
import com.easytier.android.ui.theme.StatusWarningDark
import com.easytier.android.ui.theme.SurfaceContainer
import com.easytier.android.ui.theme.SurfaceContainerDark
import com.easytier.android.ui.theme.SurfaceContainerHighest
import com.easytier.android.ui.theme.SurfaceContainerHighestDark
import com.easytier.android.ui.theme.SurfaceContainerLow
import com.easytier.android.ui.theme.SurfaceContainerLowDark
import com.easytier.android.ui.theme.SurfaceContainerLowest
import com.easytier.android.ui.theme.SurfaceContainerLowestDark
import com.easytier.android.ui.theme.SwitchUncheckedTrack
import com.easytier.android.ui.theme.SwitchUncheckedTrackDark

internal val EasyTierGlanceColorProviders =
    ColorProviders(
        light = LightColors,
        dark = DarkColors,
    )

internal object WidgetSemanticColors {
    val cardSurface = ColorProvider(day = SurfaceContainerLowest, night = SurfaceContainerLowestDark)
    val rowSurface = ColorProvider(day = SurfaceContainerLow, night = SurfaceContainerLowDark)
    val badgeSurface = ColorProvider(day = SurfaceContainer, night = SurfaceContainerDark)
    val powerInactiveBg = ColorProvider(day = SurfaceContainerHighest, night = SurfaceContainerHighestDark)
    val divider = ColorProvider(day = OutlineVariant, night = OutlineVariantDark)

    val success = ColorProvider(day = StatusSuccess, night = StatusSuccessDark)
    val successContainer = ColorProvider(day = StatusSuccessContainer, night = StatusSuccessContainerDark)
    val onSuccessContainer = ColorProvider(day = OnStatusSuccessContainer, night = OnStatusSuccessContainerDark)

    val warning = ColorProvider(day = StatusWarning, night = StatusWarningDark)
    val warningContainer = ColorProvider(day = StatusWarningContainer, night = StatusWarningContainerDark)
    val onWarningContainer = ColorProvider(day = OnStatusWarningContainer, night = OnStatusWarningContainerDark)

    val error = ColorProvider(day = ErrorC, night = ErrorDark)
    val mutedText = ColorProvider(day = OnSurfaceVariant, night = OnSurfaceVariantDark)

    val switchCheckedTrack = ColorProvider(day = Primary, night = PrimaryDark)
    val switchCheckedThumb = ColorProvider(day = OnPrimary, night = OnPrimaryDark)
    val switchUncheckedTrack = ColorProvider(day = SwitchUncheckedTrack, night = SwitchUncheckedTrackDark)
    val switchUncheckedThumb = ColorProvider(day = SurfaceContainerLowest, night = SurfaceContainerLowestDark)
}

@Composable
internal fun EasyTierGlanceTheme(content: @Composable () -> Unit) {
    GlanceTheme(
        colors = EasyTierGlanceColorProviders,
        content = content,
    )
}
