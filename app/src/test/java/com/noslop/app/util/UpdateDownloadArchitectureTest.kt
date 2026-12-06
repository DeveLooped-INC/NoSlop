// FILE: app/src/test/java/com/noslop/app/util/UpdateDownloadArchitectureTest.kt
package com.noslop.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_UPDATE_DOWNLOAD_DIR_V1 and NOSLOP_UPDATE_CERT_FAIL_CLOSED_V1, checked in the source: on 2026-12-06
 * an update to 0.8.6-alpha failed on the owner's phone because the download, kept in cacheDir, was
 * removed mid-download, and the certificate check passed it anyway ("Skipping cert check").
 */
class UpdateDownloadArchitectureTest {

    private val source: String by lazy {
        val here = File(".").canonicalFile
        val app = if (File(here, "src/main/java").exists()) here else File(here, "app")
        File(app, "src/main/java/com/noslop/app/util/UpdateManager.kt").readText()
    }

    @Test
    fun theDownloadIsNotKeptWhereAndroidClearsFiles() {
        assertTrue(source.contains("val tmpDir = File(appContext.noBackupFilesDir, \"updates\")"))
        assertFalse(source.contains("File(appContext.cacheDir, \"updates\").apply"))
    }

    @Test
    fun theFileIsCheckedToBeWholeBeforeItsCertificateIsRead() {
        val intact = source.indexOf("UpdatePolicy.downloadStillIntact(tmpFile.isFile, tmpFile.length(), totalBytesRead)")
        val cert = source.indexOf("val certCheck = checkApkCertificate(appContext, tmpFile)")
        val save = source.indexOf("saveToDownloads(appContext, tmpFile, fileName, destination)")
        assertTrue(intact in 0 until cert)
        assertTrue(cert in 0 until save)
    }

    @Test
    fun onlyAMatchingCertificateLetsTheUpdateThrough() {
        assertTrue(source.contains("if (certCheck != CertCheck.MATCH) {"))
        assertFalse("no path passes an unread certificate", source.contains("Skipping cert check"))
        assertFalse(source.contains("fun verifyApkCertificate("))
        val check = source.substring(source.indexOf("internal fun checkApkCertificate("), source.indexOf("private fun getInstalledCertificates("))
        assertFalse("a failure must not count as a pass", check.contains("true"))
        assertTrue(check.contains("CertCheck.UNREADABLE"))
    }

    @Test
    fun oneDownloadAtATime() {
        assertTrue(source.contains("if (!downloading.compareAndSet(false, true)) {"))
        assertEquals(1, Regex("""downloading\.set\(false\)""").findAll(source).count())
    }
}
