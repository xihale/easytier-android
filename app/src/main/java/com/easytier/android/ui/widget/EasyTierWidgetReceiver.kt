package com.easytier.android.ui.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver

class EasyTierWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = EasyTierGlanceWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        EasyTierWidgetUpdater.ensureStarted(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        if (appWidgetIds.isNotEmpty()) {
            EasyTierWidgetUpdater.ensureStarted(context)
        }
    }

    override fun onDisabled(context: Context) {
        EasyTierWidgetUpdater.stop()
        super.onDisabled(context)
    }
}
