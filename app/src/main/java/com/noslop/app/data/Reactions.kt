package com.noslop.app.data

/**
 * NOSLOP_ONE_REACTION_TABLE_V1 — every reaction type, its emoji, and which ones are negative.
 *
 * Six screens and handlers each had their own copy of the 20-entry emoji map, and five places their own
 * "negative" set (some with "noslop", some without). The names travel the mesh and are stored, so they
 * must not change; the order is the picker's order.
 */
object Reactions {
    val POSITIVE: List<Pair<String, String>> = listOf(
        "like" to "❤️", "upvote" to "👍", "laugh" to "😂",
        "fire" to "🔥", "wow" to "😮", "celebrate" to "🎉",
        "insightful" to "💡", "clap" to "👏", "gem" to "💎"
    )
    val NEUTRAL: List<Pair<String, String>> = listOf(
        "sad" to "😢", "angry" to "😡", "shocked" to "😱",
        "thinking" to "🤔", "mindblown" to "🤯", "mindful" to "🧘"
    )
    /** The negative reactions as the picker shows them. */
    val NEGATIVE_PICKS: List<Pair<String, String>> = listOf(
        "downvote" to "👎", "slop" to "💩", "vomit" to "🤮",
        "clown" to "🤡", "noslop" to "🚫"
    )

    /** Type to emoji, in picker order. */
    val EMOJI: Map<String, String> = (POSITIVE + NEUTRAL + NEGATIVE_PICKS).toMap()

    /** Types that hide an item and count against it. "noslop" also bans the channel (NoSlopViewModel). */
    val NEGATIVE: Set<String> = NEGATIVE_PICKS.map { it.first }.toSet()

    /** The emoji for [type], or [type] itself for one this build does not know. */
    fun emojiFor(type: String): String = EMOJI[type] ?: type
}
