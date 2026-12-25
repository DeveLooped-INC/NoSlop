package com.noslop.app.mesh

import android.content.Context
import androidx.room.Room
import com.google.gson.Gson
import com.noslop.app.crypto.CryptoService
import com.noslop.app.data.NoSlopDatabase
import com.noslop.app.data.NoSlopRepository
import com.noslop.app.data.Peer
import com.noslop.app.data.PeerRelationship
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * NOSLOP_REMOVAL_CONFIRMED_V1 over real sockets and the real repository: Alice is the phone under test, Bob
 * the other end of a TCP connection with real keys (as in [HandshakeReplyPathTest]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PeerRemovedConfirmTest {
    private lateinit var db: NoSlopDatabase
    private lateinit var repo: NoSlopRepository
    private lateinit var transport: MeshTransport
    private val gson = Gson()
    private val alice = CryptoService.generateIdentity("alice")
    private val bob = CryptoService.generateIdentity("bob")
    private val sent = CopyOnWriteArrayList<NetworkPacket>()

    @Before
    fun setup() = runBlocking<Unit> {
        GossipService.resetForTesting()
        EnvelopeAuth.resetForTesting()
        MeshTransport.sendInterceptorForTesting = { _, p -> sent += p; false }
        val context: Context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, NoSlopDatabase::class.java).allowMainThreadQueries().build()
        repo = NoSlopRepository(context, db)
        repo.saveLocalIdentity("alice", alice, "mnemonic test word cloud phrase")
        transport = MeshTransport(repo, listenPort = 0)
        transport.startListening()
        until("the listener is up") { transport.isListening && transport.boundPort > 0 }
        addBob()
    }

    @After
    fun tearDown() {
        transport.stopListening()
        repo.stopPresenceHeartbeat()
        MeshTransport.sendInterceptorForTesting = null
        GossipService.resetForTesting()
        db.close()
    }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!ok()) { assertTrue("timed out: $what", System.currentTimeMillis() < end); Thread.sleep(20) }
    }

    private suspend fun addBob() = db.peerDao().insertPeer(Peer(
        bob.publicKeyB64, "bob", "", bob.onionAddress, bob.encPublicKeyB64, isTrusted = true, relationship = PeerRelationship.ACCEPTED
    ))

    private suspend fun bobRow() = db.peerDao().getPeerByPublicKey(bob.publicKeyB64)

    private fun removalByBob(at: Long): NetworkPacket {
        val sig = CryptoService.sign(CryptoService.encodeForSigning(bob.publicKeyB64, at.toString()), bob.privateKeyB64)
        return EnvelopeAuth.sign(NetworkPacket(
            id = UUID.randomUUID().toString(), hops = 1, senderId = bob.publicKeyB64, targetUserId = alice.publicKeyB64,
            type = "PEER_REMOVED", payload = gson.toJsonTree(PeerRemovedPayload(bob.publicKeyB64, at, sig)), signature = sig
        ), bob)
    }

    private fun ackByBob(at: Long, signer: CryptoService.IdentityKeys = bob): NetworkPacket {
        val sig = CryptoService.sign(PeerRemovedAckPayload.signed(bob.publicKeyB64, alice.publicKeyB64, at), signer.privateKeyB64)
        return EnvelopeAuth.sign(NetworkPacket(
            id = UUID.randomUUID().toString(), hops = 1, senderId = bob.publicKeyB64, targetUserId = alice.publicKeyB64,
            type = "PEER_REMOVED_ACK", payload = gson.toJsonTree(PeerRemovedAckPayload(bob.publicKeyB64, alice.publicKeyB64, at, sig)), signature = sig
        ), bob)
    }

    private fun tellAlice(packet: NetworkPacket): NetworkPacket =
        Socket(InetAddress.getLoopbackAddress(), transport.boundPort).use { s ->
            s.getOutputStream().apply { write((packet.toJson() + "\n").toByteArray()); flush() }
            s.soTimeout = 10_000
            NetworkPacket.fromJson(FrameReader(s.getInputStream(), 1 shl 20).next()!!)
        }

    @Test
    fun aRemovalIsConfirmedOnTheSameConnection_andARepeatRemovesNothing() = runBlocking<Unit> {
        val at = System.currentTimeMillis()
        val answer = tellAlice(removalByBob(at))
        assertEquals("PEER_REMOVED_ACK", answer.type)
        val ack = answer.getPeerRemovedAckPayload()!!
        assertEquals(listOf(alice.publicKeyB64, bob.publicKeyB64, at), listOf(ack.userId, ack.removerId, ack.timestamp))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(answer))
        assertNull(bobRow())

        addBob() // contacts anew; the first confirmation was lost, so the notice comes again
        assertEquals("PEER_REMOVED_ACK", tellAlice(removalByBob(at)).type)
        assertNotNull("an old notice removed a new contact", bobRow())

        assertEquals("PEER_REMOVED_ACK", tellAlice(removalByBob(at + 1)).type)
        assertNull("a new removal counts", bobRow())
    }

    @Test
    fun aRemovalThatCouldNotBeSent_waits_untilBobConfirmsIt() = runBlocking<Unit> {
        repo.deletePeer(bob.publicKeyB64)
        until("the first try") { sent.any { it.type == "PEER_REMOVED" } }
        val waiting = repo.meshSocialRepository.removalNotices
        val at = waiting.waitingFor().single().removedAt

        assertTrue("a forged confirmation", !repo.handleIncomingPacket(ackByBob(at, signer = alice)))
        assertEquals(1, waiting.waitingFor().size)
        assertTrue(repo.handleIncomingPacket(ackByBob(at)))
        assertTrue(waiting.waitingFor().isEmpty())
    }

    @Test
    fun theSenderReadsTheConfirmationOnItsOwnConnection() = runBlocking<Unit> {
        repo.deletePeer(bob.publicKeyB64)
        until("the first try") { sent.any { it.type == "PEER_REMOVED" } }
        val waiting = repo.meshSocialRepository.removalNotices
        val notice = sent.first { it.type == "PEER_REMOVED" }
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val node = thread {
                server.accept().use { s ->
                    val got = NetworkPacket.fromJson(FrameReader(s.getInputStream(), 1 shl 20).next()!!)
                    s.getOutputStream().apply { write((ackByBob(got.getPeerRemovedPayload()!!.timestamp).toJson() + "\n").toByteArray()); flush() }
                    Thread.sleep(300)
                }
            }
            Socket(InetAddress.getLoopbackAddress(), server.localPort).use { s ->
                assertEquals(1, transport.exchangeOverSocket(s, notice, MeshTransport.REMOVAL_REPLY_WINDOW_MS))
            }
            node.join(5_000)
        }
        assertTrue(waiting.waitingFor().isEmpty())
    }
}
