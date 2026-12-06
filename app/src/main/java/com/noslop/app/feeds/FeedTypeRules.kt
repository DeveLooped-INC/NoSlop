// FILE: app/src/main/java/com/noslop/app/feeds/FeedTypeRules.kt
package com.noslop.app.feeds

/**
 * --- NOSLOP_FEED_TYPES_V1 ---
 * Which feeds get their own reading rules.
 *
 * A photo stream's image is the item itself, where a news feed's image only illustrates an article.
 * (Reddit feeds had their own parser until Reddit closed its RSS; NOSLOP_REDDIT_RETIRED_V1.)
 */
internal val PHOTO_STREAM_SOURCE_IDS = setOf("flickr-explore")

internal fun isPhotoStreamFeed(sourceId: String, feedUrl: String?): Boolean =
    sourceId in PHOTO_STREAM_SOURCE_IDS ||
        feedUrl?.lowercase()?.contains("flickr.com/services/feeds/") == true

/** Set once the one-off repair of rows stored before these rules has run. */
internal const val FEED_TYPES_REPAIR_SETTING = "feed_types_repair_v1"
