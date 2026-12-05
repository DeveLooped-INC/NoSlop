// FILE: app/src/test/java/com/noslop/app/data/HubDmPullGuardTest.kt
package com.noslop.app.data

import android.content.Context
import androidx.room.Room
import com.noslop.app.crypto.CryptoService
import com.noslop.app.mesh.DmPacketHandler
import com.noslop.app.mesh.GossipService
import com.noslop.app.mesh.MeshTransport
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
import java.io.File

/**
 * NOSLOP_HUB_DM_PULL_GUARD_V1: a DM the Hub still holds is stored on the phone only for a current contact
 * with an X25519 key, and never one from before the contact was removed or the chat was cleared. Real
 * repository and database.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HubDmPullGuardTest {

    private lateinit var context: Context
    private lateinit var db: NoSlopDatabase
    private lateinit var repo: NoSlopRepository

    private val alice = CryptoService.generateIdentity("alice")
    private val bob = CryptoService.generateIdentity("bob")
    private val t = 1_800_000_000_000L

    @Before
    fun setup() = runBlocking<Unit> {
        GossipService.resetForTesting()
        MeshTransport.sendInterceptorForTesting = { _, _ -> true }
        context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, NoSlopDatabase::class.java).allowMainThreadQueries().build()
        repo = NoSlopRepository(context, db)
        repo.saveLocalIdentity("alice", alice, "mnemonic test word cloud phrase")
    }

    @After
    fun tearDown() {
        repo.stopPresenceHeartbeat()
        MeshTransport.sendInterceptorForTesting = null
        GossipService.resetForTesting()
        db.close()
    }

    private suspend fun addBob(encKey: String = bob.encPublicKeyB64) = db.peerDao().insertPeer(Peer(
        publicKeyB64 = bob.publicKeyB64, handle = "bob", tripcode = bob.tripcode,
        onionAddress = bob.onionAddress, encPublicKeyB64 = encKey,
        relationship = PeerRelationship.ACCEPTED
    ))

    @Test
    fun notForSomeoneWhoIsNotAContact_norOneWithoutAnEncryptionKey() = runBlocking {
        assertNull("removed or unknown: sealing would need their key", repo.hubDmPeer(bob.publicKeyB64, t))
        addBob(encKey = "")
        assertNull(repo.hubDmPeer(bob.publicKeyB64, t))
        addBob()
        assertEquals(bob.publicKeyB64, repo.hubDmPeer(bob.publicKeyB64, t)?.publicKeyB64)
    }

    @Test
    fun notFromBeforeTheContactWasRemoved_evenAfterTheyFollowAgain() = runBlocking {
        addBob()
        db.appSettingDao().insertSetting(AppSetting("deleted_peer_${bob.publicKeyB64}", t.toString()))
        assertNull("the old conversation stays gone", repo.hubDmPeer(bob.publicKeyB64, t - 60_000))
        assertNull(repo.hubDmPeer(bob.publicKeyB64, t))
        assertNotNull("what they write after following again is kept", repo.hubDmPeer(bob.publicKeyB64, t + 1))
    }

    @Test
    fun notFromBeforeTheChatWasCleared() = runBlocking {
        addBob()
        db.appSettingDao().insertSetting(AppSetting(DmPacketHandler.DM_CLEARED_BEFORE_PREFIX + bob.publicKeyB64, t.toString()))
        assertNull(repo.hubDmPeer(bob.publicKeyB64, t - 1))
        assertNotNull(repo.hubDmPeer(bob.publicKeyB64, t + 1))
    }

    @Test
    fun bothHubPullsUseTheGuard_andRemovingAContactClearsItOnTheHub() {
        val root = File(".").canonicalFile
        val java = File(root, "src/main/java").let { if (it.exists()) it else File(root, "app/src/main/java") }
        val repoSrc = File(java, "com/noslop/app/data/NoSlopRepository.kt").readText()
        assertEquals("historical and incremental pulls", 2, Regex("""hubDmPeer\(peerPub, """).findAll(repoSrc).count())
        assertTrue("no sealing with the contact's signing key any more", !repoSrc.contains("?.takeIf { it.isNotBlank() } ?: peerPub"))
        val social = File(java, "com/noslop/app/data/MeshSocialRepository.kt").readText()
        val deletePeer = social.substringAfter("suspend fun deletePeer(").substringBefore("fun clearOutbox()")
        assertTrue(deletePeer.contains("meshTransport.repository.clearHubConversation(targetPub, removedAt)"))
    }
}
