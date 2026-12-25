package com.noslop.app.feeds

/**
 * NOSLOP_ALL_FILTERS_ADJUSTABLE_V1: the content filters that are asked of a source or applied to what it
 * sends, each a switch under Settings > Content > Filtering & Content Mix (owner decision, 2026-12-24: every
 * filter is the user's to change). The keyword lists are the other half (PreferencesRepository). A new
 * filter gets a switch here; none is built in.
 */
data class SourceFilters(
    /** Leaves out religious content: the religious keywords, and the Archive's religion collections. */
    val religion: Boolean = true,
    /** Leaves out adult uploads at Flickr (word list) and Openverse (its own marking). */
    val adult: Boolean = true,
    /** Leaves what the Internet Archive itself plays down out of its default lists. */
    val archivePlayedDown: Boolean = true,
    /** Leaves out machine-made YouTube copies on the Internet Archive. */
    val archiveYouTubeCopies: Boolean = true
) {
    companion object {
        /** The saved switches, set before every sync and search; the defaults until then. */
        @Volatile var current: SourceFilters = SourceFilters()
    }
}
