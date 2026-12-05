// FILE: app/src/test/java/com/noslop/app/data/HubContactRemovalTest.kt
package com.noslop.app.data

import android.content.Context
import androidx.room.Room
import com.google.gson.Gson
import com.noslop.app.crypto.CryptoService
import com.noslop.app.mesh.GossipService
import com.noslop.app.mesh.MeshTransport
import com.noslop.app.mesh.NetworkPacket
import com.noslop.app.mesh.PeerHandshakePayload
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
 * NOSLOP_HUB_CONTACT_REMOVE_V1: a contact removed on a Hub-linked phone stays removed, unless they
 * deliberately follow again. Real repository and database; only the socket send is replaced.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HubContactRemovalTest {

    private lateinit var context: Context
    private lateinit var db: NoSlopDatabase
    private lateinit var repo: NoSlopRepository
    private lateinit var creator: CryptoService.IdentityKeys
    private val gson = Gson()

    private val alice = CryptoService.generateIdentity("alice")
    private val fan = CryptoService.generateIdentity("fan")

    @Before
    fun setup() = runBlocking<Unit> {
        GossipService.resetForTesting()
        MeshTransport.sendInterceptorForTesting = { _, _ -> true }
        context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, NoSlopDatabase::class.java).allowMainThreadQueries().build()
        repo = NoSlopRepository(context, db)
        repo.saveLocalIdentity("alice", alice, "mnemonic test word cloud phrase")
        creator = repo.generateBurnableIdentity()
    }

    @After
    fun tearDown() {
        repo.stopPresenceHeartbeat()
        MeshTransport.sendInterceptorForTesting = null
        GossipService.resetForTesting()
        db.close()
    }

    /** The CONNECTION_REQUEST the Hub accepted for the creator identity and queued as a follower notice. */
    private fun followerNotice(madeAt: Long) = NetworkPacket(
        id = UUID.randomUUID().toString(),
        hops = 3,
        senderId = fan.publicKeyB64,
        targetUserId = creator.publicKeyB64,
        type = "CONNECTION_REQUEST",
        payload = gson.toJsonTree(PeerHandshakePayload(
            id = UUID.randomUUID().toString(),
            fromUserId = fan.publicKeyB64,
            fromUsername = "fan",
            fromDisplayName = "fan",
            fromHomeNode = fan.onionAddress,
            fromEncryptionPublicKey = fan.encPublicKeyB64,
            timestamp = madeAt,
            targetUserId = creator.publicKeyB64
        ))
    )

    private suspend fun fanRow() = db.peerDao().getPeerByPublicKey(fan.publicKeyB64)

    @Test
    fun aNoticeQueuedBeforeTheRemoval_doesNotBringTheContactBack() = runBlocking {
        val madeAt = System.currentTimeMillis() - 60_000L
        repo.recordHubAcceptedFollower(followerNotice(madeAt))
        assertNotNull("the follower is recorded", fanRow())

        repo.deletePeer(fan.publicKeyB64)
        assertNull(fanRow())

        repo.recordHubAcceptedFollower(followerNotice(madeAt))
        assertNull("a notice made before the removal must not re-add them", fanRow())
    }

    @Test
    fun aRequestMadeAfterTheRemoval_isADeliberateRefollow() = runBlocking {
        repo.recordHubAcceptedFollower(followerNotice(System.currentTimeMillis() - 60_000L))
        repo.deletePeer(fan.publicKeyB64)
        assertNull(fanRow())

        repo.recordHubAcceptedFollower(followerNotice(System.currentTimeMillis() + 1_000L))
        assertNotNull("following again after the removal is allowed", fanRow())
    }

    @Test
    fun theRemovalSurvivesARestart() = runBlocking {
        repo.recordHubAcceptedFollower(followerNotice(System.currentTimeMillis() - 60_000L))
        repo.deletePeer(fan.publicKeyB64)
        GossipService.resetForTesting() // what a restart does to the in-memory record

        assertTrue(repo.removedAfter(fan.publicKeyB64, System.currentTimeMillis() - 30_000L))
        assertFalse(repo.removedAfter(fan.publicKeyB64, System.currentTimeMillis() + 1_000L))
        assertFalse("a contact never removed", repo.removedAfter(alice.publicKeyB64, 0L))
    }

    @Test
    fun aRemovalIsPushedToTheHubAtOnce_andHandshakesCheckTheStoredRemoval() {
        val root = File(".").canonicalFile
        val java = File(root, "src/main/java").let { if (it.exists()) it else File(root, "app/src/main/java") }
        val social = File(java, "com/noslop/app/data/MeshSocialRepository.kt").readText()
        val deletePeer = social.substringAfter("suspend fun deletePeer(").substringBefore("fun clearOutbox()")
        assertTrue(deletePeer.contains("meshTransport.repository.syncPeersWithHub()"))
        assertTrue(deletePeer.contains("\"deleted_peer_\$targetPub\""))
        val handshake = File(java, "com/noslop/app/mesh/HandshakePacketHandler.kt").readText()
        assertTrue(handshake.contains("repo.removedAfter(handPay.fromUserId, handPay.timestamp)"))
    }
}
