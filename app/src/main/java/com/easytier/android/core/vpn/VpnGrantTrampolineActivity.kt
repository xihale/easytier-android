package com.easytier.android.core.vpn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 仅限应用内部使用的透明跳板 Activity（android:exported="false"）。
 *
 * 磁贴点击与 VPN 建立失败通知无法直接弹出系统 VPN 授权框，统一由此跳板承接：
 * 1. 已获 VPN 授权时直接启动已勾选网络的服务并结束自身；
 * 2. 未获授权时拉起系统 VPN 授权框，用户同意后自动启动服务，取消或完成后均立即 finish()。
 */
class VpnGrantTrampolineActivity : ComponentActivity() {
    /** 授权框结果：通过则自动启动服务，拒绝/取消则立即退场。 */
    private val vpnGrantLauncher =
        registerForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                startServiceAfterVpnGrant()
            } else {
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 配置变更重建时等待既有 ActivityResult 回调，不重复拉起授权框
        if (savedInstanceState != null) return

        val prepare = VpnService.prepare(this)
        if (prepare != null) {
            runCatching { vpnGrantLauncher.launch(prepare) }
                .onFailure { err ->
                    Log.e(TAG, "拉起系统 VPN 授权框失败", err)
                    finish()
                }
        } else {
            startServiceAfterVpnGrant()
        }
    }

    private fun startServiceAfterVpnGrant() {
        lifecycleScope.launch {
            try {
                val container = (application as? EasyTierApp)?.container ?: return@launch
                val allNetworks = container.networksRepository.networks.first()
                val targetName = intent?.getStringExtra(EXTRA_TARGET_NETWORK_NAME)
                val targets =
                    if (targetName != null) {
                        val matched = AutomationIntentHandler.validateTargetNetwork(targetName, allNetworks)
                        if (matched == null) return@launch
                        listOf(matched)
                    } else {
                        allNetworks.filter { it.enabled }
                    }
                container.vpnController.startService(targets).onFailure { err ->
                    Toast
                        .makeText(
                            applicationContext,
                            err.message ?: getString(R.string.editor_err_start_failed),
                            Toast.LENGTH_LONG,
                        ).show()
                }
            } finally {
                finish()
            }
        }
    }

    companion object {
        private const val TAG = "VpnGrantTrampoline"
        private const val EXTRA_TARGET_NETWORK_NAME = "com.easytier.android.internal.TARGET_NETWORK_NAME"

        fun createIntent(
            context: Context,
            targetNetworkName: String? = null,
        ): Intent =
            Intent(context, VpnGrantTrampolineActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .apply {
                    if (targetNetworkName != null) {
                        putExtra(EXTRA_TARGET_NETWORK_NAME, targetNetworkName)
                    }
                }
    }
}
