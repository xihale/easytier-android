package com.easytier.android.core.vpn

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.easytier.android.util.runIgnoringExceptions

/** 位置权限状态（仅用于向 Android 读取当前 Wi-Fi SSID，不采集 GPS）。 */
internal enum class WifiLocationPermissionState {
    /** 未授予精确定位权限（降级为仅传输层模式）。 */
    DENIED,

    /** 仅授予前台定位权限（Android 10+ 后台读取 SSID 需始终允许）。 */
    FOREGROUND_ONLY,

    /** 已授予所需定位权限（Android 10+ 含后台定位，Android 9 及以下含精确定位）。 */
    GRANTED,
}

/**
 * Wi-Fi SSID 读取与定位权限检查工具。
 *
 * 隐私约束：绝不请求 GPS/FusedLocation 位置更新，绝不向日志或外部服务器输出 SSID。
 */
internal object WifiSsidHelper {
    fun permissionState(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): WifiLocationPermissionState {
        val fineGranted =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted) return WifiLocationPermissionState.DENIED

        if (sdkInt >= Build.VERSION_CODES.Q) {
            val bgGranted =
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_BACKGROUND_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED
            return if (bgGranted) {
                WifiLocationPermissionState.GRANTED
            } else {
                WifiLocationPermissionState.FOREGROUND_ONLY
            }
        }
        return WifiLocationPermissionState.GRANTED
    }

    fun hasFineLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

    /** 从 Android 12+ [NetworkCapabilities.getTransportInfo] 中提取并规范化 Wi-Fi SSID。 */
    fun extractSsidFromCapabilities(
        capabilities: NetworkCapabilities?,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): String? {
        if (capabilities == null) return null
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || sdkInt < Build.VERSION_CODES.Q) return null
        val wifiInfo = capabilities.transportInfo as? WifiInfo ?: return null
        return normalizeWifiSsid(wifiInfo.ssid)
    }

    /**
     * 按需读取当前连接的 Wi-Fi SSID（优先 Android 12+ `ConnectivityManager` + `WifiInfo`，
     * 兼容旧版本回退到 `WifiManager.connectionInfo`）。
     * 未授予精确定位权限时直接返回 `null`。
     */
    fun readCurrentWifiSsid(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): String? {
        if (!hasFineLocationPermission(context)) return null
        val appContext = context.applicationContext

        if (sdkInt >= Build.VERSION_CODES.S) {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                runIgnoringExceptions {
                    val active = cm.activeNetwork
                    val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
                    extractSsidFromCapabilities(activeCaps, sdkInt)?.let { return it }

                    @Suppress("DEPRECATION")
                    for (network in cm.allNetworks) {
                        val caps = cm.getNetworkCapabilities(network) ?: continue
                        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
                        extractSsidFromCapabilities(caps, sdkInt)?.let { return it }
                    }
                }
            }
        }

        // Android 11 及以下或 transportInfo 为空时回退至 WifiManager
        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        return runCatching {
            @Suppress("DEPRECATION")
            normalizeWifiSsid(wifiManager.connectionInfo?.ssid)
        }.getOrNull()
    }
}
