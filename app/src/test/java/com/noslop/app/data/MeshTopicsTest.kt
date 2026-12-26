package com.noslop.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOSLOP_MESH_TOPICS_V1: the creator topics, the mesh preferences and the rules that use them. */
class MeshTopicsTest {

    private val jazzCreator = CreatorTopics(category = "Music", genres = listOf("Jazz", "Blues"), flair = "🎷 Late Night", tags = listOf("live", "vinyl"))
    private fun peer(rel: String = PeerRelationship.NONE, topics: CreatorTopics? = null) = Peer(
        publicKeyB64 = "pk", handle = "h", tripcode = "t", onionAddress = "o",
        relationship = rel, creatorTopics = topics?.let { MeshTopics.toJson(it) }
    )

    @Test
    fun tags_areLowerCaseWordsWithoutHash() {
        assertEquals("live-music", MeshTopics.normalizeTag("  #Live-Music "))
        assertEquals("über_jazz", MeshTopics.normalizeTag("#Über_Jazz!"))
        assertNull("one letter is too short", MeshTopics.normalizeTag("#a"))
        assertNull(MeshTopics.normalizeTag("x".repeat(MeshTopics.MAX_TAG_LENGTH + 1)))
        assertEquals(listOf("jazz", "blues", "live"), MeshTopics.parseTags("#Jazz, blues  live, jazz"))
        assertEquals(MeshTopics.MAX_TAGS, MeshTopics.parseTags((1..20).joinToString(" ") { "tag$it" }).size)
    }

    @Test
    fun hashtags_comeFromThePostText() {
        assertEquals(setOf("jazz", "live"), MeshTopics.hashtags("Tonight #Jazz at the club #live! email a#b"))
        assertTrue(MeshTopics.hashtags(null).isEmpty())
    }

    @Test
    fun flair_isOneLineOfAtMost24Characters_emojiKeptWhole() {
        assertEquals("🎷 Late Night", MeshTopics.cleanFlair("  🎷   Late\nNight "))
        val long = "🎷".repeat(30)
        val clean = MeshTopics.cleanFlair(long)
        assertEquals(MeshTopics.MAX_FLAIR_LENGTH, clean.codePointCount(0, clean.length))
    }

    @Test
    fun clean_keepsOnlyListedCategoriesAndGenres_withinLimits() {
        val c = MeshTopics.clean(CreatorTopics("Cooking", listOf("Jazz", "Polka", "Jazz", "Rock", "Pop", "Metal", "Soul", "Punk"), "x", listOf("#OK", "!")))
        assertEquals("", c.category)
        assertEquals(listOf("Jazz", "Rock", "Pop", "Metal", "Soul"), c.genres)
        assertEquals(listOf("ok"), c.tags)
        assertEquals(MeshTopics.MAX_PREFERENCES, MeshTopics.clean(MeshPreferences(tags = (1..50).map { "tag$it" })).tags.size)
    }

    @Test
    fun json_roundTrips_andReadsBadInputAsNone() {
        val json = MeshTopics.toJson(jazzCreator)!!
        assertEquals(jazzCreator, MeshTopics.fromJson(json))
        assertNull("nothing to store", MeshTopics.toJson(CreatorTopics()))
        assertNull(MeshTopics.fromJson(null))
        assertNull(MeshTopics.fromJson("not json"))
        assertNull(MeshTopics.fromJson("[1,2]"))
        assertEquals(CreatorTopics(category = "Music"), MeshTopics.fromJson("""{"category":"Music","genres":null,"tags":[null,3]}"""))
        assertEquals(jazzCreator, peer(topics = jazzCreator).topics)
    }

    @Test
    fun matches_byCategoryGenreOrTag_andEverythingWithoutPreferences() {
        assertTrue(MeshTopics.matches(MeshPreferences(), null))
        assertTrue(MeshTopics.matches(MeshPreferences(categories = listOf("Music")), jazzCreator))
        assertTrue(MeshTopics.matches(MeshPreferences(genres = listOf("Blues")), jazzCreator))
        assertTrue(MeshTopics.matches(MeshPreferences(tags = listOf("vinyl")), jazzCreator))
        assertTrue("a post's own #tags count", MeshTopics.matches(MeshPreferences(tags = listOf("synth")), null, setOf("synth")))
        assertFalse(MeshTopics.matches(MeshPreferences(categories = listOf("Gaming")), jazzCreator))
        assertFalse(MeshTopics.matches(MeshPreferences(categories = listOf("Gaming")), null))
    }

    @Test
    fun keepsPost_filtersOnlyPublicPostsFromCreatorsWhoSaidWhatTheyMake() {
        val gaming = MeshPreferences(categories = listOf("Gaming"))
        assertTrue("no preferences: everything", MeshTopics.keepsPost(MeshPreferences(), "public", false, jazzCreator, "hi"))
        assertTrue("contacts always", MeshTopics.keepsPost(gaming, "public", true, jazzCreator, "hi"))
        assertTrue("friends-only posts come from contacts", MeshTopics.keepsPost(gaming, "friends", false, null, "hi"))
        assertFalse(MeshTopics.keepsPost(gaming, "public", false, jazzCreator, "hi"))
        assertTrue("a preferred #tag on a post whose creator doesn't match",
            MeshTopics.keepsPost(MeshPreferences(tags = listOf("speedrun")), "public", false, jazzCreator, "new #Speedrun"))
        // NOSLOP_MESH_UNKNOWN_TOPICS_V1: people who aren't creators, creators on 0.8.8 or older, and creators a Home
        // HUB hosts have no topics to match with. A choice must not silence them.
        assertTrue("not a creator", MeshTopics.keepsPost(gaming, "public", false, null, "hi"))
        assertTrue("not a creator, with other #tags", MeshTopics.keepsPost(gaming, "public", false, null, "lunch #pasta"))
        assertTrue("a creator who set nothing", MeshTopics.keepsPost(gaming, "public", false, CreatorTopics(), "hi"))
        val stranger = peer(PeerRelationship.NONE)
        assertTrue("as the callers ask it", MeshTopics.keepsPost(gaming, "public", MeshTopics.isContact(stranger), stranger.topics, "hi"))
        assertTrue("an unknown author's post with a preferred #tag", MeshTopics.keepsPost(MeshPreferences(tags = listOf("speedrun")), "public", false, null, "new #Speedrun"))
        assertTrue(MeshTopics.isContact(peer(PeerRelationship.ACCEPTED)))
        assertFalse(MeshTopics.isContact(peer(PeerRelationship.INCOMING_PENDING)))
        assertFalse(MeshTopics.isContact(null))
    }

    @Test
    fun listsNode_leavesOutOnlyNodesWhoseTopicsDontMatch() {
        val music = MeshPreferences(categories = listOf("Music"))
        assertTrue(MeshTopics.listsNode(music, peer(topics = jazzCreator), isOfficial = false))
        assertFalse(MeshTopics.listsNode(MeshPreferences(categories = listOf("Gaming")), peer(topics = jazzCreator), isOfficial = false))
        assertTrue("a node that announced nothing (NOSLOP_MESH_UNKNOWN_TOPICS_V1)", MeshTopics.listsNode(music, peer(), isOfficial = false))
        assertTrue(MeshTopics.listsNode(MeshPreferences(categories = listOf("Gaming")), peer(topics = jazzCreator), isOfficial = true))
        assertTrue(MeshTopics.listsNode(MeshPreferences(), peer(), isOfficial = false))
    }

    @Test
    fun searchText_holdsTheTopicsInBothLanguages() {
        val text = MeshTopics.searchText(jazzCreator) { if (it == "Music") "Musik" else it }
        for (w in listOf("music", "musik", "jazz", "blues", "#live", "vinyl", "late night")) assertTrue(w, text.contains(w))
        assertEquals("", MeshTopics.searchText(null))
    }

    @Test
    fun theListsHoldNoRepeats() {
        assertEquals(MeshTopics.CATEGORIES.size, MeshTopics.CATEGORIES.toSet().size)
        assertEquals(MeshTopics.GENRES.size, MeshTopics.GENRES.toSet().size)
    }

    @Test
    fun oldStoredSettingsReadWithEmptyPreferences() {
        val old = """{"allowIncomingTextPosts":true,"allowIncomingClearnetShares":false,"allowOutgoingClearnetShares":true,"allowIncomingImagePosts":true,"allowIncomingVideoPosts":false}"""
        val s = MeshFilterSettings.fromJson(old)
        assertFalse(s.allowIncomingVideoPosts)
        assertTrue(s.preferences.isEmpty)
        val withPrefs = MeshFilterSettings(preferences = MeshPreferences(genres = listOf("Jazz")))
        assertEquals(withPrefs, MeshFilterSettings.fromJson(withPrefs.toJson()))
        assertTrue(parseCreatorProfile("""{"display_name":"x","bio":"b"}""").topics.isEmpty)
    }
}
