package com.noslop.app.mesh

import android.content.Context
import androidx.room.Room
import com.noslop.app.crypto.CryptoService
import com.noslop.app.data.MeshComment
import com.noslop.app.data.NoSlopDatabase
import com.noslop.app.data.NoSlopRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: comments we edited before the pre-audit cleanup were signed in the
 * retired `|`-joined form, which peers now refuse when the comment is re-served in a sync reply. The
 * Tor-start re-issue gives our own comments a canonical signature. Real Room database and repository.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommentSignatureReissueTest {

    private lateinit var context: Context
    private lateinit var db: NoSlopDatabase
    private lateinit var repo: NoSlopRepository

    private val bob = CryptoService.generateIdentity("bob")     // this device
    private val alice = CryptoService.generateIdentity("alice") // someone else
    private val digest = "cd".repeat(32)
    private val ts = 1_700_000_000_000L

    @Before
    fun setup() = runBlocking<Unit> {
        GossipService.resetForTesting()
        context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, NoSlopDatabase::class.java).allowMainThreadQueries().build()
        repo = NoSlopRepository(context, db)
        repo.saveLocalIdentity("bob", bob, "test mnemonic cloud")
        MediaManager.initialize(repo)
    }

    @After
    fun tearDown() {
        repo.stopPresenceHeartbeat()
        MediaManager.resetForTesting()
        db.close()
    }

    private fun comment(id: String, signature: String, author: CryptoService.IdentityKeys = bob, mediaId: String? = null) = MeshComment(
        id = id, postId = "post-1", authorPublicKeyB64 = author.publicKeyB64, authorHandle = "x",
        content = "edited text", timestamp = ts, signature = signature,
        mediaId = mediaId, mediaType = mediaId?.let { "image" }
    )

    private fun pipeSig(id: String, keys: CryptoService.IdentityKeys = bob) =
        CryptoService.sign("post-1|$id|edited text|$ts", keys.privateKeyB64)

    private fun stored(id: String) = runBlocking { db.commentDao().getCommentById(id)!! }

    @Test
    fun reissue_replacesARetiredPipeSignatureOnOurOwnComment() = runBlocking<Unit> {
        val old = pipeSig("c-1")
        db.commentDao().insertComment(comment("c-1", old))

        repo.reissueLocalCommentsWithCanonicalSignatures()

        val c = stored("c-1")
        assertNotEquals(old, c.signature)
        assertEquals(
            SigningPayloads.CommentSignature.WITHOUT_MEDIA_HASH,
            SigningPayloads.verifyComment(c.postId, c.id, c.content, c.timestamp, c.authorAvatarB64, null, c.signature, bob.publicKeyB64)
        )
    }

    @Test
    fun reissue_keepsACanonicalSignature() = runBlocking<Unit> {
        val sig = CryptoService.sign(SigningPayloads.comment("post-1", "c-2", "edited text", ts, null), bob.privateKeyB64)
        db.commentDao().insertComment(comment("c-2", sig))

        repo.reissueLocalCommentsWithCanonicalSignatures()

        assertEquals(sig, stored("c-2").signature)
    }

    @Test
    fun reissue_bindsTheMediaDigestWhenItIsKnown() = runBlocking<Unit> {
        db.commentDao().insertComment(comment("c-3", pipeSig("c-3"), mediaId = "comment_attach_1.gif"))
        repo.recordMediaDigest("comment_attach_1.gif", digest)

        repo.reissueLocalCommentsWithCanonicalSignatures()

        val c = stored("c-3")
        assertEquals(
            SigningPayloads.CommentSignature.WITH_MEDIA_HASH,
            SigningPayloads.verifyComment(c.postId, c.id, c.content, c.timestamp, c.authorAvatarB64, digest, c.signature, bob.publicKeyB64)
        )
    }

    @Test
    fun reissue_leavesOtherAuthorsAndDeletedCommentsAlone() = runBlocking<Unit> {
        val theirs = pipeSig("c-4", alice)
        db.commentDao().insertComment(comment("c-4", theirs, author = alice))
        val mine = pipeSig("c-5")
        db.commentDao().insertComment(comment("c-5", mine))
        db.commentDao().deleteCommentWithTombstone("c-5", bob.publicKeyB64, ts + 1)
        val deletedSig = stored("c-5").signature

        repo.reissueLocalCommentsWithCanonicalSignatures()

        assertEquals(theirs, stored("c-4").signature)
        assertEquals(deletedSig, stored("c-5").signature)
    }
}
