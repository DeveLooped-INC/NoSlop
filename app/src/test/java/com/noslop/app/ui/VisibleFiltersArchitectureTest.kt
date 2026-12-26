package com.noslop.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_VISIBLE_FILTERS_V1: no keyword is applied that Settings doesn't show, and each can be removed. */
class VisibleFiltersArchitectureTest {
    private val src: File = listOf(File("src/main/java/com/noslop/app"), File("app/src/main/java/com/noslop/app")).first { it.isDirectory }
    private fun read(p: String) = File(src, p).readText()

    @Test
    fun theFeedAppliesOnlyTheListInSettings() {
        val feed = read("data/FeedRepository.kt")
        assertFalse(feed.contains("OFFICIAL_NEGATIVE_KEYWORDS"))
        assertEquals("a sync, a creator's videos and a search", 3, Regex("val allNegative = preferencesRepository\\.getActiveKeywords\\(\\)").findAll(feed).count())
        assertTrue("stored items too", read("ui/NoSlopViewModel.kt").contains("filter.hides(it.id, it.title, it.excerpt)"))
    }

    @Test
    fun settingsShowsEachKeywordAndTheArchiveSwitch() {
        val screen = read("ui/ContentPreferencesScreen.kt")
        assertTrue(screen.contains("RemovableKeywords(negativeKeywords) { negativeKeywords.remove(it) }"))
        assertTrue(screen.contains("RemovableKeywords(religiousKeywords) { religiousKeywords.remove(it) }"))
        assertTrue(screen.contains("\"Restore default filters\".tr"))
    }

    /** NOSLOP_ALL_FILTERS_ADJUSTABLE_V1 */
    @Test
    fun everySourceFilterHasASwitch_andNoneIsBuiltIn() {
        val screen = read("ui/ContentPreferencesScreen.kt")
        val fields = Regex("val (\\w+): Boolean = true").findAll(read("feeds/SourceFilters.kt")).map { it.groupValues[1] }.toList()
        assertEquals(4, fields.size)
        for (f in fields) assertTrue("$f has no switch", screen.contains("checked = sourceFilters.$f") && screen.contains("sourceFilters.copy($f = it)"))
        // NOSLOP_PLAY_CONTENT_LOCK_V1: only the Google Play build is without two of them, and it says so.
        val gradle = listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).first { it.isFile && it.readText().contains("productFlavors") }.readText()
        assertTrue(gradle.substringAfter("create(\"play\")").substringBefore("create(\"github\")").contains("\"LOCK_CONTENT_FILTERS\", \"true\""))
        assertTrue(gradle.substringAfter("create(\"github\")").contains("\"LOCK_CONTENT_FILTERS\", \"false\""))
        assertTrue(screen.contains("\"This version always leaves out adult and religious content.\".tr"))
        val archive = read("feeds/api/InternetArchiveClient.kt")
        assertFalse("no faith is singled out", archive.contains("quran", ignoreCase = true))
        assertEquals("only behind its switch", 1, Regex("-subject:").findAll(archive).count())
        assertFalse(read("feeds/api/OpenverseApiClient.kt").contains("mature=false"))
        assertTrue(read("data/FeedRepository.kt").contains("SourceFilters.current.adult && com.noslop.app.feeds.isPhotoStreamFeed("))
    }
}
