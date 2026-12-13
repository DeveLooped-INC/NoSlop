package com.noslop.app.mesh

import com.google.gson.Gson
import com.noslop.app.crypto.CryptoService
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Format-locking tests for [MeshPacketVerifier].
 *
 * WHY THIS FILE EXISTS
 * Each signing format is restated here by hand, independently of the sender,
 * the handler and MeshPacketVerifier, so a one-sided change to a format fails
 * the build instead of silently dropping valid packets. Since
 * NOSLOP_CANONICAL_SIGNATURES_ONLY_V1 (pre-audit cleanup, Dec 2026) every type
 * accepts exactly one canonical form; the tests also pin that the retired
 * `|`-joined and `:`-joined forms are refused.
 *
 * WHY ROBOLECTRIC: CryptoService needs a real android.util.Base64.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeshPacketVerifierTest {

    private val gson = Gson()
    private val alice = CryptoService.generateIdentity("alice")
    private val mallory = CryptoService.generateIdentity("mallory")

    private fun packet(type: String, payload: Any, signature: String? = null) = NetworkPacket(
        id = "p-1",
        hops = 6,
        senderId = alice.publicKeyB64,
        signature = signature,
        type = type,
        payload = gson.toJsonTree(payload)
    )

    private fun sign(s: String) = CryptoService.sign(s, alice.privateKeyB64)

    // --- The types that carry their signature in the payload ---

    @Test
    fun post_validSignatureAccepted_tamperedRejected() {
        val expected = CryptoService.encodeForSigning("post-1", alice.publicKeyB64, "hello mesh", "1700000000", null, "public", null, null)
        val good = PostPayload(
            id = "post-1",
            authorId = alice.publicKeyB64,
            authorName = "alice",
            authorPublicKey = alice.publicKeyB64,
            originNode = null,
            content = "hello mesh",
            timestamp = 1700000000L,
            privacy = "public",
            signature = sign(expected)
        )
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("POST", good)))

        // Same signature, different content: the payload no longer reconstructs.
        val tampered = good.copy(content = "hello mesh!")
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("POST", tampered)))

        // Right shape, wrong author: signature was not made by the claimed signer.
        val impersonating = good.copy(authorId = mallory.publicKeyB64)
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("POST", impersonating)))
    }

    @Test
    fun post_avatarIsAppendedToTheSignedString() {
        val withAvatar = CryptoService.encodeForSigning("post-2", alice.publicKeyB64, "body", "42", "AVATARB64", "public", null, null)
        val p = PostPayload(
            id = "post-2",
            authorId = alice.publicKeyB64,
            authorName = "alice",
            authorPublicKey = alice.publicKeyB64,
            authorAvatarB64 = "AVATARB64",
            originNode = null,
            content = "body",
            timestamp = 42L,
            privacy = "public",
            signature = sign(withAvatar)
        )
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("POST", p)))
    }

    @Test
    fun editPost_dualMode_supportsEncodeForSigningAndPipe() {
        val sEnc = CryptoService.encodeForSigning("post-1", alice.publicKeyB64, "edited", "1700000000", null, "public", null, null)
        val pEnc = EditPostPayload("post-1", alice.publicKeyB64, null, "edited", 1700000000L, sign(sEnc), privacy = "public")
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("EDIT_POST", pEnc)))

        val sPipe = "post-1|${alice.publicKeyB64}|edited|1700000000"
        val pPipe = EditPostPayload("post-1", alice.publicKeyB64, null, "edited", 1700000000L, sign(sPipe), privacy = "public")
        // Legacy pipe signatures on EDIT_POST are strictly rejected as INVALID
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("EDIT_POST", pPipe)))
    }

    @Test
    fun reaction_canonicalOnly_pipeRefused() {
        val sEnc = CryptoService.encodeForSigning("post-1", "like", alice.publicKeyB64, "1700000000")
        assertEquals(sEnc, SigningPayloads.reaction("post-1", "like", alice.publicKeyB64, 1700000000L))
        val pEnc = ReactionPayload("post-1", "like", alice.publicKeyB64, 1700000000L, sign(sEnc))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("REACTION", pEnc)))

        // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: the retired `|`-joined form.
        val sPipe = "post-1|like|${alice.publicKeyB64}|1700000000"
        val pPipe = ReactionPayload("post-1", "like", alice.publicKeyB64, 1700000000L, sign(sPipe))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("REACTION", pPipe)))
    }

    @Test
    fun deletePost_format() {
        val s = CryptoService.encodeForSigning("post-9", alice.publicKeyB64, "99")
        val p = DeletePostPayload("post-9", alice.publicKeyB64, 99L, sign(s))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("DELETE_POST", p)))
    }

    @Test
    fun comment_canonicalOnly_legacyFormsRefused() {
        fun comment(sig: String, avatar: String? = null) = CommentPayload(
            "post-1",
            CommentData(id = "c-1", authorId = alice.publicKeyB64, authorName = "alice", authorAvatarB64 = avatar, content = "nice", timestamp = 7L, signature = sig)
        )
        // What senders sign (Legacy composeAndBroadcastComment, MVP MeshClient): avatar slot always present.
        val canonical = CryptoService.encodeForSigning("post-1", "c-1", "nice", "7", null)
        assertEquals(canonical, SigningPayloads.comment("post-1", "c-1", "nice", 7L, null))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("COMMENT", comment(sign(canonical)))))

        val withAvatar = SigningPayloads.comment("post-1", "c-1", "nice", 7L, "AV")
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("COMMENT", comment(sign(withAvatar), "AV"))))
        // The avatar is bound: swapping it breaks the signature.
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("COMMENT", comment(sign(withAvatar), "EVIL"))))

        // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: the retired forms.
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("COMMENT", comment(sign("post-1|c-1|nice|7")))))
        assertEquals(
            MeshPacketVerifier.Verdict.INVALID,
            MeshPacketVerifier.verify(packet("COMMENT", comment(sign(CryptoService.encodeForSigning("post-1", "c-1", "nice", "7")))))
        )
    }

    @Test
    fun reaction_and_vote_formats() {
        val r = ReactionPayload(
            postId = "post-1",
            reactionType = "like",
            authorId = alice.publicKeyB64,
            timestamp = 5L,
            signature = sign(CryptoService.encodeForSigning("post-1", "like", alice.publicKeyB64, "5"))
        )
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("REACTION", r)))

        val v = VotePayload(
            postId = "post-1",
            voteType = "upvote",
            authorId = alice.publicKeyB64,
            timestamp = 6L,
            signature = sign(CryptoService.encodeForSigning("post-1", "upvote", alice.publicKeyB64, "6"))
        )
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("VOTE", v)))
    }

    /** Colon-delimited, and empty strings stand in for the null optional fields. */
    @Test
    fun announceDiscoverable_canonicalCoversEveryField_legacyFormsRefused() {
        val ts = 123L
        val s = CryptoService.encodeForSigning(
            "noslop-announce-discoverable-v2", alice.publicKeyB64, "alice", alice.onionAddress, alice.encPublicKeyB64,
            "true", "https://fund.example/alice", null, "my bio", "123"
        )
        assertEquals(s, SigningPayloads.announceDiscoverable(
            alice.publicKeyB64, "alice", alice.onionAddress, alice.encPublicKeyB64, true, "https://fund.example/alice", null, "my bio", ts
        ))
        val p = AnnounceDiscoverablePayload(
            authorId = alice.publicKeyB64, handle = "alice", onionAddress = alice.onionAddress,
            encPublicKey = alice.encPublicKeyB64, isCreator = true, fundMeLink = "https://fund.example/alice",
            bio = "my bio", timestamp = ts, signature = sign(s)
        )
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("ANNOUNCE_DISCOVERABLE", p)))
        // The donation link, bio and avatar are bound: none can be swapped in transit.
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("ANNOUNCE_DISCOVERABLE", p.copy(fundMeLink = "https://evil.example"))))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("ANNOUNCE_DISCOVERABLE", p.copy(bio = "evil"))))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("ANNOUNCE_DISCOVERABLE", p.copy(authorAvatarB64 = "AV"))))

        // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: the retired `:`-joined forms, including the short one that
        // left the link, avatar and bio unsigned.
        val full = "${alice.publicKeyB64}:alice:${alice.onionAddress}:${alice.encPublicKeyB64}:true:https://fund.example/alice::my bio:$ts"
        val simple = "${alice.publicKeyB64}:alice:${alice.onionAddress}:${alice.encPublicKeyB64}:true:$ts"
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("ANNOUNCE_DISCOVERABLE", p.copy(signature = sign(full)))))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("ANNOUNCE_DISCOVERABLE", p.copy(signature = sign(simple)))))
    }

    @Test
    fun identityUpdate_pipeFormRefused() {
        // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: the retired `|`-joined form.
        val s = "${alice.publicKeyB64}|newhandle|11|AV|my bio"
        val p = IdentityUpdatePayload(
            userId = alice.publicKeyB64,
            handle = "newhandle",
            authorAvatarB64 = "AV",
            bio = "my bio",
            timestamp = 11L,
            signature = sign(s)
        )
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("IDENTITY_UPDATE", p)))
    }

    @Test
    fun identityUpdate_acceptsTheEncodeForSigningFormSendersUse() {
        // MeshSocialRepository.broadcastIdentityUpdate: encodeForSigning(userId, handle, ts, avatar, bio),
        // where a blank bio is signed as "" and sent as null (both encode as "0:").
        val s = CryptoService.encodeForSigning(alice.publicKeyB64, "newhandle", "11", null, "")
        val p = IdentityUpdatePayload(userId = alice.publicKeyB64, handle = "newhandle", authorAvatarB64 = null, bio = null, timestamp = 11L, signature = sign(s))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("IDENTITY_UPDATE", p)))

        val withAll = CryptoService.encodeForSigning(alice.publicKeyB64, "newhandle", "12", "AV", "my bio")
        val p2 = IdentityUpdatePayload(userId = alice.publicKeyB64, handle = "newhandle", authorAvatarB64 = "AV", bio = "my bio", timestamp = 12L, signature = sign(withAll))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("IDENTITY_UPDATE", p2)))

        // A changed handle, or the claim to be someone else, does not verify.
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("IDENTITY_UPDATE", p2.copy(handle = "evil"))))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("IDENTITY_UPDATE", p2.copy(userId = mallory.publicKeyB64))))
    }

    @Test
    fun groupInvite_canonicalSignature_verified() {
        val members = listOf(alice.publicKeyB64, mallory.publicKeyB64).sorted()
        val s = canonicalGroupInvitePayload(
            "grp-1", "My Group", alice.publicKeyB64, alice.publicKeyB64, 1700000000L,
            members.joinToString(","), true, true,
            null, null, null, null
        )
        val p = GroupInvitePayload(
            groupId = "grp-1",
            title = "My Group",
            adminPublicKeyB64 = alice.publicKeyB64,
            members = members,
            allowMemberInvites = true,
            allowMemberSelfRemove = true,
            timestamp = 1700000000L,
            signature = sign(s)
        )
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("GROUP_INVITE", p)))
    }

    @Test
    fun post_mismatchedMediaMetadataId_returnsInvalid() {
        val goodSig = sign(CryptoService.encodeForSigning("p-mismatch", alice.publicKeyB64, "content", "1700000000", null, "public", "id-1", null))
        val payload = PostPayload(
            id = "p-mismatch", authorId = alice.publicKeyB64, authorName = "alice", authorPublicKey = alice.publicKeyB64,
            originNode = null, content = "content", timestamp = 1700000000L, privacy = "public", signature = goodSig,
            mediaId = "id-1", mediaMetadata = MediaMetadata(id = "DIFFERENT-id", type = "image", mimeType = "image/jpeg", size = 100, chunkCount = 1)
        )
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("POST", payload)))
    }


    @Test
    fun follow_isNoLongerAPacketType() {
        // NOSLOP_NO_FOLLOW_PROTOCOL_V1: FOLLOW/UNFOLLOW were retired; the verifier has no rule for them.
        val payload = com.google.gson.JsonObject().apply { addProperty("follower_public_key", alice.publicKeyB64) }
        assertEquals(MeshPacketVerifier.Verdict.UNVERIFIABLE, MeshPacketVerifier.verify(packet("FOLLOW", payload)))
    }

    @Test
    fun userExitAndPeerRemoved_canonicalOnly_pipeRefused() {
        val enc = CryptoService.encodeForSigning(alice.publicKeyB64, "1700000000")
        val pipe = "${alice.publicKeyB64}|1700000000"
        val exit = UserExitPayload(alice.publicKeyB64, 1700000000L, sign(enc))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("USER_EXIT", exit)))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("USER_EXIT", exit.copy(signature = sign(pipe)))))
        val removed = PeerRemovedPayload(alice.publicKeyB64, 1700000000L, sign(enc))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("PEER_REMOVED", removed)))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("PEER_REMOVED", removed.copy(signature = sign(pipe)))))
    }

    @Test
    fun groupInvite_sevenFieldLegacyFormRefused() {
        // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: the 7-field admin invite is no longer accepted.
        val members = listOf(alice.publicKeyB64, mallory.publicKeyB64).sorted()
        val enc7Field = CryptoService.encodeForSigning(
            "grp-1", "My Group", alice.publicKeyB64, "1700000000", members.joinToString(","), "true", "true"
        )
        val p = GroupInvitePayload(
            groupId = "grp-1", title = "My Group", adminPublicKeyB64 = alice.publicKeyB64, members = members,
            allowMemberInvites = true, allowMemberSelfRemove = true, timestamp = 1700000000L, signature = sign(enc7Field)
        )
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("GROUP_INVITE", p)))
    }

    @Test
    fun deleteComment_canonicalOnly_pipeRefused() {
        // MeshSocialRepository.deleteComment signs SigningPayloads.deleteComment.
        val encString = CryptoService.encodeForSigning("post-1", "comm-1", alice.publicKeyB64, "1700000000")
        assertEquals(encString, SigningPayloads.deleteComment("post-1", "comm-1", alice.publicKeyB64, 1700000000L))
        val payloadEnc = DeleteCommentPayload("post-1", "comm-1", alice.publicKeyB64, 1700000000L, sign(encString))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("DELETE_COMMENT", payloadEnc)))

        // Tampered author rejected
        val tampered = payloadEnc.copy(authorId = mallory.publicKeyB64)
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("DELETE_COMMENT", tampered)))

        // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: the retired `|`-joined form (what deleteComment signed before).
        val pipeString = "post-1|comm-1|${alice.publicKeyB64}|1700000000"
        val payloadPipe = DeleteCommentPayload("post-1", "comm-1", alice.publicKeyB64, 1700000000L, sign(pipeString))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("DELETE_COMMENT", payloadPipe)))
    }

    @Test
    fun connectionRejected_canonicalOnly_pipeRefused() {
        // Length-prefixed format (MeshSocialRepository.buildConnectionRejectedPacket)
        val encString = CryptoService.encodeForSigning(alice.publicKeyB64, "1700000000")
        val payloadEnc = ConnectionRejectedPayload(alice.publicKeyB64, 1700000000L, sign(encString))
        assertEquals(
            MeshPacketVerifier.Verdict.VALID,
            MeshPacketVerifier.verify(packet("CONNECTION_REJECTED", payloadEnc, signature = sign(encString)))
        )

        // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: the retired `|`-joined form.
        val pipeString = "${alice.publicKeyB64}|1700000000"
        val payloadPipe = ConnectionRejectedPayload(alice.publicKeyB64, 1700000000L, sign(pipeString))
        assertEquals(
            MeshPacketVerifier.Verdict.INVALID,
            MeshPacketVerifier.verify(packet("CONNECTION_REJECTED", payloadPipe, signature = sign(pipeString)))
        )
    }

    @Test
    fun editComment_canonicalOnly_andAnEditedCommentStillVerifiesAsAComment() {
        // MeshSocialRepository.editComment signs the comment's own canonical form.
        val s = SigningPayloads.comment("post-1", "comm-1", "Updated comment", 1700000000L, "AVATAR")
        val edit = EditCommentPayload("post-1", "comm-1", alice.publicKeyB64, "AVATAR", "Updated comment", 1700000000L, sign(s))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("EDIT_COMMENT", edit)))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("EDIT_COMMENT", edit.copy(content = "Changed"))))

        // The edit's signature is stored with the comment and re-served in sync replies as a COMMENT.
        val reServed = CommentPayload(
            "post-1",
            CommentData(id = "comm-1", authorId = alice.publicKeyB64, authorName = "alice", authorAvatarB64 = "AVATAR",
                content = "Updated comment", timestamp = 1700000000L, signature = edit.signature)
        )
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("COMMENT", reServed)))

        // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: the retired `|`-joined forms (what editComment signed before).
        val pipe = EditCommentPayload("post-1", "comm-1", alice.publicKeyB64, null, "Updated comment", 1700000000L, sign("post-1|comm-1|Updated comment|1700000000"))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("EDIT_COMMENT", pipe)))
        val pipeAvatar = edit.copy(signature = sign("post-1|comm-1|Updated comment|1700000000|AVATAR"))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("EDIT_COMMENT", pipeAvatar)))
    }

    /** ANNOUNCE_PEER is v2-signed over author, onion and time; v1 is refused. */
    @Test
    fun announcePeer_v2CoversTheOnion_v1Refused() {
        val ts = 1_700_000_000_000L
        val v2 = CryptoService.encodeForSigning("noslop-announce-v2", alice.publicKeyB64, alice.onionAddress, ts.toString())
        assertEquals(v2, CryptoService.canonicalAnnouncePeerV2(alice.publicKeyB64, alice.onionAddress, ts))
        val good = AnnouncePeerPayload(alice.publicKeyB64, alice.onionAddress, ts, sign(v2))
        assertEquals(MeshPacketVerifier.Verdict.VALID, MeshPacketVerifier.verify(packet("ANNOUNCE_PEER", good)))
        // The onion swapped in transit.
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("ANNOUNCE_PEER", good.copy(onionAddress = mallory.onionAddress))))
        // The v1 form (author and time only).
        val v1 = AnnouncePeerPayload(alice.publicKeyB64, alice.onionAddress, ts, sign(CryptoService.encodeForSigning(alice.publicKeyB64, ts.toString())))
        assertEquals(MeshPacketVerifier.Verdict.INVALID, MeshPacketVerifier.verify(packet("ANNOUNCE_PEER", v1)))
        // The onion address is the one derived from the key.
        assertEquals(true, CryptoService.isOnionOf(alice.publicKeyB64, alice.onionAddress))
        assertEquals(false, CryptoService.isOnionOf(alice.publicKeyB64, mallory.onionAddress))
    }

    // --- The types that sign the envelope rather than the payload ---

    @Test
    fun connectionRequest_signatureLivesOnTheEnvelope() {
        val p = PeerHandshakePayload(
            id = "h-1",
            fromUserId = alice.publicKeyB64,
            fromUsername = "alice",
            fromDisplayName = "alice",
            fromHomeNode = alice.onionAddress,
            fromEncryptionPublicKey = alice.encPublicKeyB64,
            timestamp = 1L,
            requestNonce = "nonce-1",
            targetUserId = mallory.publicKeyB64
        )
        // What MeshSocialRepository.buildConnectionRequestPacket signs.
        val s = CryptoService.canonicalHandshakePayloadV2(
            fromUserId = alice.publicKeyB64, fromUsername = "alice", fromHomeNode = alice.onionAddress,
            fromEncryptionPublicKey = alice.encPublicKeyB64, targetUserId = mallory.publicKeyB64,
            nonce = "nonce-1", timestamp = 1L
        )
        assertEquals(
            MeshPacketVerifier.Verdict.VALID,
            MeshPacketVerifier.verify(packet("CONNECTION_REQUEST", p, signature = sign(s)))
        )
        // Envelope signature stripped in transit: must not pass.
        assertEquals(
            MeshPacketVerifier.Verdict.INVALID,
            MeshPacketVerifier.verify(packet("CONNECTION_REQUEST", p, signature = null))
        )
        // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: the pre-v2 forms (no enc key, target or nonce) are refused.
        val v1 = CryptoService.encodeForSigning(alice.publicKeyB64, "alice", alice.onionAddress, "1", null, null)
        assertEquals(
            MeshPacketVerifier.Verdict.INVALID,
            MeshPacketVerifier.verify(packet("CONNECTION_REQUEST", p, signature = sign(v1)))
        )
        val pipe = "${alice.publicKeyB64}|alice|${alice.onionAddress}|1"
        assertEquals(
            MeshPacketVerifier.Verdict.INVALID,
            MeshPacketVerifier.verify(packet("CONNECTION_REQUEST", p, signature = sign(pipe)))
        )
    }

    // --- Everything the gossip layer must NOT try to judge ---

    @Test
    fun unsignedAndElsewhereAuthenticatedTypesAreUnverifiable() {
        val unverifiable = listOf(
            packet("MESSAGE", EncryptedPayload("m-1", "nonce", "ct")),
            packet("TYPING", TypingPayload(alice.publicKeyB64, true, 1L)),
            packet("MEDIA_REQUEST", MediaRequestPayload("media-1", 0, 1024)),
            packet("SYNC_REQUEST", SyncRequestPayload(0L)),
            packet("GROUP_QUERY", GroupQueryPayload("g-1", alice.publicKeyB64, 1L))
        )
        unverifiable.forEach {
            assertEquals(
                "${it.type} must be left to its handler",
                MeshPacketVerifier.Verdict.UNVERIFIABLE,
                MeshPacketVerifier.verify(it)
            )
        }
    }

    @Test
    fun missingOrMalformedPayloadIsUnverifiableNotInvalid() {
        // A parse failure must never become a mesh-wide drop — the handler
        // rejects junk, this class does not.
        val noPayload = NetworkPacket(id = "x", hops = 6, senderId = alice.publicKeyB64, type = "POST")
        assertEquals(MeshPacketVerifier.Verdict.UNVERIFIABLE, MeshPacketVerifier.verify(noPayload))

        val unknownType = NetworkPacket(id = "y", hops = 6, senderId = alice.publicKeyB64, type = "SOMETHING_NEW")
        assertEquals(MeshPacketVerifier.Verdict.UNVERIFIABLE, MeshPacketVerifier.verify(unknownType))
    }
}
