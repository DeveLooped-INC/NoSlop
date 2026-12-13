package com.noslop.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * NOSLOP_NO_DEVICE_TRANSFER_V1: NoSlop's files are encrypted with keys that stay in this phone's
 * Keystore, so neither Android backup nor a phone-to-phone transfer may copy them (the new phone would
 * show the "locked database" screen). Users move with NoSlop's own backup file or their Word Cloud.
 */
class DataExtractionRulesTest {

    private val main: File = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private val domains = setOf(
        "root", "file", "database", "sharedpref", "external",
        "device_root", "device_file", "device_database", "device_sharedpref"
    )

    @Test
    fun manifest_turnsOffBackup_andPointsAtTheRules() {
        val manifest = File(main, "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:allowBackup="false""""))
        assertTrue(manifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
    }

    @Test
    fun cloudBackupAndDeviceTransfer_excludeEveryDomain() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(main, "res/xml/data_extraction_rules.xml"))
        for (section in listOf("cloud-backup", "device-transfer")) {
            val nodes = doc.getElementsByTagName(section)
            assertEquals("one <$section> section", 1, nodes.length)
            val el = nodes.item(0) as Element
            assertEquals("<$section> includes nothing", 0, el.getElementsByTagName("include").length)
            val excludes = el.getElementsByTagName("exclude")
            val excluded = (0 until excludes.length).map { excludes.item(it) as Element }
                .filter { it.getAttribute("path") == "." }
                .map { it.getAttribute("domain") }
                .toSet()
            assertEquals("<$section> excludes every domain", domains, excluded)
        }
    }
}
