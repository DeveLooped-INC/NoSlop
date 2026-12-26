package com.noslop.app.ui.react

import com.noslop.app.data.MeshPost
import com.noslop.app.feeds.api.YouTubeRoute

/**
 * NOSLOP_REACT_VIDEO_V1: what can be reacted to with a video, and who may see the result.
 *
 * A reaction carries a copy of the original, so it keeps the original's privacy: a reaction to a friends-only
 * post is friends-only. It reaches the friends of whoever made it, that is friends of the author's friends, and
 * must go no further, so nobody can react to such a reaction. It is known by its media id, which starts with
 * the name of the file it was made from ([FRIENDS_PREFIX]) and travels with the post. A reaction to a public
 * original is an ordinary post: its author chooses.
 */
object ReactRules {
    const val PUBLIC_PREFIX = "react_public_"
    const val FRIENDS_PREFIX = "react_friends_"

    /** The longest reaction. */
    const val MAX_MS = 180_000L

    enum class Kind { VIDEO, AUDIO }

    /** What a slide shows, decided as the feed cards decide it; null when there is nothing to play. */
    fun kindOf(mediaType: String?, url: String?): Kind? {
        if (url.isNullOrBlank()) return null
        val video = listOf(".mp4", ".mkv", ".m3u8", "youtube", "vimeo", "archive.org/embed")
        val audio = listOf(".mp3", ".wav", ".m4a", ".aac", ".ogg", ".flac")
        return when {
            mediaType == "video" || video.any { url.contains(it) } -> Kind.VIDEO
            mediaType == "audio" || audio.any { url.contains(it) } -> Kind.AUDIO
            else -> null
        }
    }

    /** A YouTube video can't be reacted to where it can't be played (over Tor, or in the Google Play build). */
    fun isReachable(url: String?, youTubeAvailable: Boolean = YouTubeRoute.available()): Boolean =
        youTubeAvailable || !YouTubeRoute.isYouTubeLink(url)

    fun fileName(friendsOnly: Boolean, atMs: Long): String =
        (if (friendsOnly) FRIENDS_PREFIX else PUBLIC_PREFIX) + atMs + ".mp4"

    fun isReactionFile(name: String): Boolean = name.startsWith(PUBLIC_PREFIX) || name.startsWith(FRIENDS_PREFIX)

    /** Media posted from a reaction to something friends-only, whoever posted it. */
    fun isFriendsOnlyReaction(mediaUrl: String?): Boolean =
        mediaUrl?.substringAfterLast("/")?.contains(FRIENDS_PREFIX) == true

    /** NOSLOP_REACT_TAP_V1: what a tap on the original (or on its button) does. */
    enum class Tap { PLAY, PAUSE, PLAY_AGAIN }

    /**
     * [wantsToPlay] is the player's playWhenReady, not whether it is moving: a tap while a stream loads must pause it.
     * It stays true at the end of the original, where Media3's play() does nothing: from there it starts again.
     */
    fun onTap(ended: Boolean, wantsToPlay: Boolean): Tap = when {
        ended -> Tap.PLAY_AGAIN
        wantsToPlay -> Tap.PAUSE
        else -> Tap.PLAY
    }

    /** Below this height (a phone on its side) the hints give their room to the picture and the buttons. */
    fun hasRoomForHints(screenHeightDp: Int): Boolean = screenHeightDp >= 480

    fun mayReactTo(post: MeshPost): Boolean = post.privacy != "friends" || !isFriendsOnlyReaction(post.mediaUrl)
}

/** The original a reaction is made to. [url] is what the slide plays, [link] its own page if it has one. */
data class ReactTarget(
    val url: String,
    val kind: ReactRules.Kind,
    val title: String,
    val link: String?,
    val thumbnailUrl: String?,
    val thumbnailB64: String?,
    val friendsOnly: Boolean
)

/** A finished reaction on its way to the post window. */
data class FinishedReaction(val file: java.io.File, val text: String, val friendsOnly: Boolean)
