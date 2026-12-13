package com.noslop.app.mesh

import com.noslop.app.data.MeshComment
import com.noslop.app.data.MeshPost
import com.noslop.app.data.MeshReaction
import com.noslop.app.data.NoSlopRepository

/**
 * NOSLOP_HUB_CREATOR_HOSTING_V1 — how a stored post, comment or reaction goes out in a SYNC_RESPONSE.
 *
 * Moved verbatim out of [SyncPacketHandler] so the content the phone uploads to its Home HUB
 * (NoSlopRepository.syncCreatorContentToHub) is exactly what the phone itself would serve: the Hub
 * passes these on to the creator's followers unchanged, and they verify the creator's signatures.
 */
/**
 * NOSLOP_ONE_INVENTORY_HASH_V1 — the hash of a post in an INVENTORY_SYNC_REQUEST: SHA3-256 over
 * "id|author|content|timestamp" in UTF-8, as lowercase hex. The requester (MeshSocialRepository) and the
 * answerer (SyncPacketHandler) must compute exactly the same value, or every post is resent on every sync;
 * both now call this one function. It travels the mesh: changing it is a protocol change.
 */
internal fun inventoryHash(post: MeshPost): String {
    val input = "${post.id}|${post.authorPublicKeyB64}|${post.content}|${post.timestamp}".toByteArray(Charsets.UTF_8)
    val digest = org.bouncycastle.crypto.digests.SHA3Digest(256)
    val out = ByteArray(digest.digestSize)
    digest.update(input, 0, input.size)
    digest.doFinal(out, 0)
    return out.joinToString("") { "%02x".format(it) }
}

internal suspend fun MeshComment.toSyncCommentData(repo: NoSlopRepository): CommentSyncData = CommentSyncData(
    id = id,
    postId = postId,
    authorId = authorPublicKeyB64,
    authorName = authorHandle,
    authorAvatarB64 = authorAvatarB64,
    content = content,
    timestamp = timestamp,
    signature = signature,
    parentCommentId = parentCommentId,
    mediaId = mediaId,
    mediaType = mediaType,
    // Carry the media descriptor and its signed digest so a comment with a GIF/image verifies
    // (v2 signature) and its media can be fetched after a sync.
    mediaMetadata = mediaId?.let { mid ->
        MediaMetadata(
            id = mid,
            type = mediaType ?: "image",
            mimeType = "application/octet-stream",
            size = 0,
            chunkCount = 0,
            ownerId = authorPublicKeyB64,
            sha256 = repo.mediaDigestFor(mid)
        )
    }
)

internal fun MeshReaction.toSyncReactionData(): ReactionSyncData = ReactionSyncData(
    id = id,
    postId = postId,
    authorId = authorPublicKeyB64,
    reactionType = reactionType,
    timestamp = timestamp,
    signature = signature
)

internal suspend fun MeshPost.toSyncPostPayload(repo: NoSlopRepository): PostPayload {
    val rawMediaId = mediaUrl?.substringAfterLast("/")
    return PostPayload(
        id = id,
        authorId = authorPublicKeyB64,
        authorName = authorHandle,
        authorPublicKey = authorPublicKeyB64,
        authorAvatarB64 = authorAvatarB64,
        originNode = null,
        content = content,
        timestamp = timestamp,
        privacy = privacy,
        signature = signature,
        mediaId = rawMediaId,
        mediaMetadata = if (rawMediaId != null) MediaMetadata(
            id = rawMediaId,
            type = mediaType ?: "image",
            mimeType = "application/octet-stream",
            size = mediaSize,
            chunkCount = 0,
            thumbnailB64 = thumbnailB64,
            // The signed media digest; without it a v2 signature cannot be checked.
            sha256 = repo.mediaDigestFor(rawMediaId)
        ) else null,
        clearnetUrl = clearnetUrl,
        clearnetTitle = clearnetTitle,
        clearnetThumbnailUrl = clearnetThumbnailUrl,
        clearnetMediaType = clearnetMediaType
    )
}
