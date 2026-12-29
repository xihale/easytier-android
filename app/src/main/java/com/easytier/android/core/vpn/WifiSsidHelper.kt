package com.easytier.android.core.vpn

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.easytier.android.util.runIgnoringExceptions

/** Wi-Fi SSID 就绪状态（仅用于向 Android 读取当前 Wi-Fi SSID，不采集 GPS）。 */
internal enum class WifiLocationPermissionState {
    /** 未授予精确定位权限（降级为仅传输层模式）。 */
    DENIED,

    /** 系统定位服务已关闭（无法读取 Wi-Fi SSID，降级为仅传输层模式）。 */
    LOCATION_SERVICES_OFF,

    /** 仅授予前台定位权限（Android 10+ 后台读取 SSID 需始终允许）。 */
    FOREGROUND_ONLY,

    /** 已授予所需定位权限且系统定位服务已开启（Android 10+ 含后台定位，Android 9 及以下含精确定位）。 */
    GRANTED,
    ;

    /** 是否已具备后台自动隧道完整读取 Wi-Fi SSID 的条件。 */
    val isReady: Boolean
        get() = this == GRANTED

    /** 是否可在前台设置页读取当前 Wi-Fi SSID（需精确定位权限且系统定位服务开启）。 */
    val canReadInForeground: Boolean
        get() = this == GRANTED || this == FOREGROUND_ONLY
}

/**
 * Wi-Fi SSID 读取与定位就绪状态检查工具。
 *
 * 隐私约束：绝不请求 GPS/FusedLocation 位置更新，绝不向日志或外部服务器输出 SSID。
 */
internal object WifiSsidHelper {
    fun isLocationServicesEnabled(context: Context): Boolean =
        runCatching {
            val targetContext = context.applicationContext ?: context
            val locationManager =
                targetContext.getSystemService(LocationManager::class.java) ?: return false
            LocationManagerCompat.isLocationEnabled(locationManager)
        }.getOrDefault(false)

    fun permissionState(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
        isLocationEnabled: (Context) -> Boolean = ::isLocationServicesEnabled,
    ): WifiLocationPermissionState {
        if (!hasFineLocationPermission(context)) return WifiLocationPermissionState.DENIED
        if (!isLocationEnabled(context)) return WifiLocationPermissionState.LOCATION_SERVICES_OFF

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
     * 未授予精确定位权限或系统定位服务已关闭时直接返回 `null`。
     */
    fun readCurrentWifiSsid(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
        isLocationEnabled: (Context) -> Boolean = ::isLocationServicesEnabled,
    ): String? {
        if (!hasFineLocationPermission(context) || !isLocationEnabled(context)) return null
        val appContext = context.applicationContext ?: context

        if (sdkInt >= Build.VERSION_CODES.S) {
            val cm = appContext.getSystemService(ConnectivityManager::class.java)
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
        val wifiManager = appContext.getSystemService(WifiManager::class.java) ?: return null
        return runCatching {
            @Suppress("DEPRECATION")
            normalizeWifiSsid(wifiManager.connectionInfo?.ssid)
        }.getOrNull()
    }

    /**
     * 前台按需读取当前活跃网络快照（用于自动隧道未开启时的设置页回退展示）。
     * 仅检查 `ConnectivityManager` 能力并在具备前台定位就绪条件时读取 Wi-Fi SSID，
     * 绝不请求 GPS 更新，也绝不记录或输出原始 SSID。
     */
    fun readCurrentNetworkState(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
        isLocationEnabled: (Context) -> Boolean = ::isLocationServicesEnabled,
    ): AutoTunnelNetworkState {
        val permState = permissionState(context, sdkInt = sdkInt, isLocationEnabled = isLocationEnabled)
        val appContext = context.applicationContext ?: context
        val cm =
            appContext.getSystemService(ConnectivityManager::class.java)
                ?: return AutoTunnelNetworkState(
                    transport = NetworkTransport.NONE,
                    locationPermissionGranted = permState.isReady,
                )

        return runCatching {
            val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (activeCaps == null) {
                return@runCatching AutoTunnelNetworkState(
                    transport = NetworkTransport.NONE,
                    locationPermissionGranted = permState.isReady,
                )
            }

            val otherVpnActive = activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            val resolvedCaps =
                if (otherVpnActive && resolveTransport(activeCaps) == NetworkTransport.OTHER) {
                    findPrimaryPhysicalCapabilities(cm) ?: activeCaps
                } else {
                    activeCaps
                }

            val transport = resolveTransport(resolvedCaps)
            val wifiSsid =
                if (transport == NetworkTransport.WIFI && permState.canReadInForeground) {
                    extractSsidFromCapabilities(resolvedCaps, sdkInt)
                        ?: readCurrentWifiSsid(context, sdkInt = sdkInt, isLocationEnabled = isLocationEnabled)
                } else {
                    null
                }

            AutoTunnelNetworkState(
                transport = transport,
                wifiSsid = wifiSsid,
                hasInternet = resolvedCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                hasValidatedInternet = resolvedCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                isCaptivePortal = resolvedCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
                otherVpnActive = otherVpnActive,
                locationPermissionGranted = permState.isReady,
            )
        }.getOrElse {
            AutoTunnelNetworkState(
                transport = NetworkTransport.NONE,
                locationPermissionGranted = permState.isReady,
            )
        }
    }

    private fun resolveTransport(caps: NetworkCapabilities): NetworkTransport =
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
            else -> NetworkTransport.OTHER
        }

    private fun findPrimaryPhysicalCapabilities(cm: ConnectivityManager): NetworkCapabilities? {
        @Suppress("DEPRECATION")
        val physicalCaps =
            cm.allNetworks.mapNotNull { network ->
                val caps = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
                caps
            }
        return physicalCaps.firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) }
            ?: physicalCaps.firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
            ?: physicalCaps.firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) }
            ?: physicalCaps.firstOrNull()
    }
}
