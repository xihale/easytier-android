package com.easytier.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class TvLeanbackManifestTest {
    private fun loadXml(relativePath: String): Document {
        val file =
            listOf(
                File(relativePath),
                File("app/$relativePath"),
            ).firstOrNull { it.isFile }
                ?: error("$relativePath not found from working dir: ${File(".").absolutePath}")

        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }
        return factory.newDocumentBuilder().parse(file)
    }

    @Test
    fun manifestDeclaresOptionalLeanbackAndTouchscreenFeatures() {
        val doc = loadXml("src/main/AndroidManifest.xml")
        val features = doc.getElementsByTagName("uses-feature")
        val featureRequiredMap = mutableMapOf<String, String>()
        for (i in 0 until features.length) {
            val elem = features.item(i) as Element
            val name = elem.getAttributeNS(ANDROID_NS, "name")
            val required = elem.getAttributeNS(ANDROID_NS, "required")
            if (name.isNotEmpty()) {
                featureRequiredMap[name] = required
            }
        }

        assertEquals(
            "android.software.leanback must be declared with android:required=\"false\"",
            "false",
            featureRequiredMap["android.software.leanback"],
        )
        assertEquals(
            "android.hardware.touchscreen must be declared with android:required=\"false\"",
            "false",
            featureRequiredMap["android.hardware.touchscreen"],
        )
    }

    @Test
    fun manifestDeclaresTvBannerAndLeanbackLauncherOnMainActivity() {
        val doc = loadXml("src/main/AndroidManifest.xml")
        val application = doc.getElementsByTagName("application").item(0) as? Element
        assertNotNull("<application> element must be declared", application)
        assertEquals(
            "android:banner must reference @drawable/tv_banner",
            "@drawable/tv_banner",
            application!!.getAttributeNS(ANDROID_NS, "banner"),
        )

        val activities = doc.getElementsByTagName("activity")
        var mainActivity: Element? = null
        for (i in 0 until activities.length) {
            val activity = activities.item(i) as Element
            if (activity.getAttributeNS(ANDROID_NS, "name") == ".MainActivity") {
                mainActivity = activity
                break
            }
        }
        assertNotNull(".MainActivity must be declared in AndroidManifest.xml", mainActivity)

        val intentFilters = mainActivity!!.getElementsByTagName("intent-filter")
        var foundMainWithLeanback = false
        for (i in 0 until intentFilters.length) {
            val filter = intentFilters.item(i) as Element
            val actions = mutableSetOf<String>()
            val actionNodes = filter.getElementsByTagName("action")
            for (j in 0 until actionNodes.length) {
                actions.add((actionNodes.item(j) as Element).getAttributeNS(ANDROID_NS, "name"))
            }
            val categories = mutableSetOf<String>()
            val categoryNodes = filter.getElementsByTagName("category")
            for (j in 0 until categoryNodes.length) {
                categories.add((categoryNodes.item(j) as Element).getAttributeNS(ANDROID_NS, "name"))
            }
            if (
                "android.intent.action.MAIN" in actions &&
                "android.intent.category.LAUNCHER" in categories &&
                "android.intent.category.LEANBACK_LAUNCHER" in categories
            ) {
                foundMainWithLeanback = true
            }
        }
        assertTrue(
            ".MainActivity MAIN intent-filter must include both LAUNCHER and LEANBACK_LAUNCHER categories",
            foundMainWithLeanback,
        )
    }

    @Test
    fun tvBannerVectorMatchesAndroidTvDimensions() {
        val doc = loadXml("src/main/res/drawable/tv_banner.xml")
        val root = doc.documentElement
        assertEquals("vector", root.tagName)
        assertEquals("320dp", root.getAttributeNS(ANDROID_NS, "width"))
        assertEquals("180dp", root.getAttributeNS(ANDROID_NS, "height"))
        assertEquals("320", root.getAttributeNS(ANDROID_NS, "viewportWidth"))
        assertEquals("180", root.getAttributeNS(ANDROID_NS, "viewportHeight"))
        assertTrue(
            "tv_banner.xml must define vector paths",
            root.getElementsByTagName("path").length > 0,
        )
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
