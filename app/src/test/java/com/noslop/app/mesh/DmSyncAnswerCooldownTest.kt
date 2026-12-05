// FILE: app/src/test/java/com/noslop/app/mesh/DmSyncAnswerCooldownTest.kt
package com.noslop.app.mesh

import android.content.Context
import androidx.room.Room
import com.google.gson.Gson
import com.noslop.app.crypto.CryptoService
import com.noslop.app.data.ChatMessage
import com.noslop.app.data.NoSlopDatabase
import com.noslop.app.data.NoSlopRepository
import com.noslop.app.data.Peer
import com.noslop.app.data.PeerRelationship
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * NOSLOP_DM_SYNC_ANSWER_COOLDOWN_V1: a contact that keeps asking for a DM sync gets the same messages
 * re-sent at most every 5 minutes; anything new is answered at once. Real repository and database,
 * real keys; only the socket send is replaced.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DmSyncAnswerCooldownTest {

    private lateinit var context: Context
    private lateinit var db: NoSlopDatabase
    private lateinit var repo: NoSlopRepository
    private lateinit var dm: DmPacketHandler
    private val gson = Gson()

    private val alice = CryptoService.generateIdentity("alice")
    private val bob = CryptoService.generateIdentity("bob")
    private val carol = CryptoService.generateIdentity("carol")

    private val sent = java.util.concurrent.CopyOnWriteArrayList<Pair<String, NetworkPacket>>()
    private var now = 1_000_000_000L

    @Before
    fun setup() = runBlocking<Unit> {
        GossipService.resetForTesting()
        MeshTransport.sendInterceptorForTesting = { onion, packet -> sent.add(onion to packet); true }
        context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, NoSlopDatabase::class.java).allowMainThreadQueries().build()
        repo = NoSlopRepository(context, db)
        repo.saveLocalIdentity("alice", alice, "mnemonic test word cloud phrase")
        dm = DmPacketHandler(repo, db)
        dm.syncAnswerClock = { now }
        db.peerDao().insertPeer(contact(bob))
        db.peerDao().insertPeer(contact(carol))
        sent.clear()
    }

    @After
    fun tearDown() {
        repo.stopPresenceHeartbeat()
        MeshTransport.sendInterceptorForTesting = null
        GossipService.resetForTesting()
        db.close()
    }

    private fun contact(keys: CryptoService.IdentityKeys) = Peer(
        publicKeyB64 = keys.publicKeyB64, handle = keys.displayName, tripcode = keys.tripcode,
        onionAddress = keys.onionAddress, encPublicKeyB64 = keys.encPublicKeyB64,
        relationship = PeerRelationship.ACCEPTED
    )

    private fun syncRequest(from: CryptoService.IdentityKeys) = NetworkPacket(
        id = UUID.randomUUID().toString(),
        hops = 3,
        senderId = from.publicKeyB64,
        targetUserId = alice.publicKeyB64,
        type = "DM_SYNC_REQUEST",
        payload = gson.toJsonTree(DmSyncRequestPayload(since = 0L))
    )

    /** A message Alice sent to [to] at [ts]. */
    private suspend fun ourMessage(to: CryptoService.IdentityKeys, ts: Long): String {
        val id = UUID.randomUUID().toString()
        val (ct, nonce) = CryptoService.encryptDMV2("hi", to.encPublicKeyB64, alice.encPrivateKeyB64, alice.publicKeyB64, to.publicKeyB64, id, null, ts)
        db.messageDao().insertMessage(ChatMessage(id = id, chatWithPeerPub = to.publicKeyB64, senderPub = alice.publicKeyB64, ciphertext = ct, nonce = nonce, timestamp = ts, deliveryStatus = "SENT"))
        return id
    }

    private fun resentTo(keys: CryptoService.IdentityKeys) =
        sent.filter { it.second.targetUserId == keys.publicKeyB64 && it.second.type == "MESSAGE" }.map { it.second.getMessagePayload()!!.id }

    @Test
    fun theSameMessagesAreNotResentWithinTheCooldown_andAreAfterIt() = runBlocking {
        val a = ourMessage(bob, 1_000L)
        val b = ourMessage(bob, 2_000L)

        assertTrue(dm.handleDmSyncRequest(syncRequest(bob), alice))
        assertEquals(listOf(a, b), resentTo(bob))

        sent.clear()
        now += 60_000L
        assertTrue("a repeat is still handled", dm.handleDmSyncRequest(syncRequest(bob), alice))
        assertEquals("nothing is re-sent within the cooldown", emptyList<String>(), resentTo(bob))

        now += DmPacketHandler.DM_SYNC_ANSWER_COOLDOWN_MS
        assertTrue(dm.handleDmSyncRequest(syncRequest(bob), alice))
        assertEquals("after the cooldown they go out again", listOf(a, b), resentTo(bob))
    }

    @Test
    fun aNewMessageIsAnsweredAtOnce() = runBlocking {
        val a = ourMessage(bob, 1_000L)
        assertTrue(dm.handleDmSyncRequest(syncRequest(bob), alice))
        assertEquals(listOf(a), resentTo(bob))

        sent.clear()
        now += 1_000L
        val b = ourMessage(bob, 2_000L)
        assertTrue(dm.handleDmSyncRequest(syncRequest(bob), alice))
        assertEquals(listOf(a, b), resentTo(bob))
    }

    @Test
    fun eachContactHasItsOwnCooldown() = runBlocking {
        val toBob = ourMessage(bob, 1_000L)
        val toCarol = ourMessage(carol, 1_500L)
        assertTrue(dm.handleDmSyncRequest(syncRequest(bob), alice))
        assertTrue(dm.handleDmSyncRequest(syncRequest(carol), alice))
        assertEquals(listOf(toBob), resentTo(bob))
        assertEquals(listOf(toCarol), resentTo(carol))
    }
}
