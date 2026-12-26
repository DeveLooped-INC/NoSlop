package com.noslop.app.feeds.api

import com.noslop.app.data.FeedItem
import com.noslop.app.feeds.PublicApiService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_YT_TOR_OFF_ONLY_V1 — YouTube refuses Tor exits, so with Route Clearnet via Tor on it is asked for
 * nothing and its items stay out of the feed; with Tor off it is a source as before.
 */
class YouTubeTorOffOnlyTest {

    private val src: File = listOf(File("src/main/java/com/noslop/app"), File("app/src/main/java/com/noslop/app"))
        .first { it.isDirectory }
    private fun source(path: String) = File(src, path).readText()

    private fun item(url: String?, mediaUrl: String? = null, apiSource: String? = null) =
        FeedItem(id = "i", sourceId = "s", title = "t", url = url, mediaUrl = mediaUrl, apiSource = apiSource, publishedAt = 1L)

    @Test
    fun youTubeIsASourceOnlyWithTorOff() {
        // inBuild: the Google Play build has no YouTube at all, and its unit tests run this too.
        assertFalse(YouTubeRoute.available(useTorForClearnet = true, inBuild = true))
        assertTrue(YouTubeRoute.available(useTorForClearnet = false, inBuild = true))
    }

    @Test
    fun youTubeVideosAreRecognised() {
        assertTrue(YouTubeRoute.isYouTube(item("https://www.youtube.com/watch?v=aqz-KE-bpKQ")))
        assertTrue(YouTubeRoute.isYouTube(item("https://youtu.be/aqz-KE-bpKQ")))
        assertTrue(YouTubeRoute.isYouTube(item("https://example.org/post", mediaUrl = "https://www.youtube.com/shorts/aqz-KE-bpKQ")))
        assertTrue(YouTubeRoute.isYouTube(item(null, apiSource = "youtube")))
        assertFalse("a channel page is not a video", YouTubeRoute.isYouTube(item("https://www.youtube.com/@somechannel")))
        assertFalse(YouTubeRoute.isYouTube(item("https://archive.org/download/x/y.mp4")))
        assertFalse(YouTubeRoute.isYouTubeLink(null))
    }

    @Test
    fun aSearchOverTorDoesNotWaitForYouTube() {
        val cursor = PublicApiService.SearchCursor()
        assertTrue(cursor.hasMore("Search Videos"))
        cursor.endYouTube()
        assertTrue(cursor.youTubeDone)
        assertFalse("nothing else pages for videos", cursor.hasMore("Search Videos"))
    }

    @Test
    fun everyWayYouTubeIsAskedIsGated() {
        val api = source("feeds/PublicApiService.kt")
        assertEquals("api-yt-search", PublicApiService.YOUTUBE_SOURCE_ID)
        assertTrue(api.contains("if (sourceId == YOUTUBE_SOURCE_ID && !youTubeReachable) return false"))
        assertTrue(api.contains("if (!youTubeReachable) searchCursor?.endYouTube()"))
        // Every YouTube search in the service goes through fetchAsync with that id.
        val calls = Regex("""YouTubeInternalClient\.searchVideos\(|youTubeSearchPage\(query, searchCursor\)""").findAll(api).count()
        val gated = Regex("""fetchAsync\("api-yt-search"\) \{ (YouTubeInternalClient\.searchVideos\(|youTubeSearchPage\(query, searchCursor\))""").findAll(api).count()
        assertTrue(calls >= 10)
        assertEquals(calls, gated)

        assertTrue(source("data/FeedRepository.kt").substringAfter("private suspend fun fetchCreatorVideos").substringBefore("searchVideos")
            .contains("if (!com.noslop.app.feeds.api.YouTubeRoute.available()) return true"))
        assertTrue(source("feeds/api/ChannelMetadataResolver.kt").substringBefore("YouTubeInternalClient.findChannelId")
            .contains("if (!YouTubeRoute.available()) return@withContext null"))
        val player = source("ui/components/VideoPlayer.kt")
        assertTrue(player.substringAfter("private suspend fun resolveYouTubeSource").substringBefore("resolveStreamUrl(")
            .contains("if (!com.noslop.app.feeds.api.YouTubeRoute.available())"))
        assertTrue(player.contains("if (youTubeOverTor) \"YouTube refuses Tor connections."))
        val vm = source("ui/NoSlopViewModel.kt")
        assertTrue(vm.contains("unseenFeeds = unseenFeeds.filterNot { com.noslop.app.feeds.api.YouTubeRoute.isYouTube(it) }"))
        assertTrue(source("ui/tabs/SettingsTab.kt").contains("\"YouTube works only with this off: it refuses Tor connections.\".tr"))

        // Nothing else in the app asks YouTube for videos, streams or channel dates.
        val askers = src.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""YouTubeInternalClient\.(searchVideos|searchVideosPage|resolveStreamUrl|findChannelId|channelCreatedAt)\(""").containsMatchIn(it.readText()) }
            .map { it.name }.toSortedSet()
        assertEquals(sortedSetOf("ChannelMetadataResolver.kt", "FeedRepository.kt", "PublicApiService.kt", "VideoPlayer.kt"), askers)
    }
}
