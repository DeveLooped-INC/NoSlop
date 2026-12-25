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

    /**
     * NOSLOP_MESH_TOPICS_V1 — ANNOUNCE_DISCOVERABLE form 3 (`"form": 3` in the payload): every field of
     * v2 and the creator's topics (category, genres, flair, tags), behind their own domain label. Each
     * list is one field, itself length-prefixed item by item, so no item can run into the next. Every
     * sender from 0.9.0 on signs this form; versions before it refuse it (they verify v2 only) until
     * they update. Receivers accept both: v2 still comes from older senders and from the Home HUB.
     */
    fun announceDiscoverableV3(
        authorId: String,
        handle: String,
        onionAddress: String,
        encPublicKey: String,
        isCreator: Boolean,
        fundMeLink: String?,
        authorAvatarB64: String?,
        bio: String?,
        category: String?,
        genres: List<String>?,
        flair: String?,
        tags: List<String>?,
        timestamp: Long
    ): String = CryptoService.encodeForSigning(
        "noslop-announce-discoverable-v3", authorId, handle, onionAddress, encPublicKey,
        isCreator.toString(), fundMeLink, authorAvatarB64, bio,
        category, genres?.let { CryptoService.encodeForSigning(*it.toTypedArray()) },
        flair, tags?.let { CryptoService.encodeForSigning(*it.toTypedArray()) },
        timestamp.toString()
    )

    /** The form a received ANNOUNCE_DISCOVERABLE says it was signed with: v3 when `form` is 3, else v2. */
    fun announceDiscoverableFor(p: AnnounceDiscoverablePayload): String =
        if (p.form == 3) {
            announceDiscoverableV3(
                p.authorId, p.handle, p.onionAddress, p.encPublicKey, p.isCreator, p.fundMeLink, p.authorAvatarB64, p.bio,
                p.category, p.genres, p.flair, p.tags, p.timestamp
            )
        } else {
            announceDiscoverable(
                p.authorId, p.handle, p.onionAddress, p.encPublicKey, p.isCreator, p.fundMeLink, p.authorAvatarB64, p.bio, p.timestamp
            )
        }

    /**
     * A v3 announce payload for [topics], signed with [sign] (the announcing identity's key). Both
     * senders (NoSlopViewModel.broadcastDiscoverable, MeshSocialRepository.announceCreatorPresence) use
     * it, so they cannot drift apart. Topics go out only from a creator node.
     */
    fun signedAnnounceV3(
        authorId: String,
        handle: String,
        onionAddress: String,
        encPublicKey: String,
        isCreator: Boolean,
        fundMeLink: String?,
        bio: String?,
        topics: com.noslop.app.data.CreatorTopics?,
        timestamp: Long,
        sign: (String) -> String
    ): AnnounceDiscoverablePayload {
        val t = topics?.takeIf { isCreator }?.let { com.noslop.app.data.MeshTopics.clean(it) }?.takeIf { !it.isEmpty }
        val category = t?.category?.takeIf { it.isNotBlank() }
        val genres = t?.genres?.takeIf { it.isNotEmpty() }
        val flair = t?.flair?.takeIf { it.isNotBlank() }
        val tags = t?.tags?.takeIf { it.isNotEmpty() }
        // Omit avatar to save bandwidth on the periodic background heartbeat.
        val signature = sign(
            announceDiscoverableV3(authorId, handle, onionAddress, encPublicKey, isCreator, fundMeLink, null, bio, category, genres, flair, tags, timestamp)
        )
        return AnnounceDiscoverablePayload(
            authorId = authorId,
            handle = handle,
            onionAddress = onionAddress,
            encPublicKey = encPublicKey,
            isCreator = isCreator,
            fundMeLink = fundMeLink,
            authorAvatarB64 = null,
            bio = bio,
            timestamp = timestamp,
            signature = signature,
            form = 3,
            category = category,
            genres = genres,
            flair = flair,
            tags = tags
        )
    }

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
