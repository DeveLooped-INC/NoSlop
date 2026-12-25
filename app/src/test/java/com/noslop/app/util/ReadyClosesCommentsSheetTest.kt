package com.noslop.app.util

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_UI_COMMENTS_SHEET_V1 — a UI step that comments leaves the comments sheet open; the next step on
 * that device (rename-on-B) waited behind it for the bottom bar and failed. common/ready.yaml closes it
 * with Back, as it does an open chat or dialog. The sheet's title must stay the one the flow names.
 */
class ReadyClosesCommentsSheetTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }

    @Test
    fun readyClosesTheCommentsSheet() {
        val ready = File(root, "scripts/maestro/common/ready.yaml").readText()
        assertTrue(ready.contains("visible: \"Refresh chat|Message Audience:|Create Group Chat|Save Preferences|Save Profile|Mesh Comments|"))
        val sheet = File(root, "app/src/main/java/com/noslop/app/ui/components/CommentsBottomSheet.kt").readText()
        assertTrue("the sheet's title is what ready.yaml looks for", sheet.contains("\"Mesh Comments\".tr"))
    }
}
