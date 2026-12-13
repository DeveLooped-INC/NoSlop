package com.noslop.app.mesh

import androidx.room.Room
import com.google.gson.Gson
import com.noslop.app.crypto.CryptoService
import com.noslop.app.data.NoSlopDatabase
import com.noslop.app.data.NoSlopRepository
import com.noslop.app.data.Peer
import com.noslop.app.data.PeerRelationship
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * NOSLOP_DM_NOTIFICATION_SWITCH_V1: Settings > Notifications > "Direct messages" decides whether an
 * incoming message raises an alert. The message itself is stored either way.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DmNotificationSwitchTest {

    private lateinit var db: NoSlopDatabase
    private lateinit var repo: NoSlopRepository
    private lateinit var dm: DmPacketHandler
    private val alice = CryptoService.generateIdentity("alice") // this device
    private val bob = CryptoService.generateIdentity("bob")

    @Before
    fun setup() = runBlocking<Unit> {
        GossipService.resetForTesting()
        MeshTransport.sendInterceptorForTesting = { _, _ -> true }
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, NoSlopDatabase::class.java).allowMainThreadQueries().build()
        repo = NoSlopRepository(context, db)
        repo.saveLocalIdentity("alice", alice, "mnemonic test word cloud phrase")
        dm = DmPacketHandler(repo, db)
        db.peerDao().insertPeer(
            Peer(
                publicKeyB64 = bob.publicKeyB64, handle = "bob", tripcode = bob.tripcode, onionAddress = bob.onionAddress,
                encPublicKeyB64 = bob.encPublicKeyB64, relationship = PeerRelationship.ACCEPTED
            )
        )
    }

    @After
    fun tearDown() {
        repo.stopPresenceHeartbeat()
        MeshTransport.sendInterceptorForTesting = null
        GossipService.resetForTesting()
        db.close()
    }

    private fun message(id: String): NetworkPacket {
        val ts = System.currentTimeMillis()
        val (ct, nonce) = CryptoService.encryptDMV2("hi", alice.encPublicKeyB64, bob.encPrivateKeyB64, bob.publicKeyB64, alice.publicKeyB64, id, null, ts)
        return NetworkPacket(
            id = UUID.randomUUID().toString(), hops = 3, senderId = bob.publicKeyB64, targetUserId = alice.publicKeyB64,
            type = "MESSAGE", payload = Gson().toJsonTree(EncryptedPayload(id = id, nonce = nonce, ciphertext = ct, timestamp = ts, v = 2))
        )
    }

    private suspend fun alerts() = db.notificationDao().getAllNotifications().first().count { it.type == "DM" }

    @Test
    fun switchOn_messageIsStored_andAlerts() = runBlocking<Unit> {
        repo.updateNotificationSettings(repo.getNotificationSettings().copy(dms = true))
        val id = UUID.randomUUID().toString()
        assertTrue(dm.handleDirectMessage(message(id), alice))
        assertNotNull(db.messageDao().getMessageById(id))
        assertEquals(1, alerts())
    }

    @Test
    fun switchOff_messageIsStored_butNoAlert() = runBlocking<Unit> {
        repo.updateNotificationSettings(repo.getNotificationSettings().copy(dms = false))
        val id = UUID.randomUUID().toString()
        assertTrue(dm.handleDirectMessage(message(id), alice))
        assertNotNull("the message still arrives", db.messageDao().getMessageById(id))
        assertEquals(0, alerts())
    }
}
