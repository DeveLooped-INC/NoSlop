package com.noslop.app.ui

import com.noslop.app.ClearnetFeature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_CLEARNET_BUILD_SWITCH_V1: the clearnet aggregator (sources, public APIs, background feed sync,
 * its onboarding steps and settings) is in the app unless the build leaves it out. Scans the sources, so
 * a new way into the aggregator that skips the compile-time gate fails here.
 */
class ClearnetBuildSwitchArchitectureTest {

    private val appDir: File = listOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/java").isDirectory } ?: error("app sources not found from ${File(".").absolutePath}")
    private val src = File(appDir, "src/main/java/com/noslop/app")

    private fun read(rel: String) = File(src, rel).readText()

    private val gate = "if (!com.noslop.app.ClearnetFeature.enabled)"

    @Test
    fun theAggregatorIsOnUnlessTheBuildLeavesItOut() {
        val gradle = File(appDir, "build.gradle.kts").readText()
        assertTrue("ENABLE_CLEARNET comes from NOSLOP_ENABLE_CLEARNET", gradle.contains("System.getenv(\"NOSLOP_ENABLE_CLEARNET\")"))
        assertTrue("ENABLE_CLEARNET defaults to true", gradle.contains("project.findProperty(\"NOSLOP_ENABLE_CLEARNET\")?.toString() ?: \"true\""))
        assertTrue(gradle.contains("buildConfigField(\"boolean\", \"ENABLE_CLEARNET\""))
        assertTrue("a compile-time constant, so R8 drops what lies behind the gates",
            read("ClearnetFeature.kt").contains("const val enabled: Boolean = BuildConfig.ENABLE_CLEARNET"))
    }

    @Test
    fun aggregatorOn_needsTheBuildAndTheUsersSwitch() {
        assertTrue(ClearnetFeature.aggregatorOn(null, built = true))
        assertTrue(ClearnetFeature.aggregatorOn("true", built = true))
        assertFalse(ClearnetFeature.aggregatorOn("false", built = true))
        assertFalse(ClearnetFeature.aggregatorOn(null, built = false))
        assertFalse(ClearnetFeature.aggregatorOn("true", built = false))
    }

    @Test
    fun theClearnetNetworkPathsStopFirstWithoutTheAggregator() {
        val repo = read("data/FeedRepository.kt")
        for (fn in listOf(
            "suspend fun refreshFeeds(",
            "suspend fun searchCustomFeed(",
            "suspend fun searchCustomFeedPage(",
            "suspend fun isAggregatorEnabled(",
            "suspend fun setAggregatorEnabled("
        )) {
            val at = repo.indexOf(fn)
            assertTrue("$fn exists", at >= 0)
            val head = repo.substring(at, minOf(repo.length, at + 400))
            assertTrue("$fn is gated first", head.contains(gate))
        }
        val worker = read("feeds/FeedSyncWorker.kt")
        val work = worker.substring(worker.indexOf("override suspend fun doWork()"))
        assertTrue(work.substringBefore("PreloadManager").contains(gate))
    }

    @Test
    fun withoutTheAggregator_theBackgroundSyncIsCancelled() {
        val app = read("NoSlopApp.kt")
        val off = app.indexOf("if (!ClearnetFeature.enabled) {")
        val cancel = app.indexOf("cancelUniqueWork(\"feed_background_sync\")")
        val schedule = app.indexOf("PeriodicWorkRequestBuilder<FeedSyncWorker>")
        assertTrue(off > 0 && cancel > off && schedule > cancel)
        assertTrue(app.substring(cancel, schedule).contains("} else try {"))
    }

    @Test
    fun theViewModelStartsOffAndCannotTurnItOn() {
        val vm = read("ui/NoSlopViewModel.kt")
        assertTrue(vm.contains("private val _isAggregatorEnabled = MutableStateFlow(com.noslop.app.ClearnetFeature.enabled)"))
        for (fn in listOf("fun toggleAggregator()", "fun triggerBackgroundCreatorPreFetch(", "fun preloadFeedsDuringOnboarding(")) {
            val at = vm.indexOf(fn)
            assertTrue("$fn exists", at >= 0)
            assertTrue("$fn is gated first", vm.substring(at, at + 600).contains(gate))
        }
    }

    @Test
    fun theClearnetScreensAreReachableOnlyWhenBuiltIn() {
        val settings = read("ui/tabs/SettingsTab.kt")
        assertTrue(settings.contains("} else if (com.noslop.app.ClearnetFeature.enabled && selectedSettingsScreen == 3) {"))
        assertTrue(settings.contains("} else if (com.noslop.app.ClearnetFeature.enabled && selectedSettingsScreen == 5) {"))
        assertEquals("one way into the clearnet preferences", 1, Regex("""ContentPreferencesScreen\(""").findAll(settings).count())
        assertEquals("one way into the API keys", 1, Regex("""ApiKeysScreen\(""").findAll(settings).count())
        // The aggregator card (switch, preferences, API keys) sits behind the constant.
        val content = settings.substring(settings.indexOf("if (currentTab == \"content\") {"))
        val clearnet = content.indexOf("if (com.noslop.app.ClearnetFeature.enabled) {")
        assertTrue(clearnet > 0)
        assertTrue(content.indexOf("\"MESH CONTENT\".tr") in 0 until clearnet)
        for (marker in listOf("\"Clearnet Aggregator\".tr", "selectedSettingsScreen = 5", "selectedSettingsScreen = 3")) {
            assertTrue("$marker is inside the clearnet group", content.indexOf(marker) > clearnet)
        }
        // The banned mesh nodes are mesh settings: they moved out of the clearnet preferences.
        assertFalse(read("ui/ContentPreferencesScreen.kt").contains("\"Banned Mesh Nodes 🚫\".tr"))
        assertTrue(read("ui/MeshFiltersScreen.kt").contains("\"Banned Mesh Nodes 🚫\".tr"))
    }

    @Test
    fun onboardingShowsTheClearnetStepsOnlyWhenBuiltIn() {
        // NOSLOP_MESH_TOPICS_V1: the mesh preferences page is in every build.
        assertEquals(listOf("welcome", "language", "identity", "mesh", "interests", "creators", "genres", "feeds", "mix"),
            onboardingSteps(clearnetBuilt = true))
        assertEquals(listOf("welcome", "language", "identity", "mesh"), onboardingSteps(clearnetBuilt = false))
        val onboarding = read("ui/OnboardingScreen.kt")
        assertTrue(onboarding.contains("onboardingSteps(com.noslop.app.ClearnetFeature.enabled)"))
        assertFalse("no step numbers left over from the fixed 8 pages", onboarding.contains("currentStep == 8"))
    }

    @Test
    fun theFeedTutorialEndsWithAButtonWhenNothingIsBelowIt() {
        // NOSLOP_FEED_TUTORIAL_END_V1: without the clearnet a new feed is empty, so the last slide can't
        // be swiped away; it ends with a button that completes the tutorial and drops the slides.
        val feed = read("ui/UnifiedFeedTab.kt")
        val call = feed.substring(feed.indexOf("is UnifiedItem.Tutorial -> FeedTutorialSlide("))
            .substringBefore("is UnifiedItem.CreatorDepletion ->")
        assertTrue(call.contains("isLast = index == unifiedItems.lastIndex"))
        assertTrue(call.contains("viewModel.completeFeedTutorial()"))
        assertTrue("the slides leave the list at once", call.contains("injectedTutStep = 5"))
        val slide = feed.substring(feed.indexOf("fun FeedTutorialSlide("))
        assertTrue(slide.contains("val endsHere = isLast && step == 4"))
        assertTrue(slide.contains("onClick = onComplete"))
        assertTrue(slide.contains("\"Start Exploring\".tr"))
        val flows = File(appDir.canonicalFile.parentFile, "scripts/maestro/common/skip_tutorial.yaml")
        if (flows.isFile) assertTrue("the UI checks tap it", flows.readText().contains("tapOn: \"Start Exploring\""))
    }

    @Test
    fun theFeedOffersTheClearnetOnlyWhenBuiltIn() {
        val feed = read("ui/UnifiedFeedTab.kt")
        val off = feed.indexOf("} else if (!isAggregatorEnabled && searchQuery.isBlank()) {")
        val generic = feed.indexOf("Text(\"Your feed is empty.\".tr")
        val branch = feed.substring(off, generic)
        assertTrue("the turn-on button is only in builds that have the aggregator",
            branch.contains("if (com.noslop.app.ClearnetFeature.enabled) {\n                            TextButton(onClick = { viewModel.toggleAggregator() }) {"))
        // Channel suggestions in Search come from the clearnet (the source list and a YouTube search).
        val suggestions = feed.substring(feed.indexOf("LaunchedEffect(localSearchQuery) {"))
        assertTrue(suggestions.substringBefore("YouTubeInternalClient.searchChannels").contains("!com.noslop.app.ClearnetFeature.enabled"))
    }
}
