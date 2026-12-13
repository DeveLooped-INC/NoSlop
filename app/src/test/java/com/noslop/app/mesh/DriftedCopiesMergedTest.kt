package com.noslop.app.mesh

import com.noslop.app.data.MeshPost
import com.noslop.app.data.ReactionAnchor
import com.noslop.app.data.Reactions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The copies that had drifted apart now have one source each (pre-audit cleanup batch 5c). */
class DriftedCopiesMergedTest {

    private val src: File = listOf(File("src/main/java/com/noslop/app"), File("app/src/main/java/com/noslop/app"))
        .first { it.isDirectory }
    private fun kotlin() = src.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test
    fun reactionTable_isComplete_andTheOnlyOne() {
        // NOSLOP_ONE_REACTION_TABLE_V1
        assertEquals(20, Reactions.EMOJI.size)
        assertEquals(setOf("downvote", "slop", "vomit", "clown", "noslop"), Reactions.NEGATIVE)
        assertEquals("🚫", Reactions.emojiFor("noslop"))
        assertEquals("brand-new-type", Reactions.emojiFor("brand-new-type"))
        assertEquals(Reactions.EMOJI.keys.toList(), (Reactions.POSITIVE + Reactions.NEUTRAL + Reactions.NEGATIVE_PICKS).map { it.first })
        val copies = kotlin().filter { it.name != "Reactions.kt" && it.readText().contains("\"clown\" to \"🤡\"") }.map { it.name }
        assertEquals(emptyList<String>(), copies)
        val sets = kotlin().filter { it.readText().contains("setOf(\"downvote\", \"slop\"") }.map { it.name }
        assertEquals(emptyList<String>(), sets)
    }

    @Test
    fun inventoryHash_isTheWireValue() {
        // NOSLOP_ONE_INVENTORY_HASH_V1: SHA3-256 of "id|author|content|timestamp", lowercase hex.
        val post = MeshPost(
            id = "post-1", authorPublicKeyB64 = "AUTHORKEY=", authorHandle = "a", authorTripcode = "t",
            content = "hello | world ✓", timestamp = 1_700_000_000_000L, signature = "s"
        )
        assertEquals("a24d535eef31cf329e882588e0234c68b91de78c1072346094925788b9028a4e", inventoryHash(post))
        val copies = kotlin().filter { it.readText().contains("|${'$'}{post.content}|${'$'}{post.timestamp}\"") }.map { it.name }
        assertEquals(listOf("SyncPayloads.kt"), copies)
    }

    @Test
    fun clearnetAnchor_hasOneDerivation() {
        // NOSLOP_ONE_ANCHOR_DERIVATION_V1
        val url = "https://example.org/a?b=c"
        assertTrue(ReactionAnchor.forUrl(url).matches(Regex("clearnet_[0-9a-f]{16}")))
        val inline = kotlin().filter { it.name != "ReactionAnchor.kt" && it.readText().contains("\"clearnet_\" + ") }.map { it.name }
        assertEquals(emptyList<String>(), inline)
    }

    @Test
    fun identityRestore_usesTheValidator() {
        // NOSLOP_ONE_IDENTITY_VALIDATOR_V1
        val ids = File(src, "data/IdentityRepository.kt").readText()
        val restore = ids.substringAfter("suspend fun restoreAuthoritativeIdentity(")
        assertTrue(restore.substringBefore("val pubEd =").contains("validateIdentityObject(identityObj, fallbackMnemonic)"))
        assertEquals(1, Regex("Main Ed25519 keypair consistency check failed").findAll(ids).count())
    }

    @Test
    fun browserUserAgents_comeFromOnePlace() {
        // NOSLOP_ONE_BROWSER_UA_V1 (the InnerTube client identities in YouTubeInternalClient are exempt).
        val phone = Regex("\"Mozilla/5\\.0 \\(Linux; Android")
        val desktop = Regex("\"Mozilla/5\\.0 \\(Windows NT")
        val offenders = kotlin().filter { it.name != "NoSlopUserAgent.kt" }
            .filter { phone.containsMatchIn(it.readText()) || desktop.containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun settingsKeys_comeFromTheirConstants() {
        val literal = kotlin().filter { it.name !in setOf("HubFeature.kt", "UserProfile.kt") }
            .filter { it.readText().contains("\"hub_deployment_status\"") || it.readText().contains("\"is_creator_enabled\"") }
            .map { it.name }
        assertEquals(emptyList<String>(), literal)
        assertFalse(File(src, "data/MeshSocialRepository.kt").readText().contains("appSettingDao().getSetting(com.noslop.app.HubFeature.STATUS_KEY)"))
    }
}
