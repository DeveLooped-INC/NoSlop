package com.noslop.app.data

import androidx.room.Room
import com.noslop.app.crypto.CryptoService
import com.noslop.app.mesh.GossipService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * NOSLOP_V1_DM_REFUSED_V1: a DM pulled from the Hub is stored as v2 in both directions, bound to its id,
 * direction and timestamp, and the chat screen's decryptDMForDisplay opens it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HubDmSealTest {

    private lateinit var db: NoSlopDatabase
    private lateinit var repo: NoSlopRepository
    private val alice = CryptoService.generateIdentity("alice") // this device
    private val bob = CryptoService.generateIdentity("bob")     // the contact
    private val ts = 1_700_000_000_000L

    @Before
    fun setup() {
        GossipService.resetForTesting()
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, NoSlopDatabase::class.java).allowMainThreadQueries().build()
        repo = NoSlopRepository(context, db)
    }

    @After
    fun tearDown() {
        repo.stopPresenceHeartbeat()
        db.close()
    }

    private fun display(ct: String, nonce: String, senderPub: String, id: String) = CryptoService.decryptDMForDisplay(
        ciphertextB64 = ct, nonceB64 = nonce, theirEncPubB64 = bob.encPublicKeyB64, myEncPrivB64 = alice.encPrivateKeyB64,
        myEdPub = alice.publicKeyB64, senderEdPub = senderPub, peerEdPub = bob.publicKeyB64, msgId = id, timestamp = ts
    )

    @Test
    fun aMessageFromThePeer_isSealedAsV2PeerToUs() {
        val (ct, nonce) = repo.sealHubDm("from bob", "m-1", bob.publicKeyB64, bob.publicKeyB64, bob.encPublicKeyB64, alice, ts)
        assertEquals("from bob", display(ct, nonce, bob.publicKeyB64, "m-1"))
        assertEquals(
            "from bob",
            CryptoService.decryptDMV2(ct, nonce, bob.encPublicKeyB64, alice.encPrivateKeyB64, bob.publicKeyB64, alice.publicKeyB64, "m-1", null, ts)
        )
    }

    @Test
    fun ourOwnMessage_isSealedAsV2UsToPeer() {
        val (ct, nonce) = repo.sealHubDm("from alice", "m-2", alice.publicKeyB64, bob.publicKeyB64, bob.encPublicKeyB64, alice, ts)
        assertEquals("from alice", display(ct, nonce, alice.publicKeyB64, "m-2"))
        assertEquals(
            "from alice",
            CryptoService.decryptDMV2(ct, nonce, bob.encPublicKeyB64, alice.encPrivateKeyB64, alice.publicKeyB64, bob.publicKeyB64, "m-2", null, ts)
        )
    }
}
