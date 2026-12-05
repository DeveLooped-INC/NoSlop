// FILE: app/src/test/java/com/noslop/app/ui/ArticleBlockingArchitectureTest.kt
package com.noslop.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_ARTICLE_BLOCKING_V1: the article view filters its requests through ArticleRequestPolicy (checked in the source). */
class ArticleBlockingArchitectureTest {

    private val appRoot: File by lazy {
        val root = File(".").canonicalFile
        val dir = if (File(root, "src/main/java").exists()) root else File(root, "app")
        assertTrue("Could not locate the app module", File(dir, "src/main/java").exists())
        dir
    }

    private fun source(path: String) = File(appRoot, "src/main/java/com/noslop/app/$path").readText()

    private fun dialogBody(): String {
        val text = source("ui/MediaComponents.kt")
        val start = text.indexOf("fun ArticleWebViewDialog(")
        val end = text.indexOf("private fun splitArticleContent(")
        assertTrue(start >= 0 && end > start)
        return text.substring(start, end)
    }

    @Test
    fun theArticleViewInterceptsEveryRequest() {
        val body = dialogBody()
        assertTrue(body.contains("override fun shouldInterceptRequest("))
        assertTrue(body.contains("ArticleRequestPolicy.decide(pageSite.get(), requestUrl, req.requestHeaders ?: emptyMap())"))
        assertTrue("a navigation updates the page's site", body.contains("if (req.isForMainFrame) {"))
        assertTrue(body.contains("pageSite.set(ArticleRequestPolicy.siteOf(requestUrl))"))
        assertFalse("the bare client filters nothing", body.contains("webViewClient = android.webkit.WebViewClient()"))
        assertTrue("a blocked request gets an empty answer", body.contains("if (verdict.blocked) {"))
        assertEquals(1, Regex("""android\.webkit\.WebResourceResponse\(""").findAll(body).count())
    }

    @Test
    fun theViewStillOnlyExistsWithTorRoutingOff() {
        val body = dialogBody()
        val gate = body.indexOf("if (isTorActive) {\n                    // C04")
        val view = body.indexOf("AndroidView(")
        assertTrue("the C04 gate comes before the view", gate in 0 until view)
    }

    @Test
    fun theSummaryIsLoggedWithoutHosts() {
        val body = dialogBody()
        assertTrue(body.contains("Logger.info(\"ARTICLE_VIEW\", \"Article view closed: \${blockStats.summary()}\")"))
        val policy = source("ui/ArticleRequestPolicy.kt")
        assertFalse("the policy stays testable on the JVM", policy.contains("import android."))
    }
}
