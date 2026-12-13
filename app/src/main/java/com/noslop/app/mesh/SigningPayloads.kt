package com.noslop.app.mesh

import com.noslop.app.crypto.CryptoService

/**
 * The exact strings that mesh signatures cover, one function per packet type.
 *
 * Senders sign these, and every receiver (MeshPacketVerifier, the per-type handlers, SyncPacketHandler)
 * verifies against the same function, so the sender's and receiver's copies of a format cannot drift
 * apart. All of them are built with [CryptoService.encodeForSigning] (length-prefixed fields), which the
 * MVP app uses for the same types.
 *
 * NOSLOP_CANONICAL_SIGNATURES_ONLY_V1 (pre-audit cleanup, Dec 2026): only these forms are accepted. The
 * older `|`-joined forms and the forms that left the avatar out are no longer signed by any current Legacy
 * or MVP sender and are refused. A peer on an older Legacy version must update before its comments,
 * comment edits/deletes and reactions are accepted again.
 */
object SigningPayloads {

    /**
     * COMMENT, and EDIT_COMMENT. An edit signs the comment's own form (without a media hash), so the
     * signature an edit leaves in the comments table still verifies when that comment is re-served in a
     * sync reply.
     */
    fun comment(
        postId: String,
        commentId: String,
        content: String,
        timestamp: Long,
        authorAvatarB64: String?,
        mediaSha256: String? = null
    ): String =
        if (mediaSha256 != null) {
            CryptoService.encodeForSigning(postId, commentId, content, timestamp.toString(), authorAvatarB64, mediaSha256)
        } else {
            CryptoService.encodeForSigning(postId, commentId, content, timestamp.toString(), authorAvatarB64)
        }

    fun deleteComment(postId: String, commentId: String, authorId: String, timestamp: Long): String =
        CryptoService.encodeForSigning(postId, commentId, authorId, timestamp.toString())

    fun reaction(postId: String, reactionType: String, authorId: String, timestamp: Long): String =
        CryptoService.encodeForSigning(postId, reactionType, authorId, timestamp.toString())

    /**
     * ANNOUNCE_DISCOVERABLE. Every field of the payload is signed, including the donation link, avatar and
     * bio, behind a domain label so the signature can never match any other payload. The `:`-joined forms
     * it replaces were ambiguous when a handle or bio contained `:`, and two of them left the link, avatar
     * and bio unsigned. Senders: NoSlopViewModel.broadcastDiscoverable,
     * MeshSocialRepository.announceCreatorPresence. The MVP does not send this type.
     */
    fun announceDiscoverable(
        authorId: String,
        handle: String,
        onionAddress: String,
        encPublicKey: String,
        isCreator: Boolean,
        fundMeLink: String?,
        authorAvatarB64: String?,
        bio: String?,
        timestamp: Long
    ): String = CryptoService.encodeForSigning(
        "noslop-announce-discoverable-v2", authorId, handle, onionAddress, encPublicKey,
        isCreator.toString(), fundMeLink, authorAvatarB64, bio, timestamp.toString()
    )

    /** Which accepted form a comment signature matched. */
    enum class CommentSignature {
        /** Signed together with the media's SHA-256, so the media is bound: record its digest. */
        WITH_MEDIA_HASH,

        /** A comment without media, or one whose author has edited it since. The media is not bound. */
        WITHOUT_MEDIA_HASH
    }

    /** The form [signature] verifies against for this comment, or null when it verifies against none. */
    fun verifyComment(
        postId: String,
        commentId: String,
        content: String,
        timestamp: Long,
        authorAvatarB64: String?,
        mediaSha256: String?,
        signature: String?,
        authorId: String?
    ): CommentSignature? {
        if (signature.isNullOrBlank() || authorId.isNullOrBlank()) return null
        if (mediaSha256 != null &&
            CryptoService.verify(comment(postId, commentId, content, timestamp, authorAvatarB64, mediaSha256), signature, authorId)
        ) {
            return CommentSignature.WITH_MEDIA_HASH
        }
        if (CryptoService.verify(comment(postId, commentId, content, timestamp, authorAvatarB64), signature, authorId)) {
            return CommentSignature.WITHOUT_MEDIA_HASH
        }
        return null
    }

    /** Null-safe check for the single-form types: Gson can leave a non-null Kotlin field null. */
    fun verifies(payload: String, signature: String?, signerPublicKeyB64: String?): Boolean =
        !signature.isNullOrBlank() && !signerPublicKeyB64.isNullOrBlank() &&
            CryptoService.verify(payload, signature, signerPublicKeyB64)
}
