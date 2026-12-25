package com.noslop.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_MESH_TOPICS_V1: where the creator topics and the mesh preferences are used. Scans the sources,
 * so a new way for a post to come in, or a new announce sender, that skips them fails here.
 */
class MeshTopicsArchitectureTest {

    private val src: File = listOf(File("src/main/java/com/noslop/app"), File("app/src/main/java/com/noslop/app"))
        .firstOrNull { it.isDirectory } ?: error("app sources not found from ${File(".").absolutePath}")

    private fun read(rel: String) = File(src, rel).readText()

    @Test
    fun everyWayAPostComesIn_appliesTheMeshPreferences() {
        for (f in listOf("mesh/GossipService.kt", "mesh/PostPacketHandler.kt", "mesh/SyncPacketHandler.kt")) {
            val text = read(f)
            assertTrue("$f checks the preferences", text.contains("MeshTopics.keepsPost("))
            // After the type filters (text/image/video), before anything is stored.
            assertTrue(f, text.indexOf("allowIncomingTextPosts") < text.indexOf("MeshTopics.keepsPost("))
        }
        // Posts stored before the preferences were set follow them in the feed.
        assertTrue(read("ui/NoSlopViewModel.kt").contains("MeshTopics.keepsPost(meshPrefs, mesh.privacy"))
    }

    @Test
    fun bothAnnounceSenders_signFormV3_andReceiversReadTheForm() {
        for (f in listOf("ui/NoSlopViewModel.kt", "data/MeshSocialRepository.kt")) {
            val text = read(f)
            assertTrue("$f sends v3", text.contains("SigningPayloads.signedAnnounceV3("))
            assertTrue("$f no longer signs v2", !text.contains("SigningPayloads.announceDiscoverable("))
        }
        for (f in listOf("mesh/HandshakePacketHandler.kt", "mesh/MeshPacketVerifier.kt")) {
            assertTrue(f, read(f).contains("SigningPayloads.announceDiscoverableFor("))
        }
        val handler = read("mesh/HandshakePacketHandler.kt")
        assertTrue("topics only from a signed v3 announce", handler.contains("val announcedTopics: String? = if (announcePay.form == 3)"))
    }

    @Test
    fun theSchemaHasTheTopics() {
        val db = read("data/NoSlopDatabase.kt")
        assertTrue(db.contains("version = 20,"))
        assertTrue(db.contains("ALTER TABLE peers ADD COLUMN creatorTopics TEXT DEFAULT NULL"))
        assertTrue(db.contains("MIGRATION_18_19, MIGRATION_19_20)"))
        val schemas = listOf(File("schemas"), File("app/schemas")).first { it.isDirectory }
        assertTrue("commit the exported schema 20.json", File(schemas, "com.noslop.app.data.NoSlopDatabase/20.json").isFile)
    }

    @Test
    fun thePreferencesAreSetInOnboardingAndSettings_andUsedInDmsAndSearch() {
        assertTrue(onboardingSteps(clearnetBuilt = false).contains("mesh"))
        assertEquals(3, onboardingSteps(clearnetBuilt = true).indexOf("mesh"))
        assertTrue(read("ui/OnboardingScreen.kt").contains("\"mesh\" -> StepMeshPreferences("))
        val settings = read("ui/tabs/SettingsTab.kt")
        assertTrue(settings.contains("MeshPreferencesScreen(viewModel = viewModel, onBack = { selectedSettingsScreen = 0 })"))
        // Mesh Preferences is a mesh setting: before the clearnet group.
        val content = settings.substring(settings.indexOf("if (currentTab == \"content\") {"))
        assertTrue(content.indexOf("\"Mesh Preferences\".tr") in 0 until content.indexOf("if (com.noslop.app.ClearnetFeature.enabled) {"))
        assertTrue(read("ui/tabs/DMsTab.kt").contains("MeshTopics.listsNode("))
        assertTrue(read("ui/NoSlopViewModel.kt").contains("MeshTopics.searchText("))
        // A typed search finds mesh posts by their creators' topics (searchText above); the Mesh Topics
        // chips that only filled the search box with a fixed word are gone (2026-12-15).
        assertTrue(!read("ui/UnifiedFeedTab.kt").contains("\"Mesh Topics\".tr"))
        assertTrue(read("ui/tabs/CreatorStudioTab.kt").contains("topics = com.noslop.app.data.CreatorTopics("))
    }

    @Test
    fun theCreatorIdentityFileCarriesTheTopics() {
        val archive = read("data/CreatorIdentityArchive.kt")
        assertTrue(archive.contains("MeshTopics.toJson(profile.topics)?.let { put(\"topics\", JSONObject(it)) }"))
        assertTrue(archive.contains("topics = MeshTopics.fromJson(p.optJSONObject(\"topics\")?.toString()) ?: CreatorTopics()"))
    }
}
