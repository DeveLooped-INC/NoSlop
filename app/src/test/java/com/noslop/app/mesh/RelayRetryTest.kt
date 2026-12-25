package com.noslop.app.mesh

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * NOSLOP_RELAY_RETRY_V1: A - B - C. B relays A's public post to C; the connection times out. The post
 * used to be lost for C although B reached C 13 seconds later (UI checks, 2026-12-23).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RelayRetryTest {
    private val author = com.noslop.app.crypto.CryptoService.generateIdentity("author")
    private val sent = CopyOnWriteArrayList<NetworkPacket>()
    @Volatile private var reachable = false

    @Before
    fun setUp() {
        val a = com.noslop.app.data.Peer(author.publicKeyB64, "a", "", "a.onion", isTrusted = true, relationship = "ACCEPTED", isTemporary = false, isCreator = false)
        val c = com.noslop.app.data.Peer("c-key", "c", "", "c.onion", isTrusted = true, relationship = "ACCEPTED", isTemporary = false, isCreator = false)
        val dao = io.mockk.mockk<com.noslop.app.data.PeerDao>(relaxed = true)
        io.mockk.coEvery { dao.getAllPeersList() } returns listOf(a, c)
        io.mockk.coEvery { dao.getPeerByPublicKey(any()) } returns null
        io.mockk.coEvery { dao.getPeerByPublicKey(author.publicKeyB64) } returns a
        val repo = io.mockk.mockk<com.noslop.app.data.NoSlopRepository>(relaxed = true)
        io.mockk.coEvery { repo.getAppSetting(any()) } returns null
        io.mockk.coEvery { repo.getBurnableIdentity() } returns null
        val tx = io.mockk.mockk<MeshTransport>(relaxed = true)
        io.mockk.every { tx.repository } returns repo
        io.mockk.coEvery { tx.sendPacket("c.onion", any(), any()) } coAnswers {
            if (reachable) sent.add(thirdArg())
            reachable
        }
        GossipService.resetForTesting()
        GossipService.initialize(dao, tx, "local-key")
    }

    @After
    fun tearDown() = GossipService.resetForTesting()

    /** Drives the relay itself; what an incoming post must pass first is covered by GossipServiceTest. */
    private suspend fun relay(type: String, privacy: String = "public"): String {
        val id = UUID.randomUUID().toString()
        val packet = NetworkPacket(
            id = id, hops = 6, senderId = author.publicKeyB64, type = type,
            payload = com.google.gson.JsonObject().apply { addProperty("id", id) }
        )
        GossipService.forwardPacket(packet, isFriendsOnly = privacy != "public")
        kotlinx.coroutines.delay(300)
        return id
    }

    private suspend fun settle() = kotlinx.coroutines.delay(500)

    @Test
    fun aRelayedPostThatTimedOut_isSentWhenTheContactIsReachedAgain() = runBlocking<Unit> {
        val id = relay("POST")
        assertTrue(sent.isEmpty())
        reachable = true
        GossipService.recordSendSuccess("c.onion")
        settle()
        assertEquals(listOf(id), sent.map { it.id })
        assertEquals("relayed with one hop less, as our own envelope", 5 to "local-key", sent[0].hops to sent[0].senderId)
        GossipService.recordSendSuccess("c.onion")
        settle()
        assertEquals("sent once", 1, sent.size)
    }

    @Test
    fun aLaterRelayGoesBehindTheOneThatWaits() = runBlocking<Unit> {
        val post = relay("POST")
        reachable = true
        val edit = relay("EDIT_POST")
        settle()
        assertEquals(listOf(post, edit), sent.map { it.id })
    }

    @Test
    fun presenceAndFriendsOnlyContentAreNeverKept() = runBlocking<Unit> {
        relay("ANNOUNCE_PEER")
        relay("POST", privacy = "friends")
        reachable = true
        GossipService.recordSendSuccess("c.onion")
        settle()
        assertTrue(sent.isEmpty())
    }

    @Test
    fun aContactInCooldownGetsThePostAfterwards() = runBlocking<Unit> {
        repeat(3) { GossipService.recordSendFailure("c.onion") }
        reachable = true
        val id = relay("POST")
        assertTrue("no circuit is spent on a contact in cooldown", sent.isEmpty())
        GossipService.recordSendSuccess("c.onion")
        settle()
        assertEquals(listOf(id), sent.map { it.id })
    }
}
