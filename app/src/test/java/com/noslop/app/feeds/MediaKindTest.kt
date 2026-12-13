package com.noslop.app.feeds

import androidx.media3.common.MimeTypes
import com.noslop.app.data.FeedItem
import com.noslop.app.data.MeshPost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_ONE_MEDIA_KIND_V1: one classification for the feed builder and the feed's type filters. */
class MediaKindTest {

    private fun feed(type: String?, url: String?, mediaUrl: String? = null) = FeedItem(
        id = "i", sourceId = "s", title = "t", url = url, mediaUrl = mediaUrl, mediaType = type, publishedAt = 1L
    )
    private fun mesh(type: String?, mediaUrl: String?, clearnetUrl: String? = null, content: String = "") = MeshPost(
        id = "p", authorPublicKeyB64 = "k", authorHandle = "h", authorTripcode = "t", content = content,
        timestamp = 1L, signature = "s", mediaUrl = mediaUrl, mediaType = type, clearnetUrl = clearnetUrl
    )

    @Test
    fun videos() {
        assertEquals(MediaKind.VIDEO, MediaKind.of(feed(null, "https://www.youtube.com/watch?v=mMUliDcSGws")))
        assertEquals(MediaKind.VIDEO, MediaKind.of(feed("VIDEO", "https://example.org/x")))
        assertEquals(MediaKind.VIDEO, MediaKind.of(feed(null, "https://vimeo.com/123456")))
        assertEquals(MediaKind.VIDEO, MediaKind.of(feed(null, "https://archive.org/embed/thing")))
        assertEquals(MediaKind.VIDEO, MediaKind.of(feed(null, "https://cdn.example.org/a.MKV?sig=1")))
        assertEquals(MediaKind.VIDEO, MediaKind.of(mesh(null, null, clearnetUrl = "https://youtu.be/mMUliDcSGws", content = "look")))
    }

    @Test
    fun aYouTubePageWithoutAVideo_isAnArticle() {
        // The builder used to call any "youtube" link a video; the filter needed a video id.
        assertEquals(MediaKind.ARTICLE, MediaKind.of(feed(null, "https://www.youtube.com/@somechannel")))
    }

    @Test
    fun audio() {
        assertEquals(MediaKind.AUDIO, MediaKind.of(feed("audio/mpeg", "https://example.org/ep")))
        assertEquals(MediaKind.AUDIO, MediaKind.of(feed(null, "https://example.org/ep.mp3")))
        assertEquals(MediaKind.AUDIO, MediaKind.of(feed(null, "https://feeds.podbean.com/show/ep")))
        assertEquals(MediaKind.AUDIO, MediaKind.of(mesh("audio", "noslop://abc.onion/m1")))
    }

    @Test
    fun images() {
        assertEquals("a MIME type counts, not only \"image\"", MediaKind.IMAGE, MediaKind.of(feed("image/jpeg", "https://example.org/page")))
        assertEquals(MediaKind.IMAGE, MediaKind.of(feed(null, null, mediaUrl = "https://example.org/pic.png")))
        assertEquals("a picture with its article is the article", MediaKind.ARTICLE,
            MediaKind.of(feed(null, "https://example.org/story", mediaUrl = "https://example.org/pic.png")))
        assertEquals(MediaKind.IMAGE, MediaKind.of(mesh("image", "noslop://abc.onion/m1", content = "caption")))
        assertEquals(MediaKind.IMAGE, MediaKind.of(mesh(null, "https://example.org/pic.webp")))
    }

    @Test
    fun articles_andEveryItemHasOneKind() {
        assertEquals(MediaKind.ARTICLE, MediaKind.of(feed(null, "https://example.org/story")))
        assertEquals(MediaKind.ARTICLE, MediaKind.of(feed("article", "https://example.org/story")))
        assertEquals("video wins over an audio file name", MediaKind.VIDEO, MediaKind.of(feed("video", "https://example.org/a.mp3")))
    }

    @Test
    fun streamMimeTypes() {
        assertEquals(MimeTypes.APPLICATION_M3U8, MediaKind.streamMimeType("https://x.org/master.m3u8"))
        assertEquals(MimeTypes.APPLICATION_MPD, MediaKind.streamMimeType("https://x.org/a.mpd"))
        assertEquals(MimeTypes.AUDIO_MPEG, MediaKind.streamMimeType("https://x.org/a.MP3"))
        assertEquals(MimeTypes.AUDIO_FLAC, MediaKind.streamMimeType("https://x.org/a.flac"))
        assertEquals(MimeTypes.VIDEO_MP4, MediaKind.streamMimeType("https://x.org/videoplayback?id=1"))
    }

    @Test
    fun theBuilderAndTheFilterUseIt() {
        val src = listOf(File("src/main/java/com/noslop/app"), File("app/src/main/java/com/noslop/app")).first { it.isDirectory }
        val vm = File(src, "ui/NoSlopViewModel.kt").readText()
        for (k in listOf("AUDIO", "VIDEO", "IMAGE", "ARTICLE")) {
            assertTrue(vm.contains("MediaKind.of(item) == com.noslop.app.feeds.MediaKind.$k"))
        }
        val tab = File(src, "ui/UnifiedFeedTab.kt").readText()
        assertTrue(tab.contains("private fun kindOf(item: UnifiedItem): com.noslop.app.feeds.MediaKind?"))
        assertTrue(!tab.contains("url.endsWith(\".mp3\")") && !vm.contains("url.endsWith(\".mp3\")"))
        for (f in listOf("ui/PreloadManager.kt", "ui/components/VideoPlayer.kt")) {
            assertTrue(f, File(src, f).readText().contains("com.noslop.app.feeds.MediaKind.streamMimeType("))
        }
    }
}
