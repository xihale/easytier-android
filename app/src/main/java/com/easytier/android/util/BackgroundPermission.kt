package com.easytier.android.util

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 电池优化白名单状态（三态模型，统一设置页与 Clash 帮助页展示与行为）。 */
enum class BatteryExemptionStatus {
    /** 系统 API 确认已加入电池优化白名单。 */
    Whitelisted,

    /** 省电策略与标准 Doze API 不同步的机型（小米 / Redmi / POCO / 黑鲨），需在应用信息中手动确认。 */
    CustomRomManualVerify,

    /** 标准机型且未加入电池优化白名单。 */
    NotWhitelisted,
}

/** 系统权限设置页调起结果。 */
enum class SettingsLaunchResult {
    /** 成功调起系统主入口（如通知设置或忽略电池优化确认页）。 */
    LaunchedPrimary,

    /** 主入口不可解析或调起失败，已回退打开系统应用详情页。 */
    LaunchedFallback,

    /** 主入口与回退入口均不可解析或调起失败。 */
    Failed,
}

/**
 * 后台运行与通知权限工具（电池优化白名单 + 系统通知状态与跳转）。
 *
 * 仅引擎 / SOCKS5 模式没有系统 VPN 保护，进程完全依赖前台服务常驻；
 * 未加入电池优化白名单时进程可能被系统随时回收，SOCKS5 入口随之中断。
 */
object BackgroundPermission {
    /**
     * 检查当前应用是否可正常送达通知：
     * - Android 13+（API 33+）同时检查 `POST_NOTIFICATIONS` 运行时权限与系统通知总开关；
     * - Android 12 及以下检查 `NotificationManagerCompat.areNotificationsEnabled()`。
     */
    fun areNotificationsEnabled(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Boolean {
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            val granted =
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(false)
    }

    /** 在 IO 线程异步查询通知权限与系统通知开关状态，使用 applicationContext 避免泄漏。 */
    suspend fun areNotificationsEnabledAsync(
        context: Context,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Boolean {
        val appContext = context.applicationContext
        return withContext(dispatcher) {
            areNotificationsEnabled(appContext, sdkInt)
        }
    }

    /** 是否已加入电池优化白名单（后台常驻的第一道门）。 */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /** 在 IO 线程异步查询是否已加入电池优化白名单，避免在主线程触发 PowerManager Binder IPC。 */
    suspend fun isIgnoringBatteryOptimizationsAsync(
        context: Context,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): Boolean {
        val appContext = context.applicationContext
        return withContext(dispatcher) {
            isIgnoringBatteryOptimizations(appContext)
        }
    }

    /**
     * 判断是否为省电策略与 Android 标准 Doze 白名单不同步的机型（小米 / Redmi / POCO / 黑鲨）。
     * 这类机型上即使用户已设为「无限制」，系统 API 仍可能返回 false，因此仅提示一次。
     */
    fun hasCustomBatteryPolicy(
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
    ): Boolean {
        val id = "$manufacturer $brand".lowercase()
        return id.contains("xiaomi") ||
            id.contains("redmi") ||
            id.contains("poco") ||
            id.contains("blackshark")
    }

    /** 根据系统白名单查询结果与机型策略评估三态电池豁免状态。 */
    fun evaluateStatus(
        isIgnoringBatteryOptimizations: Boolean,
        hasCustomBatteryPolicy: Boolean = hasCustomBatteryPolicy(),
    ): BatteryExemptionStatus =
        when {
            isIgnoringBatteryOptimizations -> BatteryExemptionStatus.Whitelisted
            hasCustomBatteryPolicy -> BatteryExemptionStatus.CustomRomManualVerify
            else -> BatteryExemptionStatus.NotWhitelisted
        }

    /** 同步评估当前设备的三态电池豁免状态。 */
    fun batteryExemptionStatus(
        context: Context,
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
    ): BatteryExemptionStatus =
        evaluateStatus(
            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations(context),
            hasCustomBatteryPolicy = hasCustomBatteryPolicy(manufacturer, brand),
        )

    /** 在 IO 线程异步评估当前设备的三态电池豁免状态，使用 applicationContext 避免泄漏。 */
    suspend fun batteryExemptionStatusAsync(
        context: Context,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
    ): BatteryExemptionStatus {
        val whitelisted = isIgnoringBatteryOptimizationsAsync(context, dispatcher)
        return evaluateStatus(
            isIgnoringBatteryOptimizations = whitelisted,
            hasCustomBatteryPolicy = hasCustomBatteryPolicy(manufacturer, brand),
        )
    }

    /** 检查 Intent 是否有可处理的 Activity。 */
    fun canResolve(
        context: Context,
        intent: Intent,
    ): Boolean = runCatching { intent.resolveActivity(context.packageManager) != null }.getOrDefault(false)

    /**
     * 弹系统「忽略电池优化」确认框（需 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 权限声明）。
     * 不可解析或构建失败时返回 null，调用方应退回应用详情页。
     */
    fun requestIgnoreIntent(context: Context): Intent? =
        runCatching {
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                "package:${context.packageName}".toUri(),
            ).takeIf { canResolve(context, it) }
        }.getOrNull()

    /**
     * 打开系统应用通知设置页（Android 8+ 支持 `ACTION_APP_NOTIFICATION_SETTINGS`）。
     * 低版本或不可解析时返回 null，调用方应回退到应用详情页。
     */
    fun notificationSettingsIntent(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Intent? {
        if (sdkInt < Build.VERSION_CODES.O) return null
        return runCatching {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .takeIf { canResolve(context, it) }
        }.getOrNull()
    }

    /**
     * 安全调起系统通知设置：
     * 1. 优先尝试 `ACTION_APP_NOTIFICATION_SETTINGS`；
     * 2. 若不可解析或调起抛出异常，则自动回退 `ACTION_APPLICATION_DETAILS_SETTINGS`；
     * 3. 两者均不可解析或调起失败时返回 [SettingsLaunchResult.Failed]。
     */
    fun launchNotificationSettings(
        context: Context,
        launch: (Intent) -> Unit = { context.startActivity(it) },
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): SettingsLaunchResult {
        val primary = notificationSettingsIntent(context, sdkInt)
        if (primary != null && runCatching { launch(primary) }.isSuccess) {
            return SettingsLaunchResult.LaunchedPrimary
        }
        return if (launchAppDetailsSettings(context, launch)) {
            SettingsLaunchResult.LaunchedFallback
        } else {
            SettingsLaunchResult.Failed
        }
    }

    /** 通用应用详情页：国产 ROM（MIUI/HyperOS、ColorOS 等）的自启动 / 省电策略只能引导用户手动开。 */
    fun appDetailsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            "package:${context.packageName}".toUri(),
        )

    /**
     * 安全调起电池优化设置：
     * 1. 优先尝试 `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`；
     * 2. 若不可解析或调起抛出异常，则自动回退 `ACTION_APPLICATION_DETAILS_SETTINGS`；
     * 3. 两者均不可解析或调起失败时返回 [SettingsLaunchResult.Failed]。
     */
    fun launchBatteryOptimizationSettings(
        context: Context,
        launch: (Intent) -> Unit = { context.startActivity(it) },
    ): SettingsLaunchResult {
        val primary = requestIgnoreIntent(context)
        if (primary != null && runCatching { launch(primary) }.isSuccess) {
            return SettingsLaunchResult.LaunchedPrimary
        }
        return if (launchAppDetailsSettings(context, launch)) {
            SettingsLaunchResult.LaunchedFallback
        } else {
            SettingsLaunchResult.Failed
        }
    }

    /**
     * 按当前电池豁免状态安全调起对应系统设置页：
     * - [BatteryExemptionStatus.NotWhitelisted]：优先调起标准忽略电池优化确认页（失败时自动回退应用详情页）；
     * - [BatteryExemptionStatus.CustomRomManualVerify] / [BatteryExemptionStatus.Whitelisted]：
     *   直接打开系统应用详情页（自定义 ROM 需手动确认省电策略，已豁免时标准 Doze 请求会成为无操作）。
     */
    fun launchBatterySettingsForStatus(
        context: Context,
        status: BatteryExemptionStatus,
        launch: (Intent) -> Unit = { context.startActivity(it) },
    ): SettingsLaunchResult =
        when (status) {
            BatteryExemptionStatus.NotWhitelisted -> {
                launchBatteryOptimizationSettings(context, launch)
            }

            BatteryExemptionStatus.CustomRomManualVerify,
            BatteryExemptionStatus.Whitelisted,
            -> {
                if (launchAppDetailsSettings(context, launch)) {
                    SettingsLaunchResult.LaunchedPrimary
                } else {
                    SettingsLaunchResult.Failed
                }
            }
        }

    /** 安全调起系统应用详情页，检查 Activity 可解析性并捕获调起异常。 */
    fun launchAppDetailsSettings(
        context: Context,
        launch: (Intent) -> Unit = { context.startActivity(it) },
    ): Boolean {
        val intent = appDetailsIntent(context)
        if (!canResolve(context, intent)) return false
        return runCatching { launch(intent) }.isSuccess
    }
}
