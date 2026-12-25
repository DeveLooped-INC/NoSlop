package com.noslop.app.mesh

import com.noslop.app.crypto.CryptoService
import com.noslop.app.debug.Logger

/**
 * Stateless Ed25519 verification for mesh packets, callable BEFORE a packet is
 * relayed.
 *
 * --- NOSLOP_VERIFY_BEFORE_FORWARD_V1 ---
 *
 * WHY THIS EXISTS
 * Every signature check in the app used to live inside a per-type handler, and
 * handlers run AFTER GossipService.processIncoming() has already forwarded the
 * packet to every trusted peer. A node therefore relayed forgeries across its
 * whole neighbourhood and only then discovered they were forgeries. This class
 * lets the gossip layer make that decision first.
 *
 * WHAT IT IS NOT
 * It is not a replacement for the handler checks. Those stay, and they remain
 * the authority: several of them apply additional rules this class deliberately
 * cannot (author-matches-stored-post on EDIT_POST, admin-matches-stored-group on
 * GROUP_DELETE, membership on group messages). This is a cheaper gate in front
 * of them, and the redundancy is the point — a reconstruction mistake here
 * costs relay reach for one packet type instead of breaking the app.
 *
 * ONE FORMAT PER TYPE
 * NOSLOP_CANONICAL_SIGNATURES_ONLY_V1 (pre-audit cleanup, Dec 2026): every type
 * below accepts exactly the form current Legacy and MVP senders sign, built with
 * the length-prefixed CryptoService.encodeForSigning (or a canonical* helper on
 * top of it). The older `|`-joined and `:`-joined forms, and the forms that left
 * fields unsigned, are refused. Where a format is shared by sender, handler and
 * this class, it lives in one function (SigningPayloads, canonical* helpers), so
 * the copies cannot drift. MeshPacketVerifierTest restates each format
 * independently, and [enforce] stays as a kill switch.
 */
object MeshPacketVerifier {

    private const val TAG = "SIGVERIFY"

    enum class Verdict {
        /** Signature reconstructs against the claimed signer. */
        VALID,

        /** A signature was expected and present, and it does not verify. Drop. */
        INVALID,

        /**
         * Nothing checkable at this layer: no envelope signature by design
         * (TYPING), authenticated elsewhere (MESSAGE via AEAD,
         * SYNC_* per inner item), or needs stored state to resolve the signer
         * (GROUP_UPDATE, GROUP_SYNC). Also returned for a malformed or absent
         * payload, so that rejecting junk stays the handler's job and this class
         * never turns a parse failure into a mesh-wide drop.
         */
        UNVERIFIABLE
    }

    /**
     * Kill switch. When false, [Verdict.INVALID] is still computed and logged
     * but callers are expected to let the packet through. Flip this if a format
     * drift ever starts eating legitimate traffic; it is a rebuild, not a
     * setting, on purpose — this should be a deliberate act.
     */
    @Volatile
    internal var enforce: Boolean = true

    /** What was signed, and by whom, for the types we can check statelessly. */
    private data class Signed(val payload: String, val signature: String?, val signerPublicKeyB64: String?)

    fun verify(packet: NetworkPacket): Verdict {
        // Check for known structural violations before describe to prevent relay bypass
        if (packet.type == "POST") {
            val p = packet.getPostPayload()
            if (p != null) {
                if (p.mediaMetadata != null && p.mediaId != p.mediaMetadata.id) {
                    Logger.warn(TAG, "POST packet ${packet.id} has mismatched mediaId and mediaMetadata.id — INVALID")
                    return Verdict.INVALID
                }
                if (p.mediaId != null && p.mediaMetadata == null) {
                    Logger.warn(TAG, "POST packet ${packet.id} has mediaId without mediaMetadata — INVALID")
                    return Verdict.INVALID
                }
            }
        } else if (packet.type == "EDIT_POST") {
            val p = packet.getEditPostPayload()
            if (p != null) {
                if (p.mediaMetadata != null && p.mediaId != p.mediaMetadata.id) {
                    Logger.warn(TAG, "EDIT_POST packet ${packet.id} has mismatched mediaId and mediaMetadata.id — INVALID")
                    return Verdict.INVALID
                }
            }
        }

        // Any malformed field from a hostile peer must produce UNVERIFIABLE, not
        // an exception that kills the receive loop. Gson will happily leave a
        // non-null Kotlin field null when the wire key does not match.
        val signed = try {
            describe(packet)
        } catch (e: Exception) {
            Logger.debug(TAG, "Could not build signing payload for ${packet.type}: ${e.message}")
            return Verdict.UNVERIFIABLE
        } ?: return Verdict.UNVERIFIABLE

        val signature = signed.signature
        val signer = signed.signerPublicKeyB64
        if (signature.isNullOrBlank() || signer.isNullOrBlank()) {
            // A type we know should be signed, arriving without a signature, is
            // not "unverifiable" — it is wrong. The handler would reject it too.
            Logger.warn(TAG, "${packet.type} packet ${packet.id} is missing its signature or signer")
            return Verdict.INVALID
        }

        return try {
            if (CryptoService.verify(signed.payload, signature, signer)) Verdict.VALID else Verdict.INVALID
        } catch (e: Exception) {
            Logger.debug(TAG, "Verification threw for ${packet.type}: ${e.message}")
            Verdict.UNVERIFIABLE
        }
    }

    // -----------------------------------------------------------------------
    // Payload reconstruction. Each block mirrors exactly one handler. The
    // handler and line are named so the pair can be kept in step.
    // -----------------------------------------------------------------------

    private fun describe(packet: NetworkPacket): Signed? = when (packet.type) {

        // --- PostPacketHandler ---
        "POST" -> packet.getPostPayload()?.let { p ->
            if (p.mediaMetadata != null && p.mediaId != p.mediaMetadata.id) return@let null
            if (p.mediaId != null && p.mediaMetadata == null) return@let null

            val mediaHash = p.mediaMetadata?.sha256
            val encCanonicalV2 = if (mediaHash != null) {
                com.noslop.app.crypto.CryptoService.encodeForSigning(
                    p.id, p.authorId, p.content, p.timestamp.toString(), p.authorAvatarB64,
                    p.privacy, p.mediaId, p.clearnetUrl, mediaHash
                )
            } else null
            val encCanonical = com.noslop.app.crypto.CryptoService.encodeForSigning(
                p.id, p.authorId, p.content, p.timestamp.toString(), p.authorAvatarB64,
                p.privacy, p.mediaId, p.clearnetUrl
            )
            if (encCanonicalV2 != null && p.signature != null && CryptoService.verify(encCanonicalV2, p.signature, p.authorId)) {
                Signed(encCanonicalV2, p.signature, p.authorId)
            } else {
                Signed(encCanonical, p.signature, p.authorId)
            }
        }

        "EDIT_POST" -> packet.getEditPostPayload()?.let { p ->
            if (p.mediaMetadata != null && p.mediaId != p.mediaMetadata.id) return@let null

            val effectivePrivacy = p.privacy ?: "public"
            val mediaHash = p.mediaMetadata?.sha256
            val encCanonicalV2 = if (mediaHash != null) {
                com.noslop.app.crypto.CryptoService.encodeForSigning(
                    p.postId, p.authorId, p.content, p.timestamp.toString(), p.authorAvatarB64,
                    effectivePrivacy, p.mediaId, p.clearnetUrl, mediaHash
                )
            } else null
            val encCanonical = com.noslop.app.crypto.CryptoService.encodeForSigning(
                p.postId, p.authorId, p.content, p.timestamp.toString(), p.authorAvatarB64,
                effectivePrivacy, p.mediaId, p.clearnetUrl
            )
            if (encCanonicalV2 != null && p.signature != null && CryptoService.verify(encCanonicalV2, p.signature, p.authorId)) {
                Signed(encCanonicalV2, p.signature, p.authorId)
            } else {
                Signed(encCanonical, p.signature, p.authorId)
            }
        }

        "DELETE_POST" -> packet.getDeletePostPayload()?.let { p ->
            Signed(com.noslop.app.crypto.CryptoService.encodeForSigning(p.postId, p.authorId, p.timestamp.toString()), p.signature, p.authorId)
        }

        // --- CommentPacketHandler. NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: formats live in SigningPayloads. ---
        "COMMENT" -> packet.getCommentPayload()?.let { p ->
            val c = p.comment
            val mediaHash = c.mediaMetadata?.sha256
            val matched = SigningPayloads.verifyComment(
                p.postId, c.id, c.content, c.timestamp, c.authorAvatarB64, mediaHash, c.signature, c.authorId
            )
            val payload = if (matched == SigningPayloads.CommentSignature.WITH_MEDIA_HASH) {
                SigningPayloads.comment(p.postId, c.id, c.content, c.timestamp, c.authorAvatarB64, mediaHash)
            } else {
                SigningPayloads.comment(p.postId, c.id, c.content, c.timestamp, c.authorAvatarB64)
            }
            Signed(payload, c.signature, c.authorId)
        }

        "EDIT_COMMENT" -> packet.getEditCommentPayload()?.let { p ->
            Signed(SigningPayloads.comment(p.postId, p.commentId, p.content, p.timestamp, p.authorAvatarB64), p.signature, p.authorId)
        }

        "DELETE_COMMENT" -> packet.getDeleteCommentPayload()?.let { p ->
            Signed(SigningPayloads.deleteComment(p.postId, p.commentId, p.authorId, p.timestamp), p.signature, p.authorId)
        }

        // --- ReactionPacketHandler ---
        "REACTION" -> packet.getReactionPayload()?.let { p ->
            Signed(SigningPayloads.reaction(p.postId, p.reactionType, p.authorId, p.timestamp), p.signature, p.authorId)
        }

        "VOTE" -> packet.getVotePayload()?.let { p ->
            Signed(com.noslop.app.crypto.CryptoService.encodeForSigning(p.postId, p.voteType, p.authorId, p.timestamp.toString()), p.signature, p.authorId)
        }

        "COMMENT_VOTE" -> packet.getCommentVotePayload()?.let { p ->
            Signed(com.noslop.app.crypto.CryptoService.encodeForSigning(p.commentId, p.voteType, p.authorId, p.timestamp.toString()), p.signature, p.authorId)
        }

        "CHAT_REACTION" -> packet.getChatReactionPayload()?.let { p ->
            Signed(com.noslop.app.crypto.CryptoService.encodeForSigning(p.messageId, p.reactionType, p.authorId, p.timestamp.toString()), p.signature, p.authorId)
        }

        "COMMENT_REACTION" -> packet.getCommentReactionPayload()?.let { p ->
            Signed(com.noslop.app.crypto.CryptoService.encodeForSigning(p.commentId, p.reactionType, p.authorId, p.timestamp.toString()), p.signature, p.authorId)
        }

        // --- HandshakePacketHandler. These sign the ENVELOPE or payload. ---
        "CONNECTION_REQUEST", "USER_HANDSHAKE" -> {
            val p = if (packet.type == "CONNECTION_REQUEST") {
                packet.getConnectionRequestPayload()
            } else {
                packet.getUserHandshakePayload()
            }
            p?.let {
                val sig = packet.signature ?: it.signature
                val signer = it.fromUserId
                val nonce = it.requestNonce ?: it.inReplyToNonce ?: ""
                val targetUser = it.targetUserId ?: packet.targetUserId ?: ""
                val encPub = it.fromEncryptionPublicKey ?: ""

                val v2Payload = com.noslop.app.crypto.CryptoService.canonicalHandshakePayloadV2(
                    fromUserId = it.fromUserId,
                    fromUsername = it.fromUsername,
                    fromHomeNode = it.fromHomeNode,
                    fromEncryptionPublicKey = encPub,
                    targetUserId = targetUser,
                    nonce = nonce,
                    timestamp = it.timestamp,
                    authorAvatarB64 = it.authorAvatarB64,
                    bio = it.bio,
                    intro = it.intro
                )

                // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: v2 only, as HandshakePacketHandler accepts.
                Signed(v2Payload, sig, signer)
            }
        }

        "CONNECTION_REJECTED" -> packet.getConnectionRejectedPayload()?.let { p ->
            Signed(com.noslop.app.crypto.CryptoService.encodeForSigning(p.fromUserId, p.timestamp.toString()), packet.signature ?: p.signature, p.fromUserId)
        }

        // v2 only; the signature covers the onion address (see HandshakePacketHandler).
        "ANNOUNCE_PEER" -> packet.getAnnouncePeerPayload()?.let { p ->
            Signed(com.noslop.app.crypto.CryptoService.canonicalAnnouncePeerV2(p.authorId, p.onionAddress, p.timestamp), p.signature, p.authorId)
        }

        // Form v2 or v3 (NOSLOP_MESH_TOPICS_V1), as the payload says.
        "ANNOUNCE_DISCOVERABLE" -> packet.getAnnounceDiscoverablePayload()?.let { p ->
            Signed(SigningPayloads.announceDiscoverableFor(p), p.signature, p.authorId)
        }

        // Senders (MeshSocialRepository.broadcastIdentityUpdate / broadcastCreatorIdentityUpdate) sign the
        // encodeForSigning form, the only one accepted here and in HandshakePacketHandler.handleIdentityUpdate.
        "IDENTITY_UPDATE" -> packet.getIdentityUpdatePayload()?.let { p ->
            Signed(
                com.noslop.app.crypto.CryptoService.encodeForSigning(p.userId, p.handle, p.timestamp.toString(), p.authorAvatarB64, p.bio),
                p.signature, p.userId
            )
        }

        "USER_EXIT" -> packet.getUserExitPayload()?.let { p ->
            Signed(com.noslop.app.crypto.CryptoService.encodeForSigning(p.userId, p.timestamp.toString()), p.signature, p.userId)
        }

        "PEER_REMOVED" -> packet.getPeerRemovedPayload()?.let { p ->
            Signed(com.noslop.app.crypto.CryptoService.encodeForSigning(p.userId, p.timestamp.toString()), p.signature, p.userId)
        }

        "PEER_REMOVED_ACK" -> packet.getPeerRemovedAckPayload()?.let { p ->
            Signed(PeerRemovedAckPayload.signed(p.userId, p.removerId, p.timestamp), p.signature, p.userId)
        }

        "GROUP_INVITE" -> packet.getGroupInvitePayload()?.let { p ->
            val candidates = (listOf(p.adminPublicKeyB64) + p.members).distinct()
            val sortedMembers = p.members.sorted().joinToString(",")
            val sortedDetails = canonicalMemberDetailsString(p.memberDetails)
            val sortedHandles = canonicalMemberHandlesString(p.memberHandles)

            for (candidate in candidates) {
                if (candidate.isBlank()) continue
                val encCanonical = canonicalGroupInvitePayload(
                    p.groupId, p.title, p.adminPublicKeyB64, candidate, p.timestamp,
                    sortedMembers, p.allowMemberInvites, p.allowMemberSelfRemove,
                    p.description, p.avatarB64, p.adminOnion, p.adminEncPublicKey,
                    sortedDetails, sortedHandles
                )
                if (CryptoService.verify(encCanonical, p.signature, candidate)) {
                    return@let Signed(encCanonical, p.signature, candidate)
                }
            }
            val fallbackCanonical = canonicalGroupInvitePayload(
                p.groupId, p.title, p.adminPublicKeyB64, p.adminPublicKeyB64, p.timestamp,
                sortedMembers, p.allowMemberInvites, p.allowMemberSelfRemove,
                p.description, p.avatarB64, p.adminOnion, p.adminEncPublicKey,
                sortedDetails, sortedHandles
            )
            Signed(fallbackCanonical, p.signature, p.adminPublicKeyB64)
        }

        // The handler additionally requires the admin key to match the STORED
        // group. That check needs the database and stays where it is; this one
        // is a strict subset, so it can never reject something the handler would
        // have accepted.
        "GROUP_DELETE" -> packet.getGroupDeletePayload()?.let { p ->
            Signed(com.noslop.app.crypto.CryptoService.encodeForSigning(p.groupId, "delete", p.adminPublicKeyB64, p.timestamp.toString()), p.signature, p.adminPublicKeyB64)
        }

        "DELETE_MESSAGE" -> packet.getDeleteMessagePayload()?.let { p ->
            Signed(com.noslop.app.crypto.CryptoService.encodeForSigning(p.messageId, p.authorId, p.timestamp.toString()), packet.signature, p.authorId)
        }


        // Everything else: MESSAGE (AEAD-authenticated at decrypt time), MEDIA_*,
        // SYNC_REQUEST / SYNC_RESPONSE / INVENTORY_SYNC_REQUEST (inner items
        // verified individually by SyncPacketHandler), GROUP_UPDATE and
        // GROUP_SYNC (signer resolved against stored group state), GROUP_QUERY
        // (no inner signature), TYPING (no inner signature by design).
        // Every packet has already passed the envelope signature check
        // (EnvelopeAuth, in MeshTransport) by the time it gets here.
        else -> null
    }
}
