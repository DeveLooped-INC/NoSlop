// FILE: app/src/test/java/com/noslop/app/ui/ArticleRequestPolicyTest.kt
package com.noslop.app.ui

import com.noslop.app.ui.ArticleRequestPolicy.Kind
import com.noslop.app.ui.ArticleRequestPolicy.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOSLOP_ARTICLE_BLOCKING_V1: the article view's request rules (owner decision B, 2026-12-04). */
class ArticleRequestPolicyTest {

    private val page = ArticleRequestPolicy.siteOf("https://www.example-news.com/2026/12/story.html")
    private val none = emptyMap<String, String>()
    private val imageAccept = mapOf("Accept" to "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
    private val cssAccept = mapOf("Accept" to "text/css,*/*;q=0.1")
    private val frameAccept = mapOf("Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
    private val anyAccept = mapOf("Accept" to "*/*")

    private fun decide(url: String, headers: Map<String, String> = none) = ArticleRequestPolicy.decide(page, url, headers)

    @Test
    fun theSiteIsTheRegistrableDomain() {
        assertEquals("example-news.com", page)
        assertEquals("bbc.co.uk", ArticleRequestPolicy.siteOf("https://www.bbc.co.uk/news"))
        assertEquals("abc.net.au", ArticleRequestPolicy.siteOf("https://www.abc.net.au/news"))
        assertEquals("example.de", ArticleRequestPolicy.siteOf("https://a.b.example.de/x"))
        assertEquals("localhost", ArticleRequestPolicy.siteOf("http://localhost:8080/"))
        assertEquals("192.168.1.5", ArticleRequestPolicy.siteOf("http://192.168.1.5:80/a"))
        assertEquals("::1", ArticleRequestPolicy.siteOf("http://[::1]:8080/a"))
        assertEquals("example.com", ArticleRequestPolicy.siteOf("https://user:pw@cdn.Example.COM.:443/a?b#c"))
        assertNull(ArticleRequestPolicy.siteOf("about:blank"))
        assertNull(ArticleRequestPolicy.siteOf("https:///nohost"))
    }

    @Test
    fun theSameSiteIsNeverFiltered() {
        val v = decide("https://static.example-news.com/app.js", anyAccept)
        assertFalse(v.blocked)
        assertEquals(Reason.FIRST_PARTY, v.reason)
        assertFalse(decide("https://example-news.com/embed/player.html", frameAccept).blocked)
        assertFalse(decide("https://api.example-news.com/comments").blocked)
    }

    @Test
    fun thirdPartyScriptsAreBlocked() {
        val byExt = decide("https://cdn.other-cdn.net/lib/jquery.min.js?v=3", anyAccept)
        assertTrue(byExt.blocked)
        assertEquals(Kind.SCRIPT, byExt.kind)
        assertEquals(Reason.THIRD_PARTY_SCRIPT, byExt.reason)
        val byDest = decide("https://widgets.other.org/load", mapOf("sec-fetch-dest" to "script"))
        assertTrue(byDest.blocked)
        assertEquals(Reason.THIRD_PARTY_SCRIPT, byDest.reason)
        assertEquals(Kind.SCRIPT, ArticleRequestPolicy.kindOf("https://x.org/m.MJS", none))
    }

    @Test
    fun thirdPartyFramesAreBlocked() {
        val v = decide("https://www.youtube-nocookie.com/embed/abc", frameAccept)
        assertTrue(v.blocked)
        assertEquals(Kind.FRAME, v.kind)
        assertEquals(Reason.THIRD_PARTY_FRAME, v.reason)
        assertTrue(decide("https://comments.other.io/thread", mapOf("Sec-Fetch-Dest" to "iframe")).blocked)
    }

    @Test
    fun thirdPartyImagesStylesFontsAndMediaAreAllowed() {
        for ((url, headers, kind) in listOf(
            Triple("https://images.othercdn.com/a/b", imageAccept, Kind.IMAGE),
            Triple("https://images.othercdn.com/photo.JPG?w=800", none, Kind.IMAGE),
            Triple("https://assets.othercdn.com/site.css", cssAccept, Kind.STYLE),
            Triple("https://assets.othercdn.com/site.css?x=1", anyAccept, Kind.STYLE),
            Triple("https://fonts.gstatic.com/s/roboto.woff2", anyAccept, Kind.FONT),
            Triple("https://media.othercdn.com/clip.mp4", anyAccept, Kind.MEDIA),
            Triple("https://media.othercdn.com/stream", mapOf("Sec-Fetch-Dest" to "video"), Kind.MEDIA)
        )) {
            val v = decide(url, headers)
            assertFalse(url, v.blocked)
            assertEquals(url, kind, v.kind)
            assertEquals(url, Reason.THIRD_PARTY_ALLOWED, v.reason)
        }
    }

    @Test
    fun thirdPartyRequestsOfUnknownKindAreBlocked() {
        val xhr = decide("https://api.other.com/track?id=1", anyAccept)
        assertTrue(xhr.blocked)
        assertEquals(Kind.OTHER, xhr.kind)
        assertEquals(Reason.THIRD_PARTY_OTHER, xhr.reason)
        // gtag's loader has no .js name: still blocked (as a tracker here, and as unknown otherwise).
        assertTrue(decide("https://unlisted-tags.example.org/gtag/js?id=G-1", anyAccept).blocked)
        assertTrue(decide("https://beacon.other.com/b", mapOf("Sec-Fetch-Dest" to "empty")).blocked)
    }

    @Test
    fun trackerHostsAreBlockedWhateverTheKind() {
        val pixel = decide("https://www.google-analytics.com/collect.gif", imageAccept)
        assertTrue(pixel.blocked)
        assertEquals(Reason.TRACKER, pixel.reason)
        assertEquals(Reason.TRACKER, decide("https://securepubads.g.doubleclick.net/x.png").reason)
        assertEquals(Reason.TRACKER, decide("https://www.facebook.com/tr?id=1&ev=PageView", imageAccept).reason)
        assertEquals(Reason.TRACKER, decide("https://adservice.google.com/ddm/fls/z", imageAccept).reason)
        // a look-alike suffix is not a match
        assertFalse(ArticleRequestPolicy.isTrackerHost("notdoubleclick.net"))
        assertFalse(ArticleRequestPolicy.isTrackerHost("google.com"))
        assertTrue(ArticleRequestPolicy.isTrackerHost("STATS.G.DOUBLECLICK.NET."))
    }

    @Test
    fun aTrackerSiteReadAsThePageItselfIsNotFiltered() {
        val onFacebook = ArticleRequestPolicy.siteOf("https://www.facebook.com/somepage")
        assertFalse(ArticleRequestPolicy.decide(onFacebook, "https://static.facebook.com/x.js", none).blocked)
    }

    @Test
    fun nonHttpRequestsAreLeftAlone() {
        assertEquals(Reason.NOT_HTTP, decide("data:image/png;base64,AAAA").reason)
        assertFalse(decide("blob:https://other.com/uuid").blocked)
    }

    @Test
    fun anUnknownPageTreatsEverythingAsThirdParty() {
        assertTrue(ArticleRequestPolicy.decide(null, "https://cdn.other.com/a.js", none).blocked)
        assertFalse(ArticleRequestPolicy.decide(null, "https://cdn.other.com/a.png", none).blocked)
    }

    @Test
    fun statsCountEachReasonAndHoldNoHosts() {
        val s = ArticleRequestPolicy.Stats()
        s.record(decide("https://static.example-news.com/a.js"))
        s.record(decide("https://cdn.other.com/a.js"))
        s.record(decide("https://www.google-analytics.com/a.gif"))
        s.record(decide("https://player.other.com/embed", frameAccept))
        s.record(decide("https://api.other.com/x"))
        assertEquals(4, s.blockedTotal)
        assertEquals(1, s.allowed.get())
        val text = s.summary()
        assertEquals("blocked 4 (trackers 1, third-party scripts 1, frames 1, other 1), allowed 1", text)
        assertFalse(text.contains("other.com"))
    }
}
