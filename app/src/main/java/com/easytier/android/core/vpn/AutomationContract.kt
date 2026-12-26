package com.easytier.android.core.vpn

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * 外部自动化 Intent 契约（Tasker / MacroDroid / Samsung Modes and Routines）。
 */
object AutomationContract {
    const val ACTION_CONNECT = "com.easytier.android.action.CONNECT"
    const val ACTION_DISCONNECT = "com.easytier.android.action.DISCONNECT"
    const val ACTION_TOGGLE = "com.easytier.android.action.TOGGLE"
    const val ACTION_USE_EXIT_NODE = "com.easytier.android.action.USE_EXIT_NODE"

    const val EXTRA_NETWORK = "network"
    const val EXTRA_EXIT_NODE = "exit_node"
    const val EXTRA_ALLOW_LAN_ACCESS = "allow_lan_access"

    /** 网络名最大长度上限，拦截异常超长 extra。 */
    const val MAX_NETWORK_NAME_LENGTH = 128

    const val PERMISSION_SUFFIX = ".permission.CONTROL_VPN"

    fun controlVpnPermission(packageName: String): String = "$packageName$PERMISSION_SUFFIX"
}

/** 统一启用/禁用外部自动化导出组件（默认全部禁用，由设置项开关控制）。 */
object AutomationComponents {
    fun setEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        val state =
            if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
        val pm = context.packageManager
        pm.setComponentEnabledSetting(
            ComponentName(context, AutomationBroadcastReceiver::class.java),
            state,
            PackageManager.DONT_KILL_APP,
        )
        pm.setComponentEnabledSetting(
            ComponentName(context, AutomationTrampolineActivity::class.java),
            state,
            PackageManager.DONT_KILL_APP,
        )
    }
}
