package com.noslop.app.util

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_SAVED_SWIPE_RETRY_V1 — the Saved order UI check (45) swiped once after each save; a swipe
 * that didn't turn the page left the saved item on screen and the check waited for "Save" in vain.
 * The swipe is now repeated while "Saved" is still showing.
 */
class SavedFlowSwipeTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }

    @Test
    fun theSwipeAfterASaveIsRepeatedWhileTheSavedItemIsStillShown() {
        val flow = File(root, "scripts/maestro/single/saved_a.yaml").readText()
        val loop = Regex(
            """- tapOn: "Save"\s+- extendedWaitUntil:\s+visible: "Saved"\s+timeout: 120000\s+""" +
            """- repeat:\s+times: 5\s+while:\s+visible: "Saved"\s+commands:\s+(?:#.*\s+)?- swipe:\s+start: 50%, 75%\s+end: 50%, 10%\s+duration: 400\s+- waitForAnimationToEnd"""
        )
        assertTrue("saved_a.yaml must repeat the swipe while \"Saved\" is on screen", loop.containsMatchIn(flow))
        assertTrue("a single bare swipe after the save is back", !Regex("""timeout: \d+\s+- swipe:""").containsMatchIn(flow))
    }
}
