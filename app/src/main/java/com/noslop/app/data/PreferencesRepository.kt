package com.noslop.app.data

import com.noslop.app.debug.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Persists the user's **content preferences** that steer the feed/API pipeline:
 * selected categories, per-category keywords, negative keywords, language, music/video
 * genres, creator keywords, and the editable [UserProfile].
 *
 * Architecture:
 * - Extracted from the former `NoSlopRepository` god-object (Phase 0, Stage 0.3) as one cohesive,
 *   self-contained domain. It owns NO reactive state, coroutine scope, or mesh/transport references —
 *   it is a thin, stateless persistence layer over [AppSettingDao].
 * - All values are stored in the `app_settings` key/value table, JSON-encoded where structured.
 * - `NoSlopRepository` keeps identical public methods that delegate here, so callers are unchanged.
 *
 * WHY a [FeedDao] dependency: [getUserSelectedCategories] falls back to deriving categories from the
 * currently-active feed sources when the user has not explicitly stored a selection.
 *
 * Behavior is a verbatim move from the original repository — no logic changes (ADR-004).
 */
class PreferencesRepository(
    private val appSettingDao: AppSettingDao,
    private val feedDao: FeedDao,
    /** NOSLOP_PLAY_CONTENT_LOCK_V1 (tests set it both ways) */
    private val filtersLocked: Boolean = com.noslop.app.ContentFilterLock.locked,
) {
    private val TAG = "PREFERENCES"

    companion object {
        private const val FILTERS_VISIBLE_KEY = "negative_keywords_all_visible"
        private const val ARCHIVE_SKIP_KEY = "archive_skip_played_down"
        private const val ARCHIVE_YT_KEY = "archive_skip_youtube_copies"
        private const val RELIGION_KEY = "filter_religious_content"
        private const val ADULT_KEY = "filter_adult_at_sources"
        private const val RELIGIOUS_KEYWORDS_KEY = "religious_keywords"

        private val AD_KEYWORDS = listOf("advertisement", "ad", "advert", "commercial", "best deal", "coupon", "promo code")
        /** Applied without being shown until 0.8.9-alpha. */
        private val FORMERLY_HIDDEN_KEYWORDS = listOf("nude", "porn", "murder", "rape", "gore", "nsfw", "sex", "kill")
        /** Exact titles and one slur, not topics: documentaries about the same history must stay. */
        private val CONTENT_KEYWORDS = listOf("traces of death", "banned from television", "europa the last battle", "holohoax")

        /** The negative keywords of a new install; Settings shows them and can bring them back. */
        val DEFAULT_NEGATIVE_KEYWORDS: List<String> = AD_KEYWORDS + FORMERLY_HIDDEN_KEYWORDS + CONTENT_KEYWORDS

        /**
         * Religious content of every faith: scripture, sermons, worship and recitation. Words that mostly
         * appear in news, history, names and everyday speech are left out on purpose (church, islam,
         * christian, prayer, god, rabbi, ramadan): articles about religion are not religious content.
         */
        val DEFAULT_RELIGIOUS_KEYWORDS: List<String> = listOf(
            // any faith
            "sermon", "sermons", "scripture", "scriptures", "worship", "devotional", "devotionals", "daily prayer", "night prayer",
            // Christianity
            "bible", "gospel", "jesus", "holy spirit", "psalm", "psalms", "rosary", "catechism", "book of mormon",
            "christian music", "christian rock", "christian worship",
            // Islam
            "quran", "qur'an", "qur\u2019an", "koran", "quranic", "hadith", "allah", "surah", "tafsir", "tafseer", "nasheed", "nasheeds",
            "khutbah", "adhan", "prophet muhammad",
            // Judaism
            "torah", "talmud", "kabbalah", "shiur",
            // Hinduism
            "bhagavad gita", "bhajan", "bhajans", "kirtan", "satsang", "hare krishna", "vedas",
            // Buddhism
            "dharma talk", "sutra", "sutras", "buddhist chant", "buddhist chants",
            // Sikhism
            "gurbani", "guru granth sahib", "waheguru",
            // the Bible, the Quran and sermons in the app's other languages
            "biblia", "b\u00edblia", "bibel", "bijbel", "bibbia", "bibeln", "biblie", "\u0431\u0438\u0431\u043b\u0438\u044f", "\u0431\u0456\u0431\u043b\u0456\u044f",
            "kinh th\u00e1nh", "\u8056\u66f8", "\u5723\u7ecf", "\uc131\uacbd", "\u092c\u093e\u0907\u092c\u0932", "\u0627\u0644\u0625\u0646\u062c\u064a\u0644",
            "coran", "cor\u00e1n", "corano", "alcor\u00e3o", "kuran", "kur'an", "kor\u00e1n", "\u043a\u043e\u0440\u0430\u043d", "\u0627\u0644\u0642\u0631\u0622\u0646", "\u0642\u0631\u0622\u0646",
            "\u0915\u0941\u0930\u093e\u0928", "\u53e4\u5170\u7ecf", "\u30b3\u30fc\u30e9\u30f3", "\ucf54\ub780",
            "predigt", "serm\u00f3n", "serm\u00e3o", "preek", "predikan", "kazanie", "\u043f\u0440\u043e\u043f\u043e\u0432\u0435\u0434\u044c", "\u062e\u0637\u0628\u0629"
        )

        /** NOSLOP_PLAY_CONTENT_LOCK_V1: always in use where the filters are locked. */
        val ADULT_KEYWORDS: List<String> = listOf("nude", "porn", "nsfw", "sex")

        /** See [getActiveKeywords]. */
        fun activeKeywords(
            negative: List<String>, religious: List<String>, religionOff: Boolean,
            locked: Boolean = com.noslop.app.ContentFilterLock.locked
        ): List<String> {
            val own = if (religionOff) negative + religious else negative
            return (if (locked) own + ADULT_KEYWORDS + DEFAULT_RELIGIOUS_KEYWORDS else own).distinctBy { it.lowercase() }
        }

        /** A comma-separated list as typed: trimmed, without blanks and repeats. */
        fun parseKeywords(text: String): List<String> =
            text.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
    }

    // --- Categories ---

    /** Save the user's selected categories (chosen during onboarding or in settings). */
    suspend fun saveSelectedCategories(categories: List<String>) = withContext(Dispatchers.IO) {
        val json = com.noslop.app.util.Json.gson.toJson(categories)
        appSettingDao.insertSetting(AppSetting("selected_categories", json))
        Logger.info(TAG, "Saved ${categories.size} user categories")
    }

    /**
     * Get the user's selected categories.
     * Falls back to deriving from active feed sources if not explicitly stored.
     */
    suspend fun getUserSelectedCategories(): List<String> = withContext(Dispatchers.IO) {
        // NOSLOP_REDDIT_RETIRED_V1: a retired category (Reddit) saved before it went is ignored, so it
        // never reaches the API pipeline, where an unknown category becomes a search for its name.
        val retired = com.noslop.app.feeds.SourceLibrary.retiredCategories
        val json = appSettingDao.getSetting("selected_categories")
        if (!json.isNullOrBlank()) {
            try {
                parseStringList(json)?.let { list -> return@withContext list.filterNot { it in retired } }
            } catch (e: Exception) {
                com.noslop.app.debug.Logger.warn("PREFERENCES", "Stored setting 'selected_categories' is unreadable; using the default: ${e.message}")
            }
        }
        // Fallback: derive from active sources
        feedDao.getActiveSourcesList().mapNotNull { it.category }.distinct().filterNot { it in retired }
    }

    // --- Per-category keywords ---

    /** Save user keywords for a specific category (for targeted API searches). */
    suspend fun saveKeywordsForCategory(category: String, keywords: List<String>) = withContext(Dispatchers.IO) {
        val json = com.noslop.app.util.Json.gson.toJson(keywords)
        appSettingDao.insertSetting(AppSetting("keywords_$category", json))
    }

    /** Get user keywords for a category. Returns empty list if none set. */
    suspend fun getUserKeywordsForCategory(category: String): List<String> = withContext(Dispatchers.IO) {
        val json = appSettingDao.getSetting("keywords_$category")
        if (!json.isNullOrBlank()) {
            try {
                parseStringList(json)?.let { return@withContext it }
            } catch (e: Exception) {
                com.noslop.app.debug.Logger.warn("PREFERENCES", "Stored setting 'keywords_$category' is unreadable; using the default: ${e.message}")
            }
        }
        emptyList()
    }

    // --- Negative keywords ---

    private val negativeKeywordsLock = kotlinx.coroutines.sync.Mutex()

    /** Save the user's negative (block) keywords as a raw comma-separated string. */
    suspend fun saveUserNegativeKeywords(keywords: String) = withContext(Dispatchers.IO) {
        negativeKeywordsLock.lock()
        try {
            appSettingDao.insertSetting(AppSetting("negative_keywords", keywords))
            appSettingDao.insertSetting(AppSetting(FILTERS_VISIBLE_KEY, "true"))
        } finally {
            negativeKeywordsLock.unlock()
        }
    }

    /**
     * Get the user's negative keywords, parsed and trimmed into a list: everything that is filtered by
     * keyword, all of it shown in Settings and removable (NOSLOP_VISIBLE_FILTERS_V1). Eight words used to
     * be applied on top without being shown; a list saved before that gets them added, once.
     */
    suspend fun getUserNegativeKeywords(): List<String> = withContext(Dispatchers.IO) {
        negativeKeywordsLock.lock()
        try {
            val stored = appSettingDao.getSetting("negative_keywords")
                ?: return@withContext DEFAULT_NEGATIVE_KEYWORDS
            val own = parseKeywords(stored)
            if (appSettingDao.getSetting(FILTERS_VISIBLE_KEY) == "true") return@withContext own
            val merged = parseKeywords((own + FORMERLY_HIDDEN_KEYWORDS + CONTENT_KEYWORDS).joinToString(","))
            appSettingDao.insertSetting(AppSetting("negative_keywords", merged.joinToString(", ")))
            appSettingDao.insertSetting(AppSetting(FILTERS_VISIBLE_KEY, "true"))
            merged
        } finally {
            negativeKeywordsLock.unlock()
        }
    }

    // --- Religious content and the filters at the sources (NOSLOP_ALL_FILTERS_ADJUSTABLE_V1) ---

    /** The words that mark religious content; used while [com.noslop.app.feeds.SourceFilters.religion] is on. */
    suspend fun getReligiousKeywords(): List<String> = withContext(Dispatchers.IO) {
        appSettingDao.getSetting(RELIGIOUS_KEYWORDS_KEY)?.let { parseKeywords(it) } ?: DEFAULT_RELIGIOUS_KEYWORDS
    }

    suspend fun saveReligiousKeywords(keywords: String) = withContext(Dispatchers.IO) {
        appSettingDao.insertSetting(AppSetting(RELIGIOUS_KEYWORDS_KEY, keywords))
    }

    /** Every filter switch; each is on until the user turns it off. */
    suspend fun getSourceFilters(): com.noslop.app.feeds.SourceFilters = withContext(Dispatchers.IO) {
        suspend fun on(key: String) = appSettingDao.getSetting(key) != "false"
        com.noslop.app.feeds.SourceFilters(
            religion = filtersLocked || on(RELIGION_KEY), adult = filtersLocked || on(ADULT_KEY),
            archivePlayedDown = on(ARCHIVE_SKIP_KEY), archiveYouTubeCopies = on(ARCHIVE_YT_KEY)
        )
    }

    suspend fun saveSourceFilters(filters: com.noslop.app.feeds.SourceFilters) = withContext(Dispatchers.IO) {
        appSettingDao.insertSetting(AppSetting(RELIGION_KEY, filters.religion.toString()))
        appSettingDao.insertSetting(AppSetting(ADULT_KEY, filters.adult.toString()))
        appSettingDao.insertSetting(AppSetting(ARCHIVE_SKIP_KEY, filters.archivePlayedDown.toString()))
        appSettingDao.insertSetting(AppSetting(ARCHIVE_YT_KEY, filters.archiveYouTubeCopies.toString()))
    }

    /** All the keywords in use now: the negative keywords, and the religious ones while their switch is on. */
    suspend fun getActiveKeywords(): List<String> =
        activeKeywords(getUserNegativeKeywords(), getReligiousKeywords(), getSourceFilters().religion, filtersLocked)

    // --- Language ---

    /** Save the user's language preference (comma-separated language codes). */
    suspend fun saveLanguagePreference(language: String) = withContext(Dispatchers.IO) {
        appSettingDao.insertSetting(AppSetting("language_preference", language))
    }

    /** Get the user's language preference, defaulting to "en". */
    suspend fun getLanguagePreference(): String = withContext(Dispatchers.IO) {
        appSettingDao.getSetting("language_preference") ?: "en"
    }

    // --- Genres ---

    /** Save the user's selected music genres. */
    suspend fun saveSelectedMusicGenres(genres: List<String>) = withContext(Dispatchers.IO) {
        val json = com.noslop.app.util.Json.gson.toJson(genres)
        appSettingDao.insertSetting(AppSetting("selected_music_genres", json))
    }

    /** Get the user's selected music genres. Returns empty list if none set. */
    suspend fun getSelectedMusicGenres(): List<String> = withContext(Dispatchers.IO) {
        val json = appSettingDao.getSetting("selected_music_genres")
        if (!json.isNullOrBlank()) {
            try {
                parseStringList(json)?.let { return@withContext it }
            } catch (e: Exception) {
                com.noslop.app.debug.Logger.warn("PREFERENCES", "Stored setting 'selected_music_genres' is unreadable; using the default: ${e.message}")
            }
        }
        emptyList()
    }

    /** Save the user's selected video genres. */
    suspend fun saveSelectedVideoGenres(genres: List<String>) = withContext(Dispatchers.IO) {
        val json = com.noslop.app.util.Json.gson.toJson(genres)
        appSettingDao.insertSetting(AppSetting("selected_video_genres", json))
    }

    /** Get the user's selected video genres. Returns empty list if none set. */
    suspend fun getSelectedVideoGenres(): List<String> = withContext(Dispatchers.IO) {
        val json = appSettingDao.getSetting("selected_video_genres")
        if (!json.isNullOrBlank()) {
            try {
                parseStringList(json)?.let { return@withContext it }
            } catch (e: Exception) {
                com.noslop.app.debug.Logger.warn("PREFERENCES", "Stored setting 'selected_video_genres' is unreadable; using the default: ${e.message}")
            }
        }
        emptyList()
    }

    // --- Creator keywords ---

    /**
     * Save the user's creator/channel keyword list.
     * These are passed directly as search terms into the API pipeline alongside category keywords.
     * Stored as a flat comma-separated string (same scheme as negative_keywords) for simplicity.
     */
    suspend fun saveCreatorKeywords(keywords: String) = withContext(Dispatchers.IO) {
        appSettingDao.insertSetting(AppSetting("creator_keywords", keywords))
    }

    /**
     * Get the user's creator/channel keyword list as a parsed List<String>.
     * Returns empty list if not set.
     */
    suspend fun getCreatorKeywords(): List<String> = withContext(Dispatchers.IO) {
        val str = appSettingDao.getSetting("creator_keywords") ?: ""
        str.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }

    // --- User profile ---

    /** Persist the editable [UserProfile] (display fields, avatar) as JSON. */
    suspend fun saveUserProfile(profile: UserProfile) = withContext(Dispatchers.IO) {
        val json = com.noslop.app.util.Json.gson.toJson(profile)
        appSettingDao.insertSetting(AppSetting("user_profile", json))
    }

    /** Load the [UserProfile], returning a default empty profile if none/invalid is stored. */
    suspend fun getUserProfile(): UserProfile = withContext(Dispatchers.IO) {
        val json = appSettingDao.getSetting("user_profile")
        if (!json.isNullOrBlank()) {
            try {
                return@withContext com.noslop.app.util.Json.gson.fromJson(json, UserProfile::class.java)
            } catch (e: Exception) {
                com.noslop.app.debug.Logger.warn("PREFERENCES", "Stored user profile is unreadable; using an empty profile: ${e.message}")
            }
        }
        UserProfile() // Default empty profile
    }

    /** The creator identity's own profile, edited on the Studio page (blank fields fall back to the personal one). */
    suspend fun saveCreatorProfile(profile: UserProfile) = withContext(Dispatchers.IO) {
        appSettingDao.insertSetting(AppSetting(CREATOR_PROFILE_KEY, com.noslop.app.util.Json.gson.toJson(profile)))
    }

    /** The creator profile; the empty profile until one is set (see [resolveSecondaryProfile]). */
    suspend fun getCreatorProfile(): UserProfile = withContext(Dispatchers.IO) {
        parseCreatorProfile(appSettingDao.getSetting(CREATOR_PROFILE_KEY))
    }

    suspend fun clearCreatorProfile() = withContext(Dispatchers.IO) {
        appSettingDao.removeSetting(CREATOR_PROFILE_KEY)
    }

    // --- Banned Channels ---

    suspend fun saveBannedChannels(channels: List<String>) = withContext(Dispatchers.IO) {
        val clean = channels.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        appSettingDao.insertSetting(AppSetting("banned_channels", clean.joinToString(",")))
    }

    suspend fun getBannedChannels(): List<String> = withContext(Dispatchers.IO) {
        val str = appSettingDao.getSetting("banned_channels") ?: ""
        str.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }

    suspend fun banChannel(channelName: String) = withContext(Dispatchers.IO) {
        if (channelName.isBlank()) return@withContext
        val current = getBannedChannels().toMutableList()
        val trimmed = channelName.trim()
        if (!current.any { it.equals(trimmed, ignoreCase = true) }) {
            current.add(trimmed)
            saveBannedChannels(current)
        }
    }

    suspend fun unbanChannel(channelName: String) = withContext(Dispatchers.IO) {
        if (channelName.isBlank()) return@withContext
        val current = getBannedChannels().filter { !it.equals(channelName.trim(), ignoreCase = true) }
        saveBannedChannels(current)
    }

    // --- Banned Mesh Nodes ---

    @androidx.annotation.Keep
    data class BannedNode(
        val publicKeyB64: String,
        val handle: String
    )

    suspend fun saveBannedNodes(nodes: List<BannedNode>) = withContext(Dispatchers.IO) {
        val json = com.noslop.app.util.Json.gson.toJson(nodes)
        appSettingDao.insertSetting(AppSetting("banned_nodes", json))
    }

    suspend fun getBannedNodes(): List<BannedNode> = withContext(Dispatchers.IO) {
        val json = appSettingDao.getSetting("banned_nodes") ?: ""
        if (json.isBlank()) return@withContext emptyList()
        try {
            // An array class, not a TypeToken (see parseStringList). BannedNode is @Keep, so its
            // field names survive R8.
            com.noslop.app.util.Json.gson.fromJson(json, Array<BannedNode?>::class.java)?.filterNotNull() ?: emptyList()
        } catch (e: Exception) {
            com.noslop.app.debug.Logger.warn("PREFERENCES", "Stored setting 'banned_nodes' is unreadable; no node is banned: ${e.message}")
            emptyList()
        }
    }

    suspend fun banNode(publicKeyB64: String, handle: String) = withContext(Dispatchers.IO) {
        if (publicKeyB64.isBlank()) return@withContext
        val current = getBannedNodes().toMutableList()
        val targetKey = publicKeyB64.trim()
        if (current.none { it.publicKeyB64 == targetKey }) {
            current.add(BannedNode(targetKey, handle.trim().ifBlank { "Node" }))
            saveBannedNodes(current)
        }
    }

    suspend fun unbanNode(publicKeyB64: String) = withContext(Dispatchers.IO) {
        if (publicKeyB64.isBlank()) return@withContext
        val targetKey = publicKeyB64.trim()
        val current = getBannedNodes().filter { it.publicKeyB64 != targetKey }
        saveBannedNodes(current)
    }

    suspend fun isNodeBanned(publicKeyB64: String): Boolean = withContext(Dispatchers.IO) {
        if (publicKeyB64.isBlank()) return@withContext false
        getBannedNodes().any { it.publicKeyB64 == publicKeyB64.trim() }
    }

    // --- Channel Creation Cut-Off Date Settings ---

    suspend fun saveChannelCutoffSettings(enabled: Boolean, year: Int, month: Int) = withContext(Dispatchers.IO) {
        appSettingDao.insertSetting(AppSetting("channel_cutoff_enabled", enabled.toString()))
        appSettingDao.insertSetting(AppSetting("channel_cutoff_year", year.toString()))
        appSettingDao.insertSetting(AppSetting("channel_cutoff_month", month.toString()))
    }

    suspend fun getChannelCutoffSettings(): Triple<Boolean, Int, Int> = withContext(Dispatchers.IO) {
        val enabled = appSettingDao.getSetting("channel_cutoff_enabled")?.let { it == "true" } ?: true
        val year = appSettingDao.getSetting("channel_cutoff_year")?.toIntOrNull() ?: 2022
        val month = appSettingDao.getSetting("channel_cutoff_month")?.toIntOrNull() ?: 1
        Triple(enabled, year, month)
    }

    /**
     * A stored JSON list of strings, or null when the stored value is JSON `null`. Parsed through an
     * array class because `object : TypeToken<List<String>>() {}` loses its type argument when R8 strips
     * the generic signature of the anonymous class, and then throws on every read (release builds only).
     */
    private fun parseStringList(json: String): List<String>? =
        com.noslop.app.util.Json.gson.fromJson(json, Array<String?>::class.java)?.filterNotNull()
}
