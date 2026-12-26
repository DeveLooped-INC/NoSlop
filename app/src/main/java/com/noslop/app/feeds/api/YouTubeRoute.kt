package com.noslop.app.feeds.api

import com.noslop.app.data.FeedItem

/**
 * --- NOSLOP_YT_TOR_OFF_ONLY_V1 ---
 * YouTube is a source only with Route Clearnet via Tor off. Since December 2026 YouTube refuses Tor exits
 * ("Sign in to confirm you're not a bot"): every exit tried, for every client, with visitor data or without
 * (TECHNICAL_REFERENCE §16.85, §16.86). Asking anyway cost each YouTube slide up to a minute and a couple of
 * dozen circuits before it said unavailable. So with Tor on, NoSlop asks YouTube for nothing (no search, no
 * creator videos, no channel dates, no stream) and keeps YouTube items out of the feed; with Tor off it is a
 * source as before. History, Liked, Saved and My Content still list YouTube items, and a YouTube link a
 * contact shares is still shown: playing one over Tor says why it can't play.
 *
 * NOSLOP_PLAY_NO_YOUTUBE_V1 (owner decision, 2026-12-25): the Google Play build has no YouTube at all, whatever the
 * route. Google can refuse an app for using another service against that service's terms.
 */
internal object YouTubeRoute {

    /** False in the Google Play build. */
    const val inThisBuild: Boolean = com.noslop.app.BuildConfig.ENABLE_YOUTUBE

    /** Whether YouTube is asked for anything: only with Route Clearnet via Tor off, and never in the Play build. */
    fun available(
        useTorForClearnet: Boolean = com.noslop.app.net.HttpClientProvider.useTorForClearnet,
        inBuild: Boolean = inThisBuild
    ): Boolean = inBuild && !useTorForClearnet

    /** A link to a YouTube video (not to a channel or another YouTube page). */
    fun isYouTubeLink(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        return (lower.contains("youtube.com") || lower.contains("youtu.be") || lower.contains("youtube-nocookie.com")) &&
            YouTubeInternalClient.extractVideoId(url) != null
    }

    /** A feed item that is a YouTube video. */
    fun isYouTube(item: FeedItem): Boolean =
        item.apiSource == "youtube" || isYouTubeLink(item.mediaUrl) || isYouTubeLink(item.url)
}
