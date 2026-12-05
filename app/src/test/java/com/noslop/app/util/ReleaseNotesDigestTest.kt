// FILE: app/src/test/java/com/noslop/app/util/ReleaseNotesDigestTest.kt
package com.noslop.app.util

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_RELEASE_NOTES_NO_DIGEST_V1: release-notes.md becomes the GitHub release body, and the updater
 * falls back to the first 64-hex-digit string in that body when the .sha256 asset can't be fetched
 * (NOSLOP_RELEASE_CHECKSUM_V1). Any such string in the notes (the signing certificate's fingerprint
 * written without colons, say) would be taken as the APK's checksum and every update refused.
 */
class ReleaseNotesDigestTest {

    private val repoRoot: File by lazy {
        val here = File(".").canonicalFile
        val root = if (File(here, "release-notes.md").exists()) here else here.parentFile
        assertTrue("Could not locate release-notes.md", File(root, "release-notes.md").exists())
        root
    }

    @Test
    fun releaseNotesHoldNoBareSha256() {
        val notes = File(repoRoot, "release-notes.md").readText()
        assertNull(
            "release-notes.md must not contain 64 hex digits in a row; write a fingerprint with colons",
            UpdatePolicy.digestIn(notes)
        )
    }
}
