// FILE: app/src/main/java/com/noslop/app/data/SavedSources.kt
package com.noslop.app.data

import com.noslop.app.feeds.BuiltInSource

/** What has to change in the saved sources to match the built-in library. */
internal data class SavedSourceChanges(
    val updated: List<FeedSource>,
    val retired: List<FeedSource>,
    /** NOSLOP_REDDIT_RETIRED_V1: library sources that take the place of retired rows. */
    val added: List<FeedSource> = emptyList()
)

/**
 * A saved row holds its own copy of a built-in source's address, title, type and category, so a fix in
 * the library never reached an existing install, and a source removed from the library kept being
 * fetched. Rows of built-in sources take their details from the library and keep everything the user
 * owns, such as whether the source is switched on. Rows of [retiredIds] go. Sources the user added
 * have ids of their own and are left alone.
 *
 * NOSLOP_REDDIT_RETIRED_V1: a retired row listed in [replacedBy] hands its place to those library
 * sources that aren't saved yet: they are added, switched on if any row they replace was on. Without
 * this, a category whose only feeds were retired would lose them on an existing install, because new
 * library sources are otherwise saved only during onboarding.
 */
internal fun savedSourceChanges(
    saved: List<FeedSource>,
    library: List<BuiltInSource>,
    retiredIds: Set<String>,
    replacedBy: Map<String, List<String>> = emptyMap()
): SavedSourceChanges {
    val byId = library.associateBy { it.id }
    val updated = saved.mapNotNull { row ->
        val source = byId[row.id] ?: return@mapNotNull null
        val current = row.copy(url = source.url, title = source.title, feedType = source.feedType, category = source.category)
        current.takeIf { it != row }
    }
    val retired = saved.filter { it.id !in byId && it.id in retiredIds }
    val savedIds = saved.map { it.id }.toSet()
    val added = linkedMapOf<String, FeedSource>()
    for (row in retired) {
        for (id in replacedBy[row.id].orEmpty()) {
            val source = byId[id] ?: continue
            if (id in savedIds) continue
            val earlier = added[id]
            added[id] = FeedSource(
                id = source.id,
                url = source.url,
                title = source.title,
                feedType = source.feedType,
                category = source.category,
                isActive = row.isActive || earlier?.isActive == true,
                addedDuringOnboarding = row.addedDuringOnboarding || earlier?.addedDuringOnboarding == true
            )
        }
    }
    return SavedSourceChanges(updated, retired, added.values.toList())
}

/** [sourceIds] without the sources the user switched off. A source with no saved row is not off. */
internal fun withoutSwitchedOff(sourceIds: List<String>, saved: List<FeedSource>): List<String> {
    val off = saved.filterNot { it.isActive }.map { it.id }.toSet()
    return sourceIds.filter { it !in off }
}
