package com.noslop.app

/**
 * NOSLOP_PLAY_CONTENT_LOCK_V1: in the Google Play build adult and religious content always stays out (owner
 * decision, 2026-12-25). Settings has no switches for them there, only a line that says so, and a choice saved
 * by a restored backup is ignored. In the GitHub build every filter is the user's, as before. This covers what
 * the clearnet aggregator brings; what people post on the mesh has its own filters.
 */
object ContentFilterLock {
    const val locked: Boolean = BuildConfig.LOCK_CONTENT_FILTERS
}
