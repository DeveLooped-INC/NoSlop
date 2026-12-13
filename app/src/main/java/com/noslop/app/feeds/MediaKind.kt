package com.noslop.app.feeds

import androidx.media3.common.MimeTypes
import com.noslop.app.data.FeedItem
import com.noslop.app.data.MeshPost
import com.noslop.app.feeds.api.YouTubeInternalClient

/**
 * NOSLOP_ONE_MEDIA_KIND_V1 — what kind of item a feed item or mesh post is, for the feed builder's mix and
 * the feed's Videos / Audio / Images / Articles filters.
 *
 * The builder (NoSlopViewModel) and the filter (UnifiedFeedTab) each had their own rules, and they disagreed:
 * "youtube" anywhere in a link counted as a video for one and only a real video id for the other, an
 * item with no type was an article for the filter even when its link was a video, and images showed under
 * Articles in the filter but not in the builder. Every item now has exactly one kind, checked in this
 * order: video, audio, image, article.
 *
 * Which card draws an item (FeedCard) and the type FeedParser stores when it reads a feed are separate
 * decisions and keep their own rules.
 */
enum class MediaKind {
    VIDEO, AUDIO, IMAGE, ARTICLE;

    companion object {
        private val VIDEO_EXTENSIONS = listOf(".mp4", ".mkv", ".webm", ".mov", ".m3u8", ".mpd")
        private val AUDIO_EXTENSIONS = listOf(".mp3", ".m4a", ".ogg", ".wav", ".aac", ".flac")
        private val IMAGE_EXTENSIONS = listOf(".jpg", ".jpeg", ".png", ".webp", ".gif")

        /**
         * @param mediaType the stored type ("video", "audio/mpeg", …), any case
         * @param link the item's playable or linked address (media first)
         * @param mediaUrl the item's own media file, for the image check
         * @param imageStandsAlone true when nothing but the picture is there (no page link, no text);
         *   a picture attached to an article is the article's
         */
        fun classify(mediaType: String?, link: String?, mediaUrl: String?, imageStandsAlone: Boolean): MediaKind {
            val type = mediaType?.lowercase() ?: ""
            val url = (link ?: "").lowercase()
            val path = url.substringBefore("?")
            val media = (mediaUrl ?: "").lowercase().substringBefore("?")
            return when {
                type.contains("video") || YouTubeInternalClient.extractVideoId(url) != null ||
                    url.contains("vimeo.com/") || url.contains("archive.org/embed") ||
                    VIDEO_EXTENSIONS.any { path.endsWith(it) } -> VIDEO
                type.contains("audio") || AUDIO_EXTENSIONS.any { path.endsWith(it) } ||
                    url.contains("/audio/") || url.contains("podbean") -> AUDIO
                type.contains("image") ||
                    (imageStandsAlone && media.isNotBlank() && IMAGE_EXTENSIONS.any { media.endsWith(it) }) -> IMAGE
                else -> ARTICLE
            }
        }

        fun of(item: FeedItem): MediaKind =
            classify(item.mediaType, item.mediaUrl ?: item.url, item.mediaUrl, imageStandsAlone = item.url.isNullOrBlank())

        fun of(post: MeshPost): MediaKind {
            val link = post.mediaUrl ?: post.clearnetUrl
            return classify(post.mediaType ?: post.clearnetMediaType, link, link, imageStandsAlone = post.content.isBlank())
        }

        /**
         * The container a stream address points at, for ExoPlayer (VideoPlayer and PreloadManager had a copy
         * each; the player's lacked the audio types).
         */
        fun streamMimeType(url: String): String = when {
            url.contains(".m3u8", ignoreCase = true) || url.contains("hls", ignoreCase = true) -> MimeTypes.APPLICATION_M3U8
            url.contains(".mpd", ignoreCase = true) -> MimeTypes.APPLICATION_MPD
            url.endsWith(".mp3", ignoreCase = true) -> MimeTypes.AUDIO_MPEG
            url.endsWith(".wav", ignoreCase = true) -> MimeTypes.AUDIO_WAV
            url.endsWith(".m4a", ignoreCase = true) -> MimeTypes.AUDIO_MP4
            url.endsWith(".aac", ignoreCase = true) -> MimeTypes.AUDIO_AAC
            url.endsWith(".ogg", ignoreCase = true) -> MimeTypes.AUDIO_OGG
            url.endsWith(".flac", ignoreCase = true) -> MimeTypes.AUDIO_FLAC
            else -> MimeTypes.VIDEO_MP4
        }
    }
}
