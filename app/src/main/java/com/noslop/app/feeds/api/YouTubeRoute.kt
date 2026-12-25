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
 */
internal object YouTubeRoute {

    /** Whether YouTube is asked for anything: only with Route Clearnet via Tor off. */
    fun available(useTorForClearnet: Boolean = com.noslop.app.net.HttpClientProvider.useTorForClearnet): Boolean =
        !useTorForClearnet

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
