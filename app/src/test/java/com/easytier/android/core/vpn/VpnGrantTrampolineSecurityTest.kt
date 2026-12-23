package com.easytier.android.core.vpn

import androidx.activity.ComponentActivity
import com.easytier.android.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 安全回归测试（CWE-926）：
 * 验证 VPN 授权与自动启动跳板已隔离到非导出组件 [VpnGrantTrampolineActivity]，
 * 且导出的 [MainActivity] 不再接收外部 Intent 的 EXTRA_REQUEST_VPN_AND_START 触发 VPN 启动。
 */
class VpnGrantTrampolineSecurityTest {
    private fun loadManifestActivities(): Map<String, Element> {
        val manifestFile =
            listOf(
                File("src/main/AndroidManifest.xml"),
                File("app/src/main/AndroidManifest.xml"),
            ).firstOrNull { it.isFile }
                ?: error("AndroidManifest.xml not found from working dir: ${File(".").absolutePath}")

        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }
        val doc = factory.newDocumentBuilder().parse(manifestFile)
        val nodes = doc.getElementsByTagName("activity")
        val activities = mutableMapOf<String, Element>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            val name = el.getAttributeNS(ANDROID_NS, "name")
            activities[name] = el
        }
        return activities
    }

    @Test
    fun trampolineActivityIsDeclaredNonExportedWithoutIntentFilters() {
        val activities = loadManifestActivities()
        val trampoline = activities[".core.vpn.VpnGrantTrampolineActivity"]
        assertNotNull(
            "VpnGrantTrampolineActivity must be declared in AndroidManifest.xml",
            trampoline,
        )
        assertEquals(
            "VpnGrantTrampolineActivity must not be exported",
            "false",
            trampoline!!.getAttributeNS(ANDROID_NS, "exported"),
        )
        assertEquals(
            "VpnGrantTrampolineActivity should be excluded from Recents",
            "true",
            trampoline.getAttributeNS(ANDROID_NS, "excludeFromRecents"),
        )
        assertEquals(
            "VpnGrantTrampolineActivity must not declare intent-filters",
            0,
            trampoline.getElementsByTagName("intent-filter").length,
        )
    }

    @Test
    fun mainActivityRemainsExportedLauncherWithoutVpnStartExtra() {
        val activities = loadManifestActivities()
        val main = activities[".MainActivity"]
        assertNotNull("MainActivity must be declared in AndroidManifest.xml", main)
        assertEquals(
            "MainActivity remains exported as launcher/QS_TILE_PREFERENCES activity",
            "true",
            main!!.getAttributeNS(ANDROID_NS, "exported"),
        )

        val fieldNames =
            MainActivity::class.java.declaredFields
                .map { it.name }
                .toSet()
        assertFalse(
            "MainActivity must not define EXTRA_REQUEST_VPN_AND_START",
            "EXTRA_REQUEST_VPN_AND_START" in fieldNames,
        )

        val methodNames =
            MainActivity::class.java.declaredMethods
                .map { it.name }
                .toSet()
        assertFalse(
            "MainActivity must not declare handleVpnIntent",
            "handleVpnIntent" in methodNames,
        )
        assertFalse(
            "MainActivity must not declare startServiceAfterVpnGrant",
            "startServiceAfterVpnGrant" in methodNames,
        )
        assertFalse(
            "MainActivity must not override onNewIntent for VPN start triggers",
            "onNewIntent" in methodNames,
        )
    }

    @Test
    fun trampolineExtendsComponentActivity() {
        assertTrue(
            "VpnGrantTrampolineActivity should extend ComponentActivity",
            ComponentActivity::class.java.isAssignableFrom(VpnGrantTrampolineActivity::class.java),
        )
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
