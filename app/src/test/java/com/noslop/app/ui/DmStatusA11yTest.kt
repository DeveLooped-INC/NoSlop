package com.noslop.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_DM_STATUS_A11Y_V1 / V2 — the "Delivered" tick of a sent DM was missing from the accessibility
 * tree (beside the React button's touch area), so TalkBack never read it and the UI check waiting for
 * "Delivered" failed with the tick on screen. Merging the time and the tick (V1) still lost it; the row
 * now states "time, status" itself (V2), and a failed message keeps retry as the row's click action.
 */
class DmStatusA11yTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }

    @Test
    fun timeAndDeliveryStateAreOneLabelledItem() {
        val s = File(root, "app/src/main/java/com/noslop/app/ui/components/ChatThreadScreen.kt").readText()
        val block = s.substringAfter("NOSLOP_DM_STATUS_A11Y_V1 / V2").substringBefore("contentDescription = \"React\".tr")
        assertTrue(block.contains("modifier = Modifier.clearAndSetSemantics {"))
        assertTrue(block.contains("contentDescription = listOfNotNull(timeLabel, statusLabel).joinToString(\", \")"))
        assertTrue(block.contains("onClick(label = statusLabel) { viewModel.retryFailedMessage(msg.id); true }"))
        for (label in listOf("\"Sending...\".tr", "\"Sent\".tr", "\"Delivered\".tr", "\"Not delivered. Tap to retry\".tr")) {
            assertTrue("$label must name the row's state", block.contains("-> $label"))
        }
        assertTrue(block.contains("text = timeLabel,"))
        assertFalse("the V1 merge alone lost the tick", block.contains("Modifier.semantics(mergeDescendants = true) {}"))
        assertTrue(s.contains("import androidx.compose.ui.semantics.clearAndSetSemantics"))
    }

    @Test
    fun theUiCheckWaitsForTheRowsLabel() {
        val flow = File(root, "scripts/maestro/pair/send_dm.yaml").readText()
        assertTrue(flow.contains("visible: \".*, Delivered\""))
    }
}
