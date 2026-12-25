package com.noslop.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOSLOP_VISIBLE_FILTERS_V1: what the default negative keywords hide, and what they must not. */
class KeywordFilterTest {
    private val defaults = KeywordFilter(PreferencesRepository.DEFAULT_NEGATIVE_KEYWORDS)

    @Test
    fun aPhraseMatchesWhateverStandsBetweenItsWords() {
        assertTrue(defaults.matches("EUROPA \u2013 The Last Battle ~ The Full Documentary (2017)"))
        assertTrue(defaults.matches("Europa: The Last Battle"))
        assertTrue(defaults.matches("Europa The Last Battle"))
        assertTrue(defaults.matches("Traces Of Death 1"))
        assertTrue(defaults.matches("Today only: PROMO-CODE inside"))
    }

    @Test
    fun documentariesAboutTheSameSubjectsStay() {
        for (title in listOf(
            "The Internet's Own Boy: The Story of Aaron Swartz",
            "The World at War (1973) - Thames Television",
            "Shoah (1985)", "Night and Fog", "The Last Bomb", "The Battle of Midway",
            "Education for Death: The Making of the Nazi (1943)",
            "The Holocaust: how denial spreads", "Manufacturing Consent: Noam Chomsky and the Media"
        )) assertFalse(title, defaults.matches(title))
    }

    @Test
    fun wordsMatchWholeWordsInAnyCase_andNoWordsHideNothing() {
        val f = KeywordFilter(listOf(" Ad ", "", "c++ tips"))
        assertTrue(f.matches("an AD here"))
        assertFalse(f.matches("a shadow and an advance"))
        assertFalse(f.matches("read_ad_blocks"))
        assertTrue(f.matches("(ad)"))
        assertTrue(f.matches("C++ Tips for all"))
        assertTrue(KeywordFilter(listOf("#promo", "Été")).run { matches("new #Promo!") && matches("un été") && !matches("étés") })
        assertFalse("the words must follow each other", KeywordFilter(listOf("best deal")).matches("best of all deal"))
        assertFalse("and be apart", KeywordFilter(listOf("best deal")).matches("bestdeal"))
        assertFalse(KeywordFilter(emptyList()).matches("anything"))
        assertFalse(KeywordFilter(listOf(" ", "")).hides("1", "anything", null))
    }

    @Test
    fun textsWithoutSpacesBetweenWordsMatchToo() {
        assertTrue(KeywordFilter(listOf("\u5e83\u544a")).matches("\u3053\u308c\u306f\u5e83\u544a\u3067\u3059"))
        assertTrue(KeywordFilter(listOf("\uad11\uace0")).matches("\uad11\uace0\ub97c \ubcf4\ub2e4"))
    }

    @Test
    fun aStoredItemIsHiddenByItsTitleOrItsExcerpt() {
        val f = KeywordFilter(listOf("spam"))
        assertTrue(f.hides("1", "Spam", null))
        assertTrue(f.hides("2", "News", "all about spam"))
        assertFalse(f.hides("3", "News", "all about ham"))
    }
}
