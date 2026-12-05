// FILE: app/src/test/java/com/noslop/app/ui/MeshProblemBannerArchitectureTest.kt
package com.noslop.app.ui

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_MESH_PROBLEM_BANNER_V1: mesh problems that leave the feed working are said on screen (checked in the source). */
class MeshProblemBannerArchitectureTest {

    private val appRoot: File by lazy {
        val root = File(".").canonicalFile
        val dir = if (File(root, "src/main/java").exists()) root else File(root, "app")
        assertTrue("Could not locate the app module", File(dir, "src/main/java").exists())
        dir
    }

    private fun source(path: String) = File(appRoot, "src/main/java/com/noslop/app/$path").readText()

    private val key = "Messages can't reach you: another app is using NoSlop's message port {port}. Close that app or restart your phone. NoSlop keeps trying."

    @Test
    fun theBannerIsShownOnceInTheMainScreen_forBothProblems() {
        val main = source("ui/UnifiedFeedTab.kt")
        val start = main.indexOf("fun MainScreenContent(")
        val end = main.indexOf("internal fun itemsSwipedPast(")
        assertTrue(start >= 0 && end > start)
        val body = main.substring(start, end)
        assertEquals(1, Regex("""MeshProblemBanner\(""").findAll(body).count())
        assertTrue(body.contains("val meshListenerBlocked by viewModel.meshListenerBlocked.collectAsState()"))
        assertTrue(
            "a failed Tor with Route Clearnet via Tor off has a notice",
            body.contains("val torDownWithRoutingOff = !useTorForClearnet && daemonState == com.noslop.app.tor.TorState.FAILED")
        )
        assertTrue(body.contains("if (meshListenerBlocked || torDownWithRoutingOff) {"))
    }

    @Test
    fun theListenerStateReachesTheScreen() {
        assertTrue(source("ui/NoSlopViewModel.kt").contains("val meshListenerBlocked: StateFlow<Boolean> = repository.meshTransport.listenerBlocked"))
        val transport = source("mesh/MeshTransport.kt")
        assertTrue(transport.contains("_listenerBlocked.value = true"))
        assertTrue("the listener retries instead of giving up", transport.contains("delay(bindRetryMs)"))
        assertTrue(!transport.contains("The listener is not retried in this process"))
    }

    @Test
    fun theNewStringIsInEveryLanguage() {
        val dir = File(appRoot, "src/main/assets/languages")
        val files = dir.listFiles { _, n -> n.startsWith("content_") && n.endsWith(".json") }!!.sortedBy { it.name }
        assertEquals(21, files.size)
        for (f in files) {
            val obj = JsonParser.parseString(f.readText()).asJsonObject
            assertTrue("${f.name} lacks the mesh port notice", obj.has(key))
            assertTrue("${f.name}: the notice must keep {port}", obj.get(key).asString.contains("{port}"))
        }
    }
}
