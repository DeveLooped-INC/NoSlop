// FILE: app/src/test/java/com/noslop/app/data/RedditRetiredTest.kt
package com.noslop.app.data

import com.noslop.app.feeds.BuiltInSource
import com.noslop.app.feeds.SourceLibrary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_REDDIT_RETIRED_V1: Reddit closed its RSS feeds on 13 November 2026, its .json listings answer
 * only signed-in users, and its public API takes no new apps, so NoSlop no longer asks it for anything.
 * An install that had Reddit sources or the Reddit category loses them without side effects, and
 * Self-Hosting, whose only feeds were two subreddits, gets new ones.
 */
class RedditRetiredTest {

    // ---------------------------------------------------------------- the library

    @Test
    fun theLibraryHasNoRedditSourceOrCategory() {
        for (src in SourceLibrary.sources) {
            assertFalse("${src.id} is a Reddit address", src.url.contains("reddit.com", ignoreCase = true))
            assertFalse("${src.id} is a Reddit API source", src.url.startsWith("reddit:"))
            assertFalse("${src.id} is in a retired category", src.category in SourceLibrary.retiredCategories)
        }
        assertFalse("Reddit" in SourceLibrary.categories)
        assertFalse("Reddit" in SourceLibrary.selectableCategories)
        assertFalse("Reddit" in SourceLibrary.creatorSuggestionsByCategory)
        assertTrue("Reddit" in SourceLibrary.retiredCategories)
    }

    @Test
    fun everyFormerRedditSourceIsRetired() {
        val ids = setOf("r-selfhosted", "r-homelab", "r-technology", "r-worldnews", "r-futurism", "r-android", "api-reddit-hot")
        assertTrue(SourceLibrary.retiredSourceIds.containsAll(ids))
    }

    @Test
    fun selfHostingStillHasFeeds_andEveryReplacementIsALibrarySource() {
        val selfHosting = SourceLibrary.sources.filter { it.category == "Self-Hosting" && it.feedType != "api" }
        assertEquals(setOf("selfhst-rss", "jeffgeerling-rss"), selfHosting.map { it.id }.toSet())
        val libraryIds = SourceLibrary.sources.map { it.id }.toSet()
        for ((retired, replacements) in SourceLibrary.replacedSourceIds) {
            assertTrue("$retired is retired", retired in SourceLibrary.retiredSourceIds)
            assertTrue("$retired's replacements are in the library", libraryIds.containsAll(replacements))
        }
    }

    // ---------------------------------------------------------------- saved rows

    private val library = listOf(
        BuiltInSource("new-a", "New A", "https://a.example/rss", "rss", "Self-Hosting"),
        BuiltInSource("new-b", "New B", "https://b.example/rss", "rss", "Self-Hosting")
    )

    private fun row(id: String, isActive: Boolean = true, onboarding: Boolean = true) =
        FeedSource(id = id, url = "https://www.reddit.com/r/$id.rss", title = id, feedType = "rss", category = "Self-Hosting",
            isActive = isActive, addedDuringOnboarding = onboarding, createdAt = 1L)

    @Test
    fun aRetiredRowHandsItsPlaceToItsReplacements_keepingTheSwitch() {
        val changes = savedSourceChanges(
            listOf(row("old-1", isActive = false)), library, setOf("old-1"), mapOf("old-1" to listOf("new-a", "new-b"))
        )
        assertEquals(listOf("old-1"), changes.retired.map { it.id })
        assertEquals(listOf("new-a", "new-b"), changes.added.map { it.id })
        assertTrue("switched off as the row it replaces was", changes.added.none { it.isActive })
        assertEquals("https://a.example/rss", changes.added[0].url)
        assertEquals("Self-Hosting", changes.added[0].category)
    }

    @Test
    fun twoRowsWithTheSameReplacementAddItOnce_onIfEitherWasOn() {
        val changes = savedSourceChanges(
            listOf(row("old-1", isActive = false), row("old-2", isActive = true)),
            library, setOf("old-1", "old-2"),
            mapOf("old-1" to listOf("new-a"), "old-2" to listOf("new-a"))
        )
        assertEquals(1, changes.added.size)
        assertTrue(changes.added[0].isActive)
    }

    @Test
    fun aReplacementAlreadySavedIsLeftAsTheUserSetIt() {
        val saved = listOf(row("old-1"), FeedSource(id = "new-a", url = "https://a.example/rss", title = "New A",
            feedType = "rss", category = "Self-Hosting", isActive = false, createdAt = 1L))
        val changes = savedSourceChanges(saved, library, setOf("old-1"), mapOf("old-1" to listOf("new-a", "new-b")))
        assertEquals(listOf("new-b"), changes.added.map { it.id })
        assertTrue(changes.updated.isEmpty())
    }

    @Test
    fun withoutReplacementsNothingIsAdded() {
        val changes = savedSourceChanges(listOf(row("old-1")), library, setOf("old-1"))
        assertTrue(changes.added.isEmpty())
        assertEquals(1, changes.retired.size)
    }

    @Test
    fun theRealLibraryReplacesTheSubreddits() {
        val changes = savedSourceChanges(
            listOf(row("r-selfhosted"), row("r-homelab"), row("r-technology")),
            SourceLibrary.sources, SourceLibrary.retiredSourceIds, SourceLibrary.replacedSourceIds
        )
        assertEquals(setOf("r-selfhosted", "r-homelab", "r-technology"), changes.retired.map { it.id }.toSet())
        assertEquals(setOf("selfhst-rss", "jeffgeerling-rss"), changes.added.map { it.id }.toSet())
    }

    // ---------------------------------------------------------------- saved categories

    @Test
    fun aSavedRedditCategoryIsIgnored() = runBlocking {
        val repo = PreferencesRepository(FakeAppSettingDao(), FakeFeedDao())
        repo.saveSelectedCategories(listOf("Technology", "Reddit", "Music"))
        assertEquals(listOf("Technology", "Music"), repo.getUserSelectedCategories())
    }

    @Test
    fun aRedditCategoryFromActiveSourcesIsIgnored() = runBlocking {
        val feeds = FakeFeedDao()
        feeds.activeSources = listOf(
            FeedSource(id = "a", url = "u", title = "t", feedType = "rss", category = "Reddit"),
            FeedSource(id = "b", url = "u", title = "t", feedType = "rss", category = "Science")
        )
        assertEquals(listOf("Science"), PreferencesRepository(FakeAppSettingDao(), feeds).getUserSelectedCategories())
    }

    // ---------------------------------------------------------------- the code

    private val root: File by lazy {
        val here = File(".").canonicalFile
        if (File(here, "src/main/java").exists()) here.parentFile else here
    }

    private fun text(path: String) = File(root, path).readText()

    @Test
    fun noCodeAsksRedditForAnything() {
        assertFalse(File(root, "app/src/main/java/com/noslop/app/feeds/api/RedditApiClient.kt").exists())
        val main = File(root, "app/src/main/java")
        val callers = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("RedditApiClient") }.map { it.name }.toList()
        assertEquals(emptyList<String>(), callers)
        val api = text("app/src/main/java/com/noslop/app/feeds/PublicApiService.kt")
        assertFalse(api.contains("api-reddit-hot"))
        assertTrue("a stale Reddit selection can't reach the catch-all branch",
            api.contains("\"Privacy & Security\", \"Social Clearnet\", \"Reddit\" -> Unit"))
        assertFalse(text("app/src/main/java/com/noslop/app/feeds/SourceHealthRules.kt").contains("reddit"))
    }

    @Test
    fun theProxyWorkerHasNoRedditRoute() {
        val worker = text("proxy/worker.js")
        assertFalse(worker.contains("prefix: '/reddit'"))
        assertFalse(worker.contains("reddit.com"))
    }
}
