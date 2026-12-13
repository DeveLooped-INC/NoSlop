package com.noslop.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Repository hygiene from the December 2026 pre-audit cleanup (batch 6a). */
class RepoHygieneTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }

    @Test
    fun noFileHeaderComments() {
        // The "// FILE: <path>" first lines only repeated the path.
        val withHeader = File(root, "app/src").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.useLines { lines -> lines.take(3).any { it.startsWith("// FILE:") } } }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), withHeader)
    }

    @Test
    fun gitignore_keepsRootScriptsOut_butTracksProjectScripts() {
        val rules = File(root, ".gitignore").readLines().map { it.trim() }
        for (r in listOf("/*.py", "/*.sh", "/*.patch", "/*.diff")) assertTrue(r, r in rules)
        for (r in listOf("*.py", "*.sh", "*.patch", "*.diff", "scripts/")) assertFalse(r, r in rules)
    }

    @Test
    fun internalNotesAreGone() {
        val archived = File(root, "docs/archived")
        val left = archived.listFiles().orEmpty().map { it.name }
            .filter { it.startsWith("EXTERNAL-REPORT-") || it.startsWith("Remediation_") || it.startsWith("report_v") ||
                it in setOf("HANDOFF_GABOR.md", "MustFix.md", "NEXT_STEP.md", "LATEST_REVIEW.md", "FINDINGS.md", "AUDIT_2026_09_03.md") }
        assertEquals(emptyList<String>(), left)
    }
}
