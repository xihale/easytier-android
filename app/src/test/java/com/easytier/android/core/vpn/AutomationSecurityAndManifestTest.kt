package com.easytier.android.core.vpn

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutomationSecurityAndManifestTest {
    private fun loadManifest(): Document {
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
        return factory.newDocumentBuilder().parse(manifestFile)
    }

    private fun findByName(
        doc: Document,
        tagName: String,
        androidName: String,
    ): Element? {
        val nodes = doc.getElementsByTagName(tagName)
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            if (el.getAttributeNS(ANDROID_NS, "name") == androidName) {
                return el
            }
        }
        return null
    }

    private fun intentFilterActions(component: Element): Set<String> {
        val actions = mutableSetOf<String>()
        val nodes = component.getElementsByTagName("action")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            actions.add(el.getAttributeNS(ANDROID_NS, "name"))
        }
        return actions
    }

    @Test
    fun manifestDeclaresDangerousControlVpnPermission() {
        val doc = loadManifest()
        val perm = findByName(doc, "permission", EXPECTED_PERMISSION)
        assertNotNull("CONTROL_VPN permission must be declared", perm)
        assertEquals(
            "CONTROL_VPN must have dangerous protectionLevel",
            "dangerous",
            perm!!.getAttributeNS(ANDROID_NS, "protectionLevel"),
        )
    }

    @Test
    fun automationBroadcastReceiverIsDisabledByDefaultAndPermissionGated() {
        val doc = loadManifest()
        val receiver = findByName(doc, "receiver", ".core.vpn.AutomationBroadcastReceiver")
        assertNotNull("AutomationBroadcastReceiver must be declared", receiver)
        assertEquals("false", receiver!!.getAttributeNS(ANDROID_NS, "enabled"))
        assertEquals("true", receiver.getAttributeNS(ANDROID_NS, "exported"))
        assertEquals(EXPECTED_PERMISSION, receiver.getAttributeNS(ANDROID_NS, "permission"))
        assertEquals(
            setOf(
                AutomationContract.ACTION_CONNECT,
                AutomationContract.ACTION_DISCONNECT,
                AutomationContract.ACTION_TOGGLE,
                AutomationContract.ACTION_USE_EXIT_NODE,
            ),
            intentFilterActions(receiver),
        )
    }

    @Test
    fun automationTrampolineActivityIsDisabledTransparentAndPermissionGated() {
        val doc = loadManifest()
        val activity = findByName(doc, "activity", ".core.vpn.AutomationTrampolineActivity")
        assertNotNull("AutomationTrampolineActivity must be declared", activity)
        assertEquals("false", activity!!.getAttributeNS(ANDROID_NS, "enabled"))
        assertEquals("true", activity.getAttributeNS(ANDROID_NS, "exported"))
        assertEquals("true", activity.getAttributeNS(ANDROID_NS, "excludeFromRecents"))
        assertEquals("@style/Theme.EasyTier.Trampoline", activity.getAttributeNS(ANDROID_NS, "theme"))
        assertEquals(EXPECTED_PERMISSION, activity.getAttributeNS(ANDROID_NS, "permission"))
        assertEquals(
            setOf(
                AutomationContract.ACTION_CONNECT,
                AutomationContract.ACTION_DISCONNECT,
                AutomationContract.ACTION_TOGGLE,
                AutomationContract.ACTION_USE_EXIT_NODE,
            ),
            intentFilterActions(activity),
        )
        assertTrue(
            "AutomationTrampolineActivity should extend ComponentActivity",
            ComponentActivity::class.java.isAssignableFrom(AutomationTrampolineActivity::class.java),
        )
    }

    @Test
    fun internalVpnComponentsRemainNonExported() {
        val doc = loadManifest()
        val grantTrampoline = findByName(doc, "activity", ".core.vpn.VpnGrantTrampolineActivity")
        val vpnService = findByName(doc, "service", ".core.vpn.EasyTierVpnService")
        val fgService = findByName(doc, "service", ".core.vpn.EasyTierForegroundService")

        assertEquals("false", grantTrampoline?.getAttributeNS(ANDROID_NS, "exported"))
        assertEquals("false", vpnService?.getAttributeNS(ANDROID_NS, "exported"))
        assertEquals("false", fgService?.getAttributeNS(ANDROID_NS, "exported"))
    }

    @Test
    fun automationComponentsToggleUpdatesBothComponentStates() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val receiverComponent = ComponentName(context, AutomationBroadcastReceiver::class.java)
        val activityComponent = ComponentName(context, AutomationTrampolineActivity::class.java)

        AutomationComponents.setEnabled(context, true)
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            pm.getComponentEnabledSetting(receiverComponent),
        )
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            pm.getComponentEnabledSetting(activityComponent),
        )

        AutomationComponents.setEnabled(context, false)
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            pm.getComponentEnabledSetting(receiverComponent),
        )
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            pm.getComponentEnabledSetting(activityComponent),
        )
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private const val EXPECTED_PERMISSION = "\${applicationId}.permission.CONTROL_VPN"
    }
}
