package com.noslop.app.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_UI_PAGE_DRAG_V1 — Maestro's "direction: UP" drags 40% of the screen; the feed's pager turns past
 * half a page, or on a fast flick. On a slow emulator the flick was too slow and the feed tutorial never
 * ended (feed and Saved steps failed waiting for "Save"). The feed's swipes now drag 65%.
 * NOSLOP_UI_ANR_V1 — a "NoSlop isn't responding" dialog is answered, and the freeze reported (113).
 */
class UiPageDragTest {
    private val root: File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private fun read(p: String) = File(root, "scripts/$p").readText()

    @Test
    fun feedSwipesDragMoreThanHalfAPage() {
        val drag = Regex("""- swipe:\s+start: 50%, (\d+)%\s+end: 50%, (\d+)%""")
        for (f in listOf("common/skip_tutorial.yaml", "single/feed.yaml", "single/saved_a.yaml", "pair/wait_post.yaml")) {
            val flow = read("maestro/$f")
            val m = drag.find(flow)
            assertTrue("$f must drag from one height to another", m != null)
            assertTrue("$f must drag more than half a page", m!!.groupValues[1].toInt() - m.groupValues[2].toInt() >= 60)
            assertFalse("$f: a 40% swipe is back", Regex("""- swipe:\s+direction: UP""").containsMatchIn(flow))
        }
    }

    @Test
    fun aFreezeIsAnsweredAndReported() {
        val ready = read("maestro/common/ready_screen.yaml")
        assertTrue(ready.contains("visible: \".*NoSlop.* isn.t responding.*\""))
        assertTrue(ready.contains("- tapOn: \"Wait\""))
        val ui = read("ui_checks.sh")
        assertTrue(ui.contains("ActivityManager: ANR in "))
        assertTrue(ui.contains("record \"113\" FAIL"))
        assertTrue("copying the card is tried again", ui.contains("accept|id_to_field|open_language_menu)"))
        val back = "Scan Mesh Peer|Paste Identity String"
        assertTrue(ready.contains(back) && read("maestro/common/ready.yaml").contains(back))
    }
}
