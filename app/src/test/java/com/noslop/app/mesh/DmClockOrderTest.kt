// FILE: app/src/test/java/com/noslop/app/mesh/DmClockOrderTest.kt
package com.noslop.app.mesh

import android.content.Context
import androidx.room.Room
import com.google.gson.Gson
import com.noslop.app.crypto.CryptoService
import com.noslop.app.data.ChatMessage
import com.noslop.app.data.NoSlopDatabase
import com.noslop.app.data.NoSlopRepository
import com.noslop.app.data.Peer
import com.noslop.app.data.PeerClock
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
import java.io.File
import java.util.UUID

/**
 * NOSLOP_DM_CLOCK_ORDER_V1: a contact whose clock is minutes off still shows up in the order the chat was
 * written. Real repository, database, keys and DM handler; only the socket send and the receive clock are
 * replaced.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DmClockOrderTest {

    private lateinit var context: Context
    private lateinit var db: NoSlopDatabase
    private lateinit var repo: NoSlopRepository
    private lateinit var dm: DmPacketHandler
    private val gson = Gson()

    private val alice = CryptoService.generateIdentity("alice")
    private val bob = CryptoService.generateIdentity("bob")

    private val t = 1_800_000_000_000L
    private var now = t

    @Before
    fun setup() = runBlocking<Unit> {
        GossipService.resetForTesting()
        MeshTransport.sendInterceptorForTesting = { _, _ -> true }
        context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, NoSlopDatabase::class.java).allowMainThreadQueries().build()
        repo = NoSlopRepository(context, db)
        repo.saveLocalIdentity("alice", alice, "mnemonic test word cloud phrase")
        dm = DmPacketHandler(repo, db)
        dm.receiveClock = { now }
        db.peerDao().insertPeer(Peer(
            publicKeyB64 = bob.publicKeyB64, handle = "bob", tripcode = bob.tripcode,
            onionAddress = bob.onionAddress, encPublicKeyB64 = bob.encPublicKeyB64,
            relationship = PeerRelationship.ACCEPTED
        ))
    }

    @After
    fun tearDown() {
        repo.stopPresenceHeartbeat()
        MeshTransport.sendInterceptorForTesting = null
        GossipService.resetForTesting()
        db.close()
    }

    private fun packet(type: String, payload: Any) = NetworkPacket(
        id = UUID.randomUUID().toString(), hops = 3, senderId = bob.publicKeyB64,
        targetUserId = alice.publicKeyB64, type = type, payload = gson.toJsonTree(payload)
    )

    /** Bob's DM, stamped [ts] by Bob's clock. */
    private fun fromBob(ts: Long): Pair<String, NetworkPacket> {
        val id = UUID.randomUUID().toString()
        val (ct, nonce) = CryptoService.encryptDMV2("hi", alice.encPublicKeyB64, bob.encPrivateKeyB64, bob.publicKeyB64, alice.publicKeyB64, id, null, ts)
        return id to packet("MESSAGE", EncryptedPayload(id = id, nonce = nonce, ciphertext = ct, timestamp = ts, v = 2))
    }

    /** Bob's ACK for [msgId], stamped [ts] by Bob's clock. */
    private fun ackFromBob(msgId: String, ts: Long): NetworkPacket {
        val (ct, nonce) = CryptoService.encryptDMV2("ACK", alice.encPublicKeyB64, bob.encPrivateKeyB64, bob.publicKeyB64, alice.publicKeyB64, msgId, null, ts, CryptoService.DM_AAD_ACK)
        return packet("DM_ACK", DmAckPayload(msgId = msgId, nonce = "", ciphertext = "", timestamp = ts, v = 3, ackNonce = nonce, ackCiphertext = ct))
    }

    /** Alice's message to Bob, written at [ts] on her clock. */
    private suspend fun fromAlice(ts: Long): String {
        val id = UUID.randomUUID().toString()
        val (ct, nonce) = CryptoService.encryptDMV2("hi", bob.encPublicKeyB64, alice.encPrivateKeyB64, alice.publicKeyB64, bob.publicKeyB64, id, null, ts)
        db.messageDao().insertMessage(ChatMessage(id = id, chatWithPeerPub = bob.publicKeyB64, senderPub = alice.publicKeyB64, ciphertext = ct, nonce = nonce, timestamp = ts, deliveryStatus = "SENT"))
        return id
    }

    private suspend fun bobOffset() = repo.peerClockOffsets(setOf(bob.publicKeyB64))[bob.publicKeyB64] ?: 0L

    private suspend fun shown(): List<String> {
        val stored = db.messageDao().getMessagesWithPeerList(bob.publicKeyB64)
        return PeerClock.sortForDisplay(stored, repo.peerClockOffsets(stored.mapTo(HashSet()) { it.senderPub })).map { it.id }
    }

    @Test
    fun bobsClockAhead_hisAnswerShowsBetweenOurMessages() = runBlocking {
        val first = fromAlice(t)
        now = t + 60_000
        val (answer, pkt) = fromBob(t + 60_000 + 210_000)  // Bob's clock is 3½ minutes ahead
        assertTrue(dm.handleDirectMessage(pkt, alice))
        now = t + 90_000
        val reply = fromAlice(t + 90_000)

        assertEquals(210_000L, bobOffset())
        assertEquals("stored in sender time", listOf(first, reply, answer), db.messageDao().getMessagesWithPeerList(bob.publicKeyB64).map { it.id })
        assertEquals("shown in the order written", listOf(first, answer, reply), shown())
    }

    @Test
    fun bobsClockBehind_isLearntFromHisAck() = runBlocking {
        val first = fromAlice(t)
        now = t + 4_000
        assertTrue(dm.handleDmAck(ackFromBob(first, t + 2_000 - 210_000), alice))  // Bob is 3½ minutes behind
        assertEquals(-210_000L, bobOffset())

        now = t + 60_000
        val (answer, pkt) = fromBob(t + 60_000 - 210_000)
        assertTrue(dm.handleDirectMessage(pkt, alice))
        assertEquals("shown after the message it answers", listOf(first, answer), shown())
    }

    @Test
    fun bobFixingHisClock_dropsTheCorrection_andTheEstimateSurvivesARestart() = runBlocking {
        val first = fromAlice(t)
        now = t + 4_000
        assertTrue(dm.handleDmAck(ackFromBob(first, t + 212_000), alice))
        assertEquals(210_000L, bobOffset())

        val reopened = NoSlopRepository(context, db)
        try {
            assertEquals("kept across a restart", 210_000L, reopened.peerClockOffsets(setOf(bob.publicKeyB64))[bob.publicKeyB64])
        } finally {
            reopened.stopPresenceHeartbeat()
        }

        val second = fromAlice(t + 600_000)
        now = t + 604_000
        assertTrue(dm.handleDmAck(ackFromBob(second, t + 602_000), alice))
        assertEquals(0L, bobOffset())
    }

    @Test
    fun theViewModelAndBothChatScreensUseOurClock() {
        val root = File(".").canonicalFile
        val java = File(root, "src/main/java").let { if (it.exists()) it else File(root, "app/src/main/java") }
        val app = File(java, "com/noslop/app")
        val vm = File(app, "ui/NoSlopViewModel.kt").readText()
        assertTrue(vm.contains("PeerClock.sortForDisplay(list, offsets)"))
        assertTrue(vm.contains("_chatClockOffsets.value = offsets"))
        for (screen in listOf("ui/components/ChatThreadScreen.kt", "ui/components/GroupChatThreadScreen.kt")) {
            val src = File(app, screen).readText()
            assertTrue("$screen labels on our clock", src.contains("PeerClock.localTime(msg, clockOffsets)"))
        }
        assertTrue("decryption still uses the sealed time", File(app, "ui/components/ChatThreadScreen.kt").readText().contains("timestamp = msg.timestamp"))
        val handler = File(app, "mesh/DmPacketHandler.kt").readText()
        assertEquals("a sample from every stored DM and every authenticated ACK", 2, Regex("recordPeerClockSample\\(packet\\.senderId").findAll(handler).count())
    }
}
