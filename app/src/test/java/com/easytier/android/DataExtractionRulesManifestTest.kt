package com.easytier.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class DataExtractionRulesManifestTest {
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

    private fun directChildElements(
        parent: Element,
        tagName: String,
    ): List<Element> {
        val result = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE && (node as Element).tagName == tagName) {
                result.add(node)
            }
        }
        return result
    }

    @Test
    fun manifestDeclaresAllowBackupFalseAndDataExtractionRules() {
        val doc = loadXml("src/main/AndroidManifest.xml")
        val application = doc.getElementsByTagName("application").item(0) as? Element
        assertNotNull("<application> element must be declared", application)
        assertEquals(
            "android:allowBackup must remain false for API 24-30",
            "false",
            application!!.getAttributeNS(ANDROID_NS, "allowBackup"),
        )
        assertEquals(
            "android:fullBackupContent must be false for API 24-30",
            "false",
            application.getAttributeNS(ANDROID_NS, "fullBackupContent"),
        )
        assertEquals(
            "android:dataExtractionRules must reference @xml/data_extraction_rules",
            "@xml/data_extraction_rules",
            application.getAttributeNS(ANDROID_NS, "dataExtractionRules"),
        )
    }

    @Test
    fun dataExtractionRulesExcludeAllDomainsForCloudBackupAndDeviceTransfer() {
        val doc = loadXml("src/main/res/xml/data_extraction_rules.xml")
        val root = doc.documentElement
        assertEquals("data-extraction-rules", root.tagName)

        for (sectionName in listOf("cloud-backup", "device-transfer")) {
            val sections = directChildElements(root, sectionName)
            assertEquals("Expected exactly one <$sectionName> section", 1, sections.size)
            val section = sections.single()

            val includes = directChildElements(section, "include")
            assertTrue("<$sectionName> must not contain any <include> rules", includes.isEmpty())

            val excludes = directChildElements(section, "exclude")
            val excludedDomains = mutableSetOf<String>()
            for (exclude in excludes) {
                val domain = exclude.getAttribute("domain")
                val path = exclude.getAttribute("path")
                assertEquals(
                    "Exclude rule for domain '$domain' in <$sectionName> must use path='.'",
                    ".",
                    path,
                )
                excludedDomains.add(domain)
            }
            assertEquals(
                "<$sectionName> must exclude all app storage domains",
                EXPECTED_DOMAINS,
                excludedDomains,
            )
        }
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private val EXPECTED_DOMAINS = setOf("root", "file", "database", "sharedpref", "external")
    }
}
