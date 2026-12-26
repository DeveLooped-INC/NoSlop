package com.noslop.app.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [PreferencesRepository] (extracted from NoSlopRepository in Stage 0.3).
 *
 * Verifies the persistence + decoding logic that steers the feed/API pipeline: JSON round-trips,
 * the comma-separated parsing rules, sensible defaults, tolerance of corrupt stored JSON, and the
 * "derive from active sources" fallback for selected categories.
 *
 * Pure JVM via in-memory [FakeAppSettingDao] / [FakeFeedDao] — no Robolectric.
 */
class PreferencesRepositoryTest {

    private lateinit var settings: FakeAppSettingDao
    private lateinit var feeds: FakeFeedDao
    private lateinit var repo: PreferencesRepository

    @Before
    fun setup() {
        settings = FakeAppSettingDao()
        feeds = FakeFeedDao()
        repo = PreferencesRepository(settings, feeds, filtersLocked = false)
    }

    @Test
    fun selectedCategories_roundTrip() = runBlocking {
        repo.saveSelectedCategories(listOf("Music", "Technology", "Photography"))
        assertEquals(listOf("Music", "Technology", "Photography"), repo.getUserSelectedCategories())
    }

    @Test
    fun selectedCategories_fallBackToActiveSources_whenUnset() = runBlocking {
        // Nothing stored -> derive distinct, non-null categories from active feed sources.
        feeds.activeSources = listOf(
            source(id = "1", category = "News"),
            source(id = "2", category = "News"),     // duplicate collapses
            source(id = "3", category = null),        // null is dropped
            source(id = "4", category = "Science"),
        )
        assertEquals(listOf("News", "Science"), repo.getUserSelectedCategories())
    }

    @Test
    fun selectedCategories_corruptJson_fallsBackGracefully() = runBlocking {
        settings.insertSetting(AppSetting("selected_categories", "{not valid json"))
        feeds.activeSources = listOf(source(id = "1", category = "Art"))
        // Must not throw on bad JSON; falls back to active-source derivation.
        assertEquals(listOf("Art"), repo.getUserSelectedCategories())
    }

    @Test
    fun keywordsForCategory_roundTrip_andEmptyDefault() = runBlocking {
        assertTrue(repo.getUserKeywordsForCategory("Music").isEmpty())
        repo.saveKeywordsForCategory("Music", listOf("synthwave", "lofi"))
        assertEquals(listOf("synthwave", "lofi"), repo.getUserKeywordsForCategory("Music"))
        // Keyed by category — a different category is unaffected.
        assertTrue(repo.getUserKeywordsForCategory("News").isEmpty())
    }

    @Test
    fun negativeKeywords_areTrimmedSplitAndBlanksDropped() = runBlocking {
        repo.saveUserNegativeKeywords(" spam ,, scam , ")
        assertEquals(listOf("spam", "scam"), repo.getUserNegativeKeywords())
    }

    @Test
    fun negativeKeywords_defaultWhenUnset() = runBlocking {
        assertEquals(PreferencesRepository.DEFAULT_NEGATIVE_KEYWORDS, repo.getUserNegativeKeywords())
        assertTrue(repo.getUserNegativeKeywords().containsAll(listOf("ad", "promo code", "nsfw", "kill", "europa the last battle")))
    }

    // NOSLOP_VISIBLE_FILTERS_V1
    @Test
    fun negativeKeywords_savedBeforeTheHiddenOnesWereShown_getThemOnce() = runBlocking {
        settings.insertSetting(AppSetting("negative_keywords", "spam, Sex"))
        val upgraded = repo.getUserNegativeKeywords()
        assertEquals(listOf("spam", "Sex"), upgraded.take(2))
        assertEquals("not twice", 1, upgraded.count { it.equals("sex", ignoreCase = true) })
        assertTrue(upgraded.containsAll(listOf("nude", "murder", "kill", "holohoax")))
        repo.saveUserNegativeKeywords("spam")
        assertEquals("what the user removed stays removed", listOf("spam"), repo.getUserNegativeKeywords())
        repo.saveUserNegativeKeywords("")
        assertTrue("every filter can go", repo.getUserNegativeKeywords().isEmpty())
    }

    @Test
    fun everyFilterSwitch_isOnUntilTurnedOff() = runBlocking {
        val allOn = com.noslop.app.feeds.SourceFilters()
        assertEquals(allOn, repo.getSourceFilters())
        for (one in listOf(allOn.copy(religion = false), allOn.copy(adult = false), allOn.copy(archivePlayedDown = false), allOn.copy(archiveYouTubeCopies = false))) {
            repo.saveSourceFilters(one)
            assertEquals(one, repo.getSourceFilters())
        }
    }

    @Test
    fun religiousKeywords_countOnlyWhileTheirSwitchIsOn_andCanBeEdited() = runBlocking {
        assertTrue(repo.getActiveKeywords().containsAll(listOf("ad", "quran", "bible", "torah")))
        repo.saveReligiousKeywords("sermon")
        assertEquals(listOf("sermon"), repo.getReligiousKeywords())
        assertTrue("quran" !in repo.getActiveKeywords() && "sermon" in repo.getActiveKeywords())
        repo.saveSourceFilters(com.noslop.app.feeds.SourceFilters(religion = false))
        assertEquals("off: only the negative keywords", repo.getUserNegativeKeywords(), repo.getActiveKeywords())
    }

    /** NOSLOP_PLAY_CONTENT_LOCK_V1 */
    @Test
    fun inTheGooglePlayBuild_adultAndReligiousContentStaysOut_whateverWasSaved() = runBlocking {
        repo.saveSourceFilters(com.noslop.app.feeds.SourceFilters(religion = false, adult = false, archivePlayedDown = false))
        repo.saveUserNegativeKeywords("spam")
        repo.saveReligiousKeywords("")
        assertEquals("the GitHub build: the user's choice", listOf("spam"), repo.getActiveKeywords())
        val play = PreferencesRepository(settings, feeds, filtersLocked = true)
        val filters = play.getSourceFilters()
        assertTrue(filters.religion && filters.adult)
        assertTrue("the other filters stay the user's", !filters.archivePlayedDown)
        assertTrue(play.getActiveKeywords().containsAll(listOf("spam", "nude", "porn", "nsfw", "sex", "sermon", "quran", "bible", "torah")))
        assertTrue("kill" !in play.getActiveKeywords())
    }

    @Test
    fun language_defaultsToEn_thenRoundTrips() = runBlocking {
        assertEquals("en", repo.getLanguagePreference())
        repo.saveLanguagePreference("en,fr,de")
        assertEquals("en,fr,de", repo.getLanguagePreference())
    }

    @Test
    fun musicAndVideoGenres_roundTrip_andEmptyDefault() = runBlocking {
        assertTrue(repo.getSelectedMusicGenres().isEmpty())
        assertTrue(repo.getSelectedVideoGenres().isEmpty())
        repo.saveSelectedMusicGenres(listOf("jazz", "ambient"))
        repo.saveSelectedVideoGenres(listOf("documentary"))
        assertEquals(listOf("jazz", "ambient"), repo.getSelectedMusicGenres())
        assertEquals(listOf("documentary"), repo.getSelectedVideoGenres())
    }

    @Test
    fun creatorKeywords_parseFromCommaSeparated() = runBlocking {
        assertTrue(repo.getCreatorKeywords().isEmpty())
        repo.saveCreatorKeywords("Veritasium, Kurzgesagt ,3Blue1Brown")
        assertEquals(listOf("Veritasium", "Kurzgesagt", "3Blue1Brown"), repo.getCreatorKeywords())
    }

    @Test
    fun userProfile_roundTrip_andDefaultWhenUnset() = runBlocking {
        // Default empty profile when nothing stored.
        assertEquals(UserProfile(), repo.getUserProfile())

        val profile = UserProfile(displayName = "alice", bio = "hi", avatarB64 = "Zm9v")
        repo.saveUserProfile(profile)
        assertEquals(profile, repo.getUserProfile())
    }

    @Test
    fun userProfile_corruptJson_returnsDefault() = runBlocking {
        settings.insertSetting(AppSetting("user_profile", "}}garbage"))
        assertEquals(UserProfile(), repo.getUserProfile())
    }

    private fun source(id: String, category: String?) = FeedSource(
        id = id,
        url = "https://example.com/$id",
        title = "Source $id",
        feedType = "rss",
        category = category,
    )
}
