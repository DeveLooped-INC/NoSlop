package com.noslop.app.data

import com.noslop.app.feeds.SourceLibrary
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOSLOP_ALL_FILTERS_ADJUSTABLE_V1: religious content of every faith is left out by default; news about religion isn't. */
class ReligiousKeywordsTest {
    private val filter = KeywordFilter(PreferencesRepository.DEFAULT_RELIGIOUS_KEYWORDS)

    @Test
    fun everyFaithIsTreatedAlike() {
        for (title in listOf(
            "Sunday Sermon: Hope", "The Holy Bible, read aloud", "Gospel Choir Live", "Jesus of Nazareth",
            "Quran recitation, Surah Al-Baqarah", "The Holy Qur\u2019an", "Best nasheeds",
            "Torah portion of the week", "Bhagavad-Gita chapter 2", "Morning bhajans", "Heart Sutra", "Gurbani Kirtan",
            "La Biblia hablada", "Le Coran complet", "\u8056\u66f8\u3092\u8aad\u3080", "\uc131\uacbd\uc744 \uc77d\ub2e4",
            "\u062a\u0644\u0627\u0648\u0629 \u0627\u0644\u0642\u0631\u0622\u0646", "\u041a\u043e\u0440\u0430\u043d \u043d\u0430 \u0440\u0443\u0441\u0441\u043a\u043e\u043c"
        )) assertTrue(title, filter.matches(title))
    }

    @Test
    fun newsHistoryNamesAndEverydayWordsStay() {
        for (title in listOf(
            "Fire damages a church in Paris", "Islamic art at the British Museum", "The history of Christianity in Europe",
            "Religious freedom ruling at the Supreme Court", "Mohamed Salah scores twice", "God of War review",
            "Christian Lempa: Docker tutorial", "Livin' on a Prayer", "The Pope visits Turkey", "Ramadan begins",
            "\uc5ec\uc131\uacbd\ucc30"
        )) assertFalse(title, filter.matches(title))
    }

    @Test
    fun noBuiltInSourceOrSuggestedCreatorIsHiddenByADefaultFilter() {
        val all = KeywordFilter(PreferencesRepository.DEFAULT_NEGATIVE_KEYWORDS + PreferencesRepository.DEFAULT_RELIGIOUS_KEYWORDS)
        val names = SourceLibrary.sources.map { it.title } + SourceLibrary.creatorSuggestionsByCategory.values.flatten()
        val hidden = names.filter { all.matches(it) }
        assertTrue("hidden by the defaults: $hidden", hidden.isEmpty())
    }
}
