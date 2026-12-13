package com.noslop.app.mesh

import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * NOSLOP_OWN_CONTENT_NEVER_DROPPED_V1: a copy of our own content that the transport could not send goes to
 * the outbox for that peer; presence announcements are still simply dropped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OwnContentRetryTest {

    private fun setUp(sendSucceeds: Boolean): com.noslop.app.data.NoSlopRepository {
        val dao = io.mockk.mockk<com.noslop.app.data.PeerDao>(relaxed = true)
        val friend = com.noslop.app.data.Peer("friend-key", "", "", "friend.onion", isTrusted = true, relationship = "ACCEPTED", isTemporary = false, isCreator = false)
        io.mockk.coEvery { dao.getAllPeersList() } returns listOf(friend)
        val repo = io.mockk.mockk<com.noslop.app.data.NoSlopRepository>(relaxed = true)
        io.mockk.coEvery { repo.getAppSetting(any()) } returns null
        val tx = io.mockk.mockk<MeshTransport>(relaxed = true)
        io.mockk.every { tx.repository } returns repo
        io.mockk.coEvery { tx.sendPacket(any(), any(), any()) } returns sendSucceeds
        GossipService.resetForTesting()
        GossipService.initialize(dao, tx, "local-key")
        return repo
    }

    private fun friendsPost(id: String) = NetworkPacket(
        id = id, hops = 1, senderId = "local-key", type = "POST",
        payload = com.google.gson.Gson().toJsonTree(
            PostPayload(
                id = "post-$id", authorId = "local-key", authorName = "me", authorPublicKey = "local-key",
                originNode = null, content = "hello", timestamp = System.currentTimeMillis(), privacy = "friends"
            )
        )
    )

    @Test
    fun anUnsentPostIsQueuedForThatPeer() = runBlocking<Unit> {
        val repo = setUp(sendSucceeds = false)
        GossipService.broadcast(friendsPost("p-unsent"))
        io.mockk.verify(timeout = 2_000L) { repo.enqueueForRetry("friend-key", match { it.type == "POST" }) }
    }

    @Test
    fun aSentPostIsNotQueued() = runBlocking<Unit> {
        val repo = setUp(sendSucceeds = true)
        GossipService.broadcast(friendsPost("p-sent"))
        kotlinx.coroutines.delay(500)
        io.mockk.verify(exactly = 0) { repo.enqueueForRetry(any(), any()) }
    }

    @Test
    fun anUnsentPresenceAnnouncementIsNotQueued() = runBlocking<Unit> {
        val repo = setUp(sendSucceeds = false)
        GossipService.broadcast(
            NetworkPacket(id = "a-1", hops = 1, senderId = "local-key", type = "ANNOUNCE_PEER", payload = com.google.gson.JsonObject())
        )
        kotlinx.coroutines.delay(500)
        io.mockk.verify(exactly = 0) { repo.enqueueForRetry(any(), any()) }
    }
}
