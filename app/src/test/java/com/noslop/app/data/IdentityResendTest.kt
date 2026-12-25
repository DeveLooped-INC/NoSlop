package com.noslop.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_IDENTITY_RESEND_V1: an IDENTITY_UPDATE went out once, so a contact that missed it (in the UI
 * checks: Tor on the renaming phone failed for two minutes) kept the old name for good. It is sent
 * again to a contact that comes back, at most every 10 minutes per contact.
 */
class IdentityResendTest {
    private val now = 1_800_000_000_000L
    private val window = MeshSocialRepository.IDENTITY_RESEND_MIN_MS
    private val appDir: File = listOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/java").isDirectory } ?: error("app sources not found from ${File(".").absolutePath}")
    private fun read(rel: String) = File(appDir, "src/main/java/com/noslop/app/$rel").readText()

    @Test
    fun aContactNeverSentToIsDue() = assertTrue(MeshSocialRepository.identityResendDue(null, now))

    @Test
    fun withinTheWindowItIsNotSentAgain() =
        assertFalse(MeshSocialRepository.identityResendDue(now - window + 1, now))

    @Test
    fun aWindowLaterItIsDueAgain() {
        assertTrue(MeshSocialRepository.identityResendDue(now - window, now))
        assertTrue(MeshSocialRepository.identityResendDue(now - 5 * window, now))
    }

    @Test
    fun itIsSentAgainWhenAContactComesBack() {
        val announce = read("mesh/HandshakePacketHandler.kt")
        val back = announce.substring(announce.indexOf("if (wasOffline) {")).substringBefore("}")
        assertTrue("on an announcement after we had marked it offline", back.contains("repo.sendIdentityUpdateTo("))
        val sync = read("mesh/SyncPacketHandler.kt")
        val request = sync.substring(sync.indexOf("suspend fun handleInventorySyncRequest("))
            .substringBefore("private suspend fun answerInventorySyncRequest(")
        assertTrue("when it asks us for an inventory sync", request.contains("repo.sendIdentityUpdateTo(it)"))
    }

    @Test
    fun itGoesToThatContactOnly_withTheIdentityItKnows_signedNow() {
        val repo = read("data/MeshSocialRepository.kt")
        val body = repo.substring(repo.indexOf("suspend fun sendIdentityUpdateTo(")).substringBefore("\n    }\n")
        assertTrue("contacts only", body.contains("if (!peer.isTrusted"))
        assertTrue("personal or creator, as that contact knows us", body.contains("identityRouter.forPeer(peer.publicKeyB64, peer)"))
        assertTrue("to that contact", body.contains("targetUserId = peer.publicKeyB64"))
        assertTrue("signed with a fresh time (older than 5 minutes is ignored)", body.contains("now.toString()"))
        assertTrue(body.contains("identityResendDue("))
    }
}
