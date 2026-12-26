package com.noslop.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {

    private val digest = "a".repeat(64)
    private fun file(name: String) = ReleaseFile(name, "https://example.test/$name")

    @Test
    fun theFirstCheckIsAlwaysDue() {
        assertTrue(UpdatePolicy.isCheckDue(lastCheckMs = null, nowMs = 1_000L, waitingForChecksum = false))
    }

    @Test
    fun aRecentCheckIsNotRepeatedOnEveryReturnToTheApp() {
        val now = 10L * UpdatePolicy.MIN_CHECK_INTERVAL_MS
        assertFalse(UpdatePolicy.isCheckDue(now - 1_000L, now, waitingForChecksum = false))
        assertTrue(UpdatePolicy.isCheckDue(now - UpdatePolicy.MIN_CHECK_INTERVAL_MS, now, waitingForChecksum = false))
    }

    @Test
    fun aClockSetBackwardsCountsAsDue() {
        assertTrue(UpdatePolicy.isCheckDue(lastCheckMs = 5_000L, nowMs = 1_000L, waitingForChecksum = false))
    }

    @Test
    fun anUpdateWaitingForItsChecksumIsAlwaysDue() {
        assertTrue(UpdatePolicy.isCheckDue(lastCheckMs = 1_000L, nowMs = 1_001L, waitingForChecksum = true))
    }

    @Test
    fun aReleaseWithoutAnApkOffersNothing() {
        assertNull(UpdatePolicy.chooseFiles(listOf(file("notes.txt"), file("NoSlop.sha256")), "release-HUB-Clearnet"))
    }

    @Test
    fun theOnlyChecksumIsAcceptedWhateverItsName() {
        val files = UpdatePolicy.chooseFiles(
            listOf(file("NoSlop-0.8.9-alpha-release-HUB-Clearnet.apk"), file("checksum.sha256")), "release-HUB-Clearnet"
        )
        assertEquals("https://example.test/NoSlop-0.8.9-alpha-release-HUB-Clearnet.apk", files?.apkUrl)
        assertEquals("https://example.test/checksum.sha256", files?.checksumUrl)
        assertTrue(files!!.onlyApk)
    }

    @Test
    fun theChecksumNamedAfterTheApkWins() {
        val files = UpdatePolicy.chooseFiles(
            listOf(file("other.sha256"), file("NoSlop-1-release.apk"), file("NoSlop-1-release.apk.sha256")), "release"
        )
        assertEquals("https://example.test/NoSlop-1-release.apk.sha256", files?.checksumUrl)
    }

    @Test
    fun aReleaseWithoutAChecksumStillNamesItsApk() {
        val files = UpdatePolicy.chooseFiles(listOf(file("NoSlop-1-release.apk")), "release")
        assertEquals("https://example.test/NoSlop-1-release.apk", files?.apkUrl)
        assertNull(files?.checksumUrl)
    }

    // --- NOSLOP_FLAVOUR_UPDATES_V1 ---

    private val flavours = listOf(
        "release", "release-HUB", "release-Clearnet", "release-HUB-Clearnet",
        "debug", "debug-HUB", "debug-Clearnet", "debug-HUB-Clearnet"
    )

    /** The eight APKs and checksums release.sh puts in a release, in the order it uploads them. */
    private fun eightBuilds(version: String = "0.8.9-alpha") =
        (listOf("release-HUB-Clearnet") + flavours.filter { it != "release-HUB-Clearnet" })
            .flatMap { listOf(file("NoSlop-$version-$it.apk"), file("NoSlop-$version-$it.apk.sha256")) }

    @Test
    fun eachBuildHasItsOwnFlavour() {
        val all = listOf(false, true).flatMap { d -> listOf(false, true).flatMap { h -> listOf(false, true).map { c ->
            UpdatePolicy.flavourOf(debug = d, hub = h, clearnet = c) } } }
        assertEquals(flavours.toSet(), all.toSet())
        assertEquals("release", UpdatePolicy.flavourOf(debug = false, hub = false, clearnet = false))
        assertEquals("debug-HUB-Clearnet", UpdatePolicy.flavourOf(debug = true, hub = true, clearnet = true))
        assertEquals("NoSlop-0.8.9-alpha-release-HUB.apk", UpdatePolicy.apkName("0.8.9-alpha", "release-HUB"))
    }

    @Test
    fun everyBuildTakesItsOwnApkAndChecksumFromTheEight() {
        for (f in flavours) {
            val files = UpdatePolicy.chooseFiles(eightBuilds(), f)
            assertEquals(f, "https://example.test/NoSlop-0.8.9-alpha-$f.apk", files?.apkUrl)
            assertEquals(f, "https://example.test/NoSlop-0.8.9-alpha-$f.apk.sha256", files?.checksumUrl)
            assertFalse("eight APKs: a digest in the notes could be any of them", files!!.onlyApk)
        }
    }

    @Test
    fun aReleaseWithoutThisBuildOffersNoUpdate() {
        val withoutMeshOnly = eightBuilds().filterNot { it.name.contains("-release.apk") }
        assertNull(UpdatePolicy.chooseFiles(withoutMeshOnly, "release"))
        assertNull("an old single-APK release has no build's name", UpdatePolicy.chooseFiles(listOf(file("NoSlop-0.8.8-alpha.apk")), "release-HUB-Clearnet"))
    }

    /**
     * NOSLOP_FIRST_ASSET_V1: GitHub lists a release's files by name, not in the order they were uploaded. Apps
     * before 0.8.9-alpha take the first APK listed, which in v0.8.9-alpha was a debug build they refuse.
     * release.sh therefore adds a copy of the HUB + Clearnet release APK whose name comes first.
     */
    @Test
    fun theCopyForOlderAppsComesFirst_andNoBuildTakesItForItsOwn() {
        val copy = listOf(file("NoSlop-0.8.9-alpha-app-update.apk"), file("NoSlop-0.8.9-alpha-app-update.apk.sha256"))
        val listed = (eightBuilds() + copy).sortedBy { it.name }
        assertEquals("NoSlop-0.8.9-alpha-app-update.apk", listed.first { it.name.endsWith(".apk") }.name)
        for (f in flavours) {
            val files = UpdatePolicy.chooseFiles(listed, f)
            assertEquals("https://example.test/NoSlop-0.8.9-alpha-$f.apk", files?.apkUrl)
            assertEquals("https://example.test/NoSlop-0.8.9-alpha-$f.apk.sha256", files?.checksumUrl)
        }
    }

    @Test
    fun anotherBuildsChecksumIsNeverTaken() {
        val files = UpdatePolicy.chooseFiles(
            listOf(file("NoSlop-1-release.apk"), file("NoSlop-1-release-HUB.apk"), file("NoSlop-1-release-HUB.apk.sha256"),
                file("NoSlop-1-debug.apk.sha256")),
            "release"
        )
        assertEquals("https://example.test/NoSlop-1-release.apk", files?.apkUrl)
        assertNull("two other builds' checksums: neither is this one's", files?.checksumUrl)
    }

    @Test
    fun theUpdaterUsesTheInstalledBuildAndItsName() {
        val src = listOf(java.io.File("src/main/java/com/noslop/app/util"), java.io.File("app/src/main/java/com/noslop/app/util"))
            .first { it.isDirectory }
        val checker = java.io.File(src, "UpdateChecker.kt").readText()
        val manager = java.io.File(src, "UpdateManager.kt").readText()
        assertTrue(checker.contains("val flavour = UpdatePolicy.installed"))
        assertTrue(checker.contains("release.body?.takeIf { files.onlyApk }"))
        assertTrue(manager.contains("UpdatePolicy.apkName(version, UpdatePolicy.installed)"))
        assertFalse(manager.contains("\"NoSlop_${'$'}version.apk\""))
        assertEquals(
            UpdatePolicy.flavourOf(com.noslop.app.BuildConfig.DEBUG, com.noslop.app.HubFeature.enabled, com.noslop.app.ClearnetFeature.enabled),
            UpdatePolicy.installed
        )
    }

    /** NOSLOP_BUILD_NAME_V1 */
    @Test
    fun aboutNamesTheInstalledBuild() {
        assertEquals("Mesh", UpdatePolicy.buildName(debug = false, hub = false, clearnet = false))
        assertEquals("Mesh + HUB", UpdatePolicy.buildName(debug = false, hub = true, clearnet = false))
        assertEquals("Mesh + Clearnet (debug)", UpdatePolicy.buildName(debug = true, hub = false, clearnet = true))
        assertEquals("Mesh + HUB + Clearnet", UpdatePolicy.buildName(debug = false, hub = true, clearnet = true))
        val app = listOf(java.io.File("src/main/java/com/noslop/app"), java.io.File("app/src/main/java/com/noslop/app")).first { it.isDirectory }
        for (f in listOf("ui/tabs/SettingsTab.kt", "ui/tabs/ReportIssueScreen.kt", "NoSlopApp.kt")) {
            assertTrue(f, java.io.File(app, f).readText().contains("UpdatePolicy.installedName"))
        }
    }

    @Test
    fun theSavedFileCountsOnlyForTheUpdateOnOffer() {
        assertTrue(UpdatePolicy.isReadyToInstall("0.7.6-alpha", "0.7.6-alpha"))
        assertFalse("a newer release is out", UpdatePolicy.isReadyToInstall("0.7.6-alpha", "0.7.7-alpha"))
        assertFalse("nothing saved", UpdatePolicy.isReadyToInstall(null, "0.7.6-alpha"))
        assertFalse("nothing on offer", UpdatePolicy.isReadyToInstall("0.7.6-alpha", null))
    }

    @Test
    fun aDigestIsFoundInEveryFormItIsPublishedIn() {
        assertEquals(digest, UpdatePolicy.digestIn(digest))
        assertEquals(digest, UpdatePolicy.digestIn("$digest  NoSlop-0.7.6-alpha.apk\n"))
        assertEquals(digest, UpdatePolicy.digestIn("SHA-256: ${digest.uppercase()}"))
    }

    @Test
    fun textWithoutADigestGivesNothing() {
        assertNull(UpdatePolicy.digestIn("Not Found"))
        assertNull(UpdatePolicy.digestIn("a".repeat(63)))
    }

    // NOSLOP_UPDATE_CERT_FAIL_CLOSED_V1

    private val keyA = byteArrayOf(1, 2, 3)
    private val keyB = byteArrayOf(9, 9, 9)

    @Test
    fun theSameSignerMatches() {
        assertEquals(CertCheck.MATCH, UpdatePolicy.certCheck(listOf(keyA), listOf(byteArrayOf(1, 2, 3))))
        // a rotated key: the installed app's history includes the old one
        assertEquals(CertCheck.MATCH, UpdatePolicy.certCheck(listOf(keyB, keyA), listOf(keyA)))
    }

    @Test
    fun anotherSignerIsAMismatch() {
        assertEquals(CertCheck.MISMATCH, UpdatePolicy.certCheck(listOf(keyA), listOf(keyB)))
    }

    @Test
    fun certificatesThatCantBeReadNeverPass() {
        assertEquals(CertCheck.UNREADABLE, UpdatePolicy.certCheck(listOf(keyA), emptyList()))
        assertEquals(CertCheck.UNREADABLE, UpdatePolicy.certCheck(emptyList(), listOf(keyA)))
        assertEquals(CertCheck.UNREADABLE, UpdatePolicy.certCheck(emptyList(), emptyList()))
    }

    // NOSLOP_UPDATE_DOWNLOAD_DIR_V1

    @Test
    fun aDownloadIsCheckedOnlyIfTheWholeFileIsStillThere() {
        assertTrue(UpdatePolicy.downloadStillIntact(exists = true, lengthOnDisk = 26_283_541, bytesWritten = 26_283_541))
        // deleted mid-download (2026-12-06): the stream kept writing to a file no longer on disk
        assertFalse(UpdatePolicy.downloadStillIntact(exists = false, lengthOnDisk = 0, bytesWritten = 26_283_541))
        assertFalse(UpdatePolicy.downloadStillIntact(exists = true, lengthOnDisk = 1_000, bytesWritten = 26_283_541))
        assertFalse(UpdatePolicy.downloadStillIntact(exists = true, lengthOnDisk = 0, bytesWritten = 0))
    }
}
