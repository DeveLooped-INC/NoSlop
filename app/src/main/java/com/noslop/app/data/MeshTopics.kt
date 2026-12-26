package com.noslop.app.data

import androidx.annotation.Keep
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import java.util.Locale

/**
 * NOSLOP_MESH_TOPICS_V1 — what a creator node says it is about: one category, a few genres, a flair (a
 * short label of its own, an emoji say) and free tags. Set on the Studio page (stored in the creator
 * profile, [UserProfile.topics]), sent in the creator's ANNOUNCE_DISCOVERABLE (signed form v3, see
 * SigningPayloads.announceDiscoverableV3), and kept per peer in `peers.creatorTopics` (JSON).
 *
 * Category and genres come from fixed lists ([MeshTopics.CATEGORIES], [MeshTopics.GENRES]) so they can
 * be matched exactly and translated; they travel in English. Tags are free: lower case, no `#`, letters,
 * digits, `-` and `_`.
 */
@Keep
data class CreatorTopics(
    @SerializedName("category") val category: String = "",
    @SerializedName("genres") val genres: List<String> = emptyList(),
    @SerializedName("flair") val flair: String = "",
    @SerializedName("tags") val tags: List<String> = emptyList()
) {
    val isEmpty: Boolean
        get() = category.isBlank() && genres.isEmpty() && flair.isBlank() && tags.isEmpty()
}

/**
 * NOSLOP_MESH_TOPICS_V1 — what this node wants from the mesh: categories, genres and tags, chosen in
 * onboarding and in Settings → Content → Mesh Preferences. Stored inside [MeshFilterSettings]. Empty
 * means everything. They decide which public posts from creators who aren't contacts are left out
 * ([MeshTopics.keepsPost], at the firewall), and which discovered creator nodes the DMs tab lists.
 */
@Keep
data class MeshPreferences(
    @SerializedName("categories") val categories: List<String> = emptyList(),
    @SerializedName("genres") val genres: List<String> = emptyList(),
    @SerializedName("tags") val tags: List<String> = emptyList()
) {
    val isEmpty: Boolean
        get() = categories.isEmpty() && genres.isEmpty() && tags.isEmpty()
}

object MeshTopics {
    /** What a creator node mostly makes. English keys; shown translated. */
    val CATEGORIES: List<String> = listOf(
        "Music", "Video", "Podcasts", "Art", "Photography", "Writing", "News", "Education", "Technology",
        "Science", "Gaming", "Lifestyle", "Health", "Travel", "Comedy", "Sports", "Privacy & Security",
        "Open Source", "Other"
    )

    /** Its genres: the music genres and the video genres of the clearnet onboarding, in one list. */
    val GENRES: List<String> = listOf(
        "Electronic", "Ambient", "Rock", "Lo-Fi", "Classical", "Hip-Hop", "Jazz", "Pop", "Metal", "R&B",
        "Country", "Reggae", "Blues", "Indie", "Soul", "Punk", "Documentary", "Entertainment", "Animation",
        "Film & Cinema", "DIY & How-To", "Music Videos", "Tech"
    )

    const val MAX_GENRES = 5
    const val MAX_TAGS = 8
    const val MAX_TAG_LENGTH = 24
    const val MAX_FLAIR_LENGTH = 24

    /** The most categories, genres and tags a node may prefer (each). */
    const val MAX_PREFERENCES = 30

    private val TAG_CHARS = Regex("[^\\p{L}\\p{N}_-]")
    private val HASHTAG = Regex("#([\\p{L}\\p{N}_-]{2,$MAX_TAG_LENGTH})")

    /** A tag as stored and compared: lower case, no `#`, only letters, digits, `-` and `_`; null if too short or long. */
    fun normalizeTag(raw: String): String? {
        val t = raw.trim().trimStart('#').lowercase(Locale.ROOT).replace(TAG_CHARS, "")
        return t.takeIf { it.length in 2..MAX_TAG_LENGTH }
    }

    /** Tags typed in one field, separated by commas or spaces: normalised, without repeats, at most [limit]. */
    fun parseTags(text: String, limit: Int = MAX_TAGS): List<String> =
        text.split(',', ' ', '\n', '\t').mapNotNull { normalizeTag(it) }.distinct().take(limit)

    /** The `#tags` in a post's text, normalised. */
    fun hashtags(content: String?): Set<String> =
        if (content.isNullOrBlank()) emptySet()
        else HASHTAG.findAll(content).mapNotNull { normalizeTag(it.groupValues[1]) }.toSet()

    /** A flair on one line, at most [MAX_FLAIR_LENGTH] characters (whole emoji kept). */
    fun cleanFlair(raw: String): String {
        val line = raw.replace(Regex("\\s+"), " ").trim()
        if (line.codePointCount(0, line.length) <= MAX_FLAIR_LENGTH) return line
        return line.substring(0, line.offsetByCodePoints(0, MAX_FLAIR_LENGTH)).trim()
    }

    /** Only what the lists allow, within the limits. Used on what we send and on what we receive. */
    fun clean(t: CreatorTopics): CreatorTopics = CreatorTopics(
        category = t.category.trim().takeIf { it in CATEGORIES } ?: "",
        genres = t.genres.map { it.trim() }.filter { it in GENRES }.distinct().take(MAX_GENRES),
        flair = cleanFlair(t.flair),
        tags = t.tags.mapNotNull { normalizeTag(it) }.distinct().take(MAX_TAGS)
    )

    fun clean(p: MeshPreferences): MeshPreferences = MeshPreferences(
        categories = p.categories.map { it.trim() }.filter { it in CATEGORIES }.distinct().take(MAX_PREFERENCES),
        genres = p.genres.map { it.trim() }.filter { it in GENRES }.distinct().take(MAX_PREFERENCES),
        tags = p.tags.mapNotNull { normalizeTag(it) }.distinct().take(MAX_PREFERENCES)
    )

    /** The topics from the parts of an announce (null parts are empty). */
    fun fromParts(category: String?, genres: List<String>?, flair: String?, tags: List<String>?): CreatorTopics =
        clean(CreatorTopics(category ?: "", genres.orEmpty().filterNotNull(), flair ?: "", tags.orEmpty().filterNotNull()))

    /** A peer's stored topics as JSON, or null when there are none. */
    fun toJson(t: CreatorTopics): String? {
        val c = clean(t)
        if (c.isEmpty) return null
        return JsonObject().apply {
            addProperty("category", c.category)
            add("genres", JsonArray().apply { c.genres.forEach { add(it) } })
            addProperty("flair", c.flair)
            add("tags", JsonArray().apply { c.tags.forEach { add(it) } })
        }.toString()
    }

    /**
     * Stored topics (a peer's `creatorTopics`, or a creator profile's `topics`) back, cleaned; null when
     * there are none or they can't be read. Read by hand, so a missing or null list is simply empty.
     */
    fun fromJson(json: String?): CreatorTopics? {
        if (json.isNullOrBlank()) return null
        return try {
            val o = JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject ?: return null
            fun str(k: String) = o.get(k)?.takeIf { it.isJsonPrimitive }?.asString
            fun list(k: String) = o.get(k)?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { e -> e.takeIf { it.isJsonPrimitive }?.asString } ?: emptyList()
            fromParts(str("category"), list("genres"), str("flair"), list("tags")).takeIf { !it.isEmpty }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Whether a creator's topics, and the tags of one of its posts, meet the preferences: the category
     * is one preferred, or a genre is, or a tag is. Empty preferences meet everything.
     */
    fun matches(prefs: MeshPreferences, topics: CreatorTopics?, postTags: Set<String> = emptySet()): Boolean {
        if (prefs.isEmpty) return true
        val t = topics ?: CreatorTopics()
        if (t.category.isNotBlank() && t.category in prefs.categories) return true
        if (t.genres.any { it in prefs.genres }) return true
        val tags = t.tags.toSet() + postTags
        return tags.any { it in prefs.tags }
    }

    /**
     * The firewall rule for an incoming post. Kept when there are no preferences, when its author is
     * us or a contact (ACCEPTED, followed creators included), and when it is friends-only (only
     * contacts send those).
     *
     * NOSLOP_MESH_UNKNOWN_TOPICS_V1: also kept when its author is not known to have topics. Only a creator
     * node can set them, so a person who isn't a creator has no way to match, nor has a creator on an older
     * version or one hosted by a Home HUB (which announces without topics): choosing one category used to
     * silence all of them, and to stop their posts from being passed on.
     *
     * What is left: a public post by a creator who isn't a contact and did say what it makes. It is kept when
     * those topics or the post's own `#tags` meet the preferences; otherwise it is dropped and not passed on.
     */
    fun keepsPost(
        prefs: MeshPreferences,
        privacy: String?,
        authorIsSelfOrContact: Boolean,
        authorTopics: CreatorTopics?,
        content: String?
    ): Boolean {
        if (prefs.isEmpty || authorIsSelfOrContact) return true
        if (privacy == "friends") return true
        if (authorTopics == null || authorTopics.isEmpty) return true
        return matches(prefs, authorTopics, hashtags(content))
    }

    /**
     * Whether the DMs tab lists a discovered node under the preferences: one whose announced topics
     * match them or that announced none (as for posts, [keepsPost]), and the official NoSlop node always
     * (the DM tutorial points at it).
     */
    fun listsNode(prefs: MeshPreferences, peer: Peer, isOfficial: Boolean): Boolean =
        isOfficial || prefs.isEmpty || (peer.topics?.let { matches(prefs, it) } ?: true)

    /** Whether a peer counts as a contact for [keepsPost]. */
    fun isContact(peer: Peer?): Boolean = peer?.relationship == PeerRelationship.ACCEPTED

    /**
     * Words a search can find a creator's posts by: its category and genres (in English and in the app's
     * language), its flair and its tags (with and without `#`).
     */
    fun searchText(topics: CreatorTopics?, translate: (String) -> String = { it }): String {
        val t = topics ?: return ""
        val parts = mutableListOf<String>()
        listOf(t.category).filter { it.isNotBlank() }.plus(t.genres).forEach { parts += it; parts += translate(it) }
        if (t.flair.isNotBlank()) parts += t.flair
        t.tags.forEach { parts += "#$it"; parts += it }
        return parts.joinToString(" ").lowercase()
    }
}

/** This peer's topics from its last signed announce, or null. */
val Peer.topics: CreatorTopics?
    get() = MeshTopics.fromJson(creatorTopics)
