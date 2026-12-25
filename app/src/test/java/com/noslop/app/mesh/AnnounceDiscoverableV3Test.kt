package com.noslop.app.mesh

import com.google.gson.Gson
import com.noslop.app.crypto.CryptoService
import com.noslop.app.data.CreatorTopics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * NOSLOP_MESH_TOPICS_V1: ANNOUNCE_DISCOVERABLE form v3 signs the creator's topics. The form is restated
 * here by hand (as in MeshPacketVerifierTest), so a one-sided change to it fails the build.
 * Robolectric: CryptoService needs a real android.util.Base64.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnounceDiscoverableV3Test {

    private val gson = Gson()
    private val alice = CryptoService.generateIdentity("alice")
    private val topics = CreatorTopics(category = "Music", genres = listOf("Jazz", "Blues"), flair = "🎷", tags = listOf("live", "vinyl"))

    private fun packet(p: AnnounceDiscoverablePayload) = NetworkPacket(
        id = "p-1", hops = 6, senderId = alice.publicKeyB64, type = "ANNOUNCE_DISCOVERABLE", payload = gson.toJsonTree(p)
    )

    private fun announce(isCreator: Boolean = true, t: CreatorTopics? = topics) = SigningPayloads.signedAnnounceV3(
        alice.publicKeyB64, "alice", alice.onionAddress, alice.encPublicKeyB64, isCreator, "https://fund.example/a", "bio", t, 123L
    ) { CryptoService.sign(it, alice.privateKeyB64) }

    @Test
    fun v3_formIsPinned() {
        val expected = CryptoService.encodeForSigning(
            "noslop-announce-discoverable-v3", alice.publicKeyB64, "alice", alice.onionAddress, alice.encPublicKeyB64,
            "true", "https://fund.example/a", null, "bio",
            "Music", CryptoService.encodeForSigning("Jazz", "Blues"), "🎷", CryptoService.encodeForSigning("live", "vinyl"), "123"
        )
        val p = announce()
        assertEquals(3, p.form)
        assertEquals(expected, SigningPayloads.announceDiscoverableFor(p))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet(p)))
    }

    @Test
    fun v3_topicsAreBound() {
        val p = announce()
        for (tampered in listOf(
            p.copy(category = "Gaming"), p.copy(genres = listOf("Jazz")), p.copy(genres = listOf("Blues", "Jazz")),
            p.copy(flair = "x"), p.copy(tags = listOf("live")), p.copy(tags = null), p.copy(bio = "evil"),
            // a v3 signature can't pass as v2
            p.copy(form = null), p.copy(form = 2)
        )) {
            assertEquals(tampered.toString(), MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet(tampered)))
        }
    }

    @Test
    fun v2_isStillAccepted_withoutTopics() {
        val v2 = SigningPayloads.announceDiscoverable(alice.publicKeyB64, "alice", alice.onionAddress, alice.encPublicKeyB64, true, null, null, "bio", 5L)
        val p = AnnounceDiscoverablePayload(
            authorId = alice.publicKeyB64, handle = "alice", onionAddress = alice.onionAddress, encPublicKey = alice.encPublicKeyB64,
            isCreator = true, bio = "bio", timestamp = 5L, signature = CryptoService.sign(v2, alice.privateKeyB64)
        )
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet(p)))
        // Topics added to a v2 announce in transit leave its signature valid, so the receiver ignores
        // them (HandshakePacketHandler reads topics only from form 3); claiming form 3 breaks it.
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet(p.copy(category = "Music"))))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet(p.copy(form = 3, category = "Music"))))
    }

    @Test
    fun topics_goOutOnlyFromACreator_andOnlyWhatTheListsAllow() {
        val follower = announce(isCreator = false)
        assertEquals(3, follower.form)
        assertNull(follower.category); assertNull(follower.genres); assertNull(follower.flair); assertNull(follower.tags)
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet(follower)))

        val messy = announce(t = CreatorTopics(category = "Cooking", genres = listOf("Polka"), flair = "  ", tags = listOf("#A")))
        assertNull(messy.category); assertNull(messy.genres); assertNull(messy.flair); assertNull(messy.tags)
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet(messy)))

        val none = announce(t = null)
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet(none)))
        assertNull("the avatar stays out of the heartbeat", none.authorAvatarB64)
    }

    @Test
    fun theTopicsSurviveTheWire() {
        val p = announce()
        val back = NetworkPacket.fromJson(packet(p).toJson()).getAnnounceDiscoverablePayload()!!
        assertEquals(p, back)
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet(back)))
    }
}
