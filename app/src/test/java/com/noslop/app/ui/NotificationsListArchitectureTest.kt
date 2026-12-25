package com.noslop.app.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_NOTIFICATIONS_NEWEST_V1: a notification that arrives while Notifications is open is shown when
 * the list is at (or next to) the top. A list keeps its first shown card in place when items go in above
 * it, so the newest stayed out of sight (a group invite in the UI checks waited 4 minutes for nothing).
 */
class NotificationsListArchitectureTest {
    private val appDir: File = listOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/java").isDirectory } ?: error("app sources not found from ${File(".").absolutePath}")
    private val screen = File(appDir, "src/main/java/com/noslop/app/ui/tabs/NotificationsScreen.kt").readText()

    @Test
    fun theListFollowsTheNewestNotification_whenAtTheTop() {
        assertTrue(screen.contains("val listState = rememberLazyListState()"))
        assertTrue("the list uses that state", screen.contains("state = listState,"))
        assertTrue("keyed on the newest", screen.contains("LaunchedEffect(newestId)"))
        assertTrue(
            "only at or next to the top, so reading further down isn't disturbed",
            screen.contains("listState.firstVisibleItemIndex <= 1) listState.animateScrollToItem(0)")
        )
    }
}
