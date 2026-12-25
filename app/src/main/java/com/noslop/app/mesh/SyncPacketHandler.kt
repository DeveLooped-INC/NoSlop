package com.noslop.app.mesh

import com.noslop.app.data.*
import android.util.Base64
import com.noslop.app.crypto.CryptoService
import com.noslop.app.debug.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.*

/**
 * Handles incoming SYNC mesh packets (handleSyncRequest, handleInventorySyncRequest, handleSyncResponse).
 *
 * Extracted from the monolithic MeshPacketHandler (Phase 0, Stage 0.3) into one handler per packet
 * domain behind a dispatcher. Constructed with (repo, db) like the original; method bodies are a
 * verbatim move (ADR-004). The dispatcher routes by packet type; this class owns the per-type logic.
 */
class SyncPacketHandler(
    private val repo: NoSlopRepository,
    private val db: NoSlopDatabase
) {
    private val TAG = "MESH_HANDLER"

    /** NOSLOP_ONE_SYNC_REPLY_PER_PEER_V1: see [handleInventorySyncRequest]. */
    private val inventoryReplies = PerPeerReplyGate<Pair<NetworkPacket, CryptoService.IdentityKeys>>()
    private val postDao = db.postDao()
    private val peerDao = db.peerDao()
    private val commentDao = db.commentDao()
    private val reactionDao = db.reactionDao()
    private val engagementOrdering = EngagementOrdering(db.appSettingDao())

    /** Background re-sends of sync replies that were not delivered. */
    private val retryScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob() + com.noslop.app.util.AppScopes.exceptionHandler
    )

    /**
     * Sends one SYNC_RESPONSE. If it is not delivered (no bulk slot, the peer not reachable
     * yet) it is sent again in the background after [SYNC_RETRY_DELAYS_MS] instead of being lost; the
     * requester only asks again on its next full sync. Each re-send gets a fresh packet id, so the
     * receiver's duplicate filter never drops it; storing the same items twice is harmless.
     */
    private suspend fun sendSyncResponse(onion: String, packet: NetworkPacket, what: String) {
        if (repo.meshTransport.sendPacket(onion, com.noslop.app.util.Constants.MESH_PORT, packet)) return
        Logger.warn(TAG, "SYNC_RESPONSE ($what) to ${onion.take(12)} was not delivered; retrying in the background")
        retryScope.launch {
            for ((attempt, waitMs) in SYNC_RETRY_DELAYS_MS.withIndex()) {
                delay(waitMs)
                val again = packet.copy(id = UUID.randomUUID().toString())
                if (repo.meshTransport.sendPacket(onion, com.noslop.app.util.Constants.MESH_PORT, again)) {
                    Logger.info(TAG, "SYNC_RESPONSE ($what) to ${onion.take(12)} delivered on retry ${attempt + 1}")
                    return@launch
                }
            }
            Logger.warn(TAG, "SYNC_RESPONSE ($what) to ${onion.take(12)} not delivered after ${SYNC_RETRY_DELAYS_MS.size} retries; the peer's next sync will ask again")
        }
    }

    // NOSLOP_HUB_CREATOR_HOSTING_V1: the mappings live in SyncPayloads.kt, shared with the Hub upload.
    private suspend fun MeshComment.toCommentSyncData(): CommentSyncData = this.toSyncCommentData(repo)

    /** What a sync reply carries, for the logs. */
    private fun SyncResponsePayload.describe(): String =
        "${posts.size} posts, ${comments?.size ?: 0} comments, ${reactions?.size ?: 0} reactions"

    private fun MeshReaction.toReactionSyncData(): ReactionSyncData = this.toSyncReactionData()

    private suspend fun MeshPost.toPostPayload(): PostPayload = this.toSyncPostPayload(repo)

    companion object {
        /** Waits before re-sending an undelivered sync reply. */
        internal val SYNC_RETRY_DELAYS_MS = listOf(30_000L, 90_000L)

        fun canSharePost(
            post: MeshPost,
            isTrustedDirectPeer: Boolean,
            myPub: String,
            peerPub: String
        ): Boolean {
            if (post.privacy == "friends") {
                return isTrustedDirectPeer && (post.authorPublicKeyB64 == myPub || post.authorPublicKeyB64 == peerPub)
            }
            return true
        }
    }

    suspend fun handleSyncRequest(packet: NetworkPacket, localKeys: CryptoService.IdentityKeys): Boolean {
        val syncPay = packet.getSyncRequestPayload() ?: return false
        val requestingPeer = peerDao.getPeerByPublicKey(packet.senderId)
        val contactIdentity = db.appSettingDao().getSetting("contact_identity_${packet.senderId}")
        // One friend rule everywhere (Peer.isFriend), plus the bound contact identity.
        val isTrustedDirectPeer = requestingPeer?.isFriend == true && contactIdentity != "burnable"
        val myPub = localKeys.publicKeyB64
        // Answer as the identity the requester knows; a creator contact gets nothing our personal
        // identity wrote (posts, comments on them, comments and reactions by it).
        val me = if (requestingPeer != null) repo.identityRouter.forPeer(packet.senderId, requestingPeer) else null
        val hiddenAuthor = if (me?.isCreator == true) myPub else null

        val recentPosts = postDao.getPostsSince(syncPay.since).filter { post ->
            !post.isOrphaned && post.authorPublicKeyB64 != hiddenAuthor && canSharePost(post, isTrustedDirectPeer, myPub, packet.senderId)
        }
        val postCache = mutableMapOf<String, MeshPost?>()
        recentPosts.forEach { postCache[it.id] = it }

        val postPayloads = recentPosts.map { it.toPostPayload() }

        // Also include comments and reactions for full sync (strictly exclude friends-only for non-direct peers)
        val recentComments = commentDao.getCommentsSince(syncPay.since).filter { comment ->
            val post = if (postCache.containsKey(comment.postId)) postCache[comment.postId] else {
                val p = postDao.getPostById(comment.postId)
                postCache[comment.postId] = p
                p
            }
            post != null && !post.isOrphaned && comment.authorPublicKeyB64 != hiddenAuthor && post.authorPublicKeyB64 != hiddenAuthor &&
                canSharePost(post, isTrustedDirectPeer, myPub, packet.senderId)
        }
        val commentSyncList = recentComments.map { it.toCommentSyncData() }

        val recentReactions = reactionDao.getReactionsSince(syncPay.since).filter { reaction ->
            val post = if (postCache.containsKey(reaction.postId)) postCache[reaction.postId] else {
                val p = postDao.getPostById(reaction.postId)
                postCache[reaction.postId] = p
                p
            }
            post != null && !post.isOrphaned && reaction.authorPublicKeyB64 != hiddenAuthor && post.authorPublicKeyB64 != hiddenAuthor &&
                canSharePost(post, isTrustedDirectPeer, myPub, packet.senderId)
        }
        val reactionSyncList = recentReactions.map { it.toReactionSyncData() }
        if (requestingPeer != null && me != null) {
            val maxBatchSize = 25
            // The identity the requester knows. In creator mode this used to be the creator key for
            // everyone, so friends saw the creator key answer for the personal one (and dropped the
            // friends-only posts in the answer, since the creator key isn't their friend).
            val effectiveSenderId = me.publicKeyB64
            
            // Send posts in batches
            for (postBatch in postPayloads.chunked(maxBatchSize)) {
                val syncResp = SyncResponsePayload(posts = postBatch, comments = emptyList(), reactions = emptyList())
                val respPacket = NetworkPacket(
                    id = UUID.randomUUID().toString(),
                    hops = 3,
                    senderId = effectiveSenderId,
                    targetUserId = packet.senderId,
                    type = "SYNC_RESPONSE",
                    payload = com.noslop.app.util.Json.gson.toJsonTree(syncResp)
                )
                sendSyncResponse(requestingPeer.onionAddress, respPacket, syncResp.describe())
                delay(500)
            }
            
            // Send comments in batches using effectiveSenderId to prevent identity leak to creator followers
            for (commentBatch in commentSyncList.chunked(maxBatchSize)) {
                val syncResp = SyncResponsePayload(posts = emptyList(), comments = commentBatch, reactions = emptyList())
                val respPacket = NetworkPacket(
                    id = UUID.randomUUID().toString(),
                    hops = 3,
                    senderId = effectiveSenderId,
                    targetUserId = packet.senderId,
                    type = "SYNC_RESPONSE",
                    payload = com.noslop.app.util.Json.gson.toJsonTree(syncResp)
                )
                sendSyncResponse(requestingPeer.onionAddress, respPacket, syncResp.describe())
                delay(500)
            }
            
            // Send reactions in batches using effectiveSenderId
            for (reactionBatch in reactionSyncList.chunked(maxBatchSize)) {
                val syncResp = SyncResponsePayload(posts = emptyList(), comments = emptyList(), reactions = reactionBatch)
                val respPacket = NetworkPacket(
                    id = UUID.randomUUID().toString(),
                    hops = 3,
                    senderId = effectiveSenderId,
                    targetUserId = packet.senderId,
                    type = "SYNC_RESPONSE",
                    payload = com.noslop.app.util.Json.gson.toJsonTree(syncResp)
                )
                sendSyncResponse(requestingPeer.onionAddress, respPacket, syncResp.describe())
                delay(500)
            }
        }
        Logger.info(TAG, "SYNC_REQUEST handled — sent ${recentPosts.size} posts, ${commentSyncList.size} comments, ${reactionSyncList.size} reactions to ${packet.senderId.take(12)}")
        return true
    }

    /**
     * NOSLOP_ONE_SYNC_REPLY_PER_PEER_V1: a reply to an inventory request can take minutes (hundreds of posts
     * in batches of 25 over Tor), and a peer, typically a new connection, asks again whenever its user opens
     * comments or refreshes. Each request used to start another full reply, so the bulk circuits stayed busy
     * and live comments were dropped. Now one reply per peer runs at a time. A request that arrives meanwhile
     * replaces any request already waiting, and is answered when the running reply ends, diffed against that
     * newer inventory.
     */
    suspend fun handleInventorySyncRequest(packet: NetworkPacket, localKeys: CryptoService.IdentityKeys): Boolean {
        if (packet.getInventorySyncRequestPayload() == null) return false
        val peerPub = packet.senderId
        if (!inventoryReplies.start(peerPub, packet to localKeys)) {
            Logger.info(TAG, "INVENTORY_SYNC_REQUEST from …${peerPub.takeLast(8)}: still answering its last request; this one is answered next")
            return true
        }
        var finished = false
        try {
            var next: Pair<NetworkPacket, CryptoService.IdentityKeys>? = packet to localKeys
            while (next != null) {
                answerInventorySyncRequest(next.first, next.second)
                next = inventoryReplies.nextOrFinish(peerPub)
            }
            finished = true
        } finally {
            if (!finished) inventoryReplies.abandon(peerPub)
        }
        // NOSLOP_IDENTITY_RESEND_V1: a contact asks for an inventory sync when we reappear after it had
        // marked us offline, so a name change we sent meanwhile may have missed it.
        db.peerDao().getPeerByPublicKey(peerPub)?.let { if (it.isTrusted) repo.sendIdentityUpdateTo(it) }
        return true
    }

    private suspend fun answerInventorySyncRequest(packet: NetworkPacket, localKeys: CryptoService.IdentityKeys): Boolean {
        val syncPay = packet.getInventorySyncRequestPayload() ?: return false
        val peerInventory = syncPay.inventory.associate { it.id to it.hash }
        
        val requestingPeer = peerDao.getPeerByPublicKey(packet.senderId)
        val contactIdentity = db.appSettingDao().getSetting("contact_identity_${packet.senderId}")
        // One friend rule everywhere (Peer.isFriend), plus the bound contact identity.
        val isTrustedDirectPeer = requestingPeer?.isFriend == true && contactIdentity != "burnable"

        val syncCutoff = System.currentTimeMillis() - 365L * 24 * 60 * 60 * 1000L
        val myPub = localKeys.publicKeyB64
        val myBurnablePub = repo.getBurnableIdentity()?.publicKeyB64
        // As in handleSyncRequest — the identity the requester knows, nothing personal to a creator contact.
        val me = if (requestingPeer != null) repo.identityRouter.forPeer(packet.senderId, requestingPeer) else null
        val hiddenAuthor = if (me?.isCreator == true) myPub else null
        val recentPostRows = postDao.getPostsSince(syncCutoff).filter { !it.isOrphaned }
        val candidatePosts = recentPostRows.filter { post ->
            post.authorPublicKeyB64 != hiddenAuthor && canSharePost(post, isTrustedDirectPeer, myPub, packet.senderId)
        }.toMutableList()
        // For the log — posts this peer may not have (our personal posts to a creator
        // contact, friends-only posts to anyone who isn't a friend).
        val withheldPosts = recentPostRows.size - candidatePosts.size
        // Always include own authored broadcasts regardless of age
        val olderOwnPosts = postDao.getPostsSince(0L).filter { post ->
            !post.isOrphaned && post.timestamp <= syncCutoff && post.authorPublicKeyB64 != hiddenAuthor &&
            (post.authorPublicKeyB64 == myPub || (myBurnablePub != null && post.authorPublicKeyB64 == myBurnablePub)) &&
            (post.privacy != "friends" || isTrustedDirectPeer)
        }
        candidatePosts.addAll(olderOwnPosts)
        val postCache = mutableMapOf<String, MeshPost?>()
        candidatePosts.forEach { postCache[it.id] = it }
        
        val missingOrUpdatedPosts = candidatePosts.filter { post ->
            peerInventory[post.id] != inventoryHash(post)
        }

        val postPayloads = missingOrUpdatedPosts.map { it.toPostPayload() }

        val recentComments = commentDao.getCommentsSince(syncCutoff).filter { comment ->
            val post = if (postCache.containsKey(comment.postId)) postCache[comment.postId] else {
                val p = postDao.getPostById(comment.postId)
                postCache[comment.postId] = p
                p
            }
            post != null && !post.isOrphaned && comment.authorPublicKeyB64 != hiddenAuthor && post.authorPublicKeyB64 != hiddenAuthor &&
                canSharePost(post, isTrustedDirectPeer, myPub, packet.senderId)
        }
        val commentSyncList = recentComments.map { it.toCommentSyncData() }

        val recentReactions = reactionDao.getReactionsSince(syncCutoff).filter { reaction ->
            val post = if (postCache.containsKey(reaction.postId)) postCache[reaction.postId] else {
                val p = postDao.getPostById(reaction.postId)
                postCache[reaction.postId] = p
                p
            }
            post != null && !post.isOrphaned && reaction.authorPublicKeyB64 != hiddenAuthor && post.authorPublicKeyB64 != hiddenAuthor &&
                canSharePost(post, isTrustedDirectPeer, myPub, packet.senderId)
        }
        val reactionSyncList = recentReactions.map { it.toReactionSyncData() }
        if (requestingPeer != null && me != null) {
            val maxBatchSize = 25
            val effectiveSenderId = me.publicKeyB64

            // Send posts in batches
            for (postBatch in postPayloads.chunked(maxBatchSize)) {
                val syncResp = SyncResponsePayload(posts = postBatch, comments = emptyList(), reactions = emptyList())
                val respPacket = NetworkPacket(
                    id = UUID.randomUUID().toString(),
                    hops = 3,
                    senderId = effectiveSenderId,
                    targetUserId = packet.senderId,
                    type = "SYNC_RESPONSE",
                    payload = com.noslop.app.util.Json.gson.toJsonTree(syncResp)
                )
                sendSyncResponse(requestingPeer.onionAddress, respPacket, syncResp.describe())
                delay(500)
            }

            // Send comments in batches using effectiveSenderId
            for (commentBatch in commentSyncList.chunked(maxBatchSize)) {
                val syncResp = SyncResponsePayload(posts = emptyList(), comments = commentBatch, reactions = emptyList())
                val respPacket = NetworkPacket(
                    id = UUID.randomUUID().toString(),
                    hops = 3,
                    senderId = effectiveSenderId,
                    targetUserId = packet.senderId,
                    type = "SYNC_RESPONSE",
                    payload = com.noslop.app.util.Json.gson.toJsonTree(syncResp)
                )
                sendSyncResponse(requestingPeer.onionAddress, respPacket, syncResp.describe())
                delay(500)
            }

            // Send reactions in batches using effectiveSenderId
            for (reactionBatch in reactionSyncList.chunked(maxBatchSize)) {
                val syncResp = SyncResponsePayload(posts = emptyList(), comments = emptyList(), reactions = reactionBatch)
                val respPacket = NetworkPacket(
                    id = UUID.randomUUID().toString(),
                    hops = 3,
                    senderId = effectiveSenderId,
                    targetUserId = packet.senderId,
                    type = "SYNC_RESPONSE",
                    payload = com.noslop.app.util.Json.gson.toJsonTree(syncResp)
                )
                sendSyncResponse(requestingPeer.onionAddress, respPacket, syncResp.describe())
                delay(500)
            }
        }
        Logger.info(TAG, "INVENTORY_SYNC_REQUEST handled — sent ${missingOrUpdatedPosts.size} missing posts (of ${candidatePosts.size} shareable, $withheldPosts withheld), ${commentSyncList.size} comments, ${reactionSyncList.size} reactions to ${packet.senderId.take(12)}")
        return true
    }

    suspend fun handleSyncResponse(packet: NetworkPacket): Boolean {
        val syncPay = packet.getSyncResponsePayload() ?: return false
        val senderPeer = peerDao.getPeerByPublicKey(packet.senderId)
        val senderContactIdentity = db.appSettingDao().getSetting("contact_identity_${packet.senderId}")
        val isSenderTrustedDirect = senderPeer?.isFriend == true && senderContactIdentity != "burnable"

        val filterSettings = try { repo.getMeshFilterSettings() ?: MeshFilterSettings() } catch (e: Exception) { MeshFilterSettings() }
        var stored = 0
        // Why posts were not stored, for the summary log line.
        var filtered = 0
        var rejected = 0
        var notInserted = 0
        // Our own keys, for the mesh preferences below (our own posts always come back in).
        val ownAuthorKeys: Set<String> = if (filterSettings.preferences.isEmpty) emptySet() else
            setOfNotNull(repo.getLocalIdentity()?.publicKeyB64, repo.getBurnableIdentity()?.publicKeyB64)
        for (postPay in syncPay.posts) {
            val isAuthor = postPay.authorId == packet.senderId
            if (postPay.privacy == "friends" && !isSenderTrustedDirect && !isAuthor) {
                Logger.warn(TAG, "Sync: Dropped incoming friends-only post ${postPay.id} from non-direct peer ${packet.senderId}")
                rejected++
                continue
            }
            if (postPay.clearnetUrl != null && !filterSettings.allowIncomingClearnetShares) {
                Logger.info(TAG, "Sync: Mesh Filter dropped incoming clearnet share post ${postPay.id}")
                filtered++
                continue
            }
            if (postPay.mediaMetadata != null) {
                if (postPay.mediaMetadata.type == "image" && !filterSettings.allowIncomingImagePosts) {
                    Logger.info(TAG, "Sync: Mesh Filter dropped incoming image post ${postPay.id}")
                    filtered++
                    continue
                }
                if (postPay.mediaMetadata.type == "video" && !filterSettings.allowIncomingVideoPosts) {
                    Logger.info(TAG, "Sync: Mesh Filter dropped incoming video post ${postPay.id}")
                    filtered++
                    continue
                }
            } else if (postPay.clearnetUrl == null) {
                if (!filterSettings.allowIncomingTextPosts) {
                    Logger.info(TAG, "Sync: Mesh Filter dropped incoming text post ${postPay.id}")
                    filtered++
                    continue
                }
            }
            // NOSLOP_MESH_TOPICS_V1: the mesh preferences, as at the firewall (GossipService).
            if (!filterSettings.preferences.isEmpty) {
                val author = peerDao.getPeerByPublicKey(postPay.authorId)
                if (!MeshTopics.keepsPost(
                        filterSettings.preferences, postPay.privacy, postPay.authorId in ownAuthorKeys || MeshTopics.isContact(author),
                        MeshTopics.fromJson(author?.creatorTopics), postPay.content
                    )) {
                    Logger.info(TAG, "Sync: Mesh Preferences dropped incoming post ${postPay.id}")
                    filtered++
                    continue
                }
            }

            val payloadCanonical = com.noslop.app.crypto.CryptoService.encodeForSigning(
                postPay.id, postPay.authorId, postPay.content, postPay.timestamp.toString(), postPay.authorAvatarB64,
                postPay.privacy, postPay.mediaId, postPay.clearnetUrl
            )
            val sig = postPay.signature ?: ""

            if (postPay.mediaMetadata != null && postPay.mediaId != postPay.mediaMetadata.id) {
                Logger.warn(TAG, "Sync: rejecting post ${postPay.id} — mediaId/metadata mismatch")
                rejected++
                continue
            }
            if (postPay.mediaId != null && postPay.mediaMetadata == null) {
                Logger.warn(TAG, "Sync: rejecting post ${postPay.id} — mediaId present without mediaMetadata")
                rejected++
                continue
            }

            // Accept the v2 signature (canonical fields + media SHA-256) as the live POST handler
            // does; since 3ff08c6 every media post was rejected here.
            val mediaHash = postPay.mediaMetadata?.sha256
            val isV2 = mediaHash != null && CryptoService.verify(
                com.noslop.app.crypto.CryptoService.encodeForSigning(
                    postPay.id, postPay.authorId, postPay.content, postPay.timestamp.toString(), postPay.authorAvatarB64,
                    postPay.privacy, postPay.mediaId, postPay.clearnetUrl, mediaHash
                ),
                sig, postPay.authorId
            )
            val isCanonical = isV2 || CryptoService.verify(payloadCanonical, sig, postPay.authorId)
            if (!isCanonical) {
                Logger.warn(TAG, "Sync: rejecting post ${postPay.id} — canonical signature verification failed")
                rejected++
                continue
            }
            val pubBytes = Base64.decode(postPay.authorId, Base64.DEFAULT)
            val tripcode = CryptoService.deriveTripcode(pubBytes)
            // An unsigned origin is honoured only when it is the author's own onion; otherwise the
            // sync responder (which re-serves the post and may hold the media) is asked, as before.
            val peerOnion = PostPacketHandler.verifiedOriginOnion(postPay.authorId, postPay.originNode, postPay.mediaMetadata?.originNode)
                ?: peerDao.getPeerByPublicKey(packet.senderId)?.onionAddress

            val post = MeshPost(
                id = postPay.id,
                authorPublicKeyB64 = postPay.authorId,
                authorHandle = postPay.authorName,
                authorTripcode = tripcode,
                authorAvatarB64 = postPay.authorAvatarB64,
                content = postPay.content,
                timestamp = postPay.timestamp,
                signature = postPay.signature ?: "",
                mediaUrl = postPay.mediaId?.let { "noslop://${peerOnion}/$it" },
                mediaType = postPay.mediaMetadata?.type,
                privacy = postPay.privacy,
                thumbnailB64 = postPay.mediaMetadata?.thumbnailB64,
                clearnetUrl = postPay.clearnetUrl,
                clearnetTitle = postPay.clearnetTitle,
                clearnetThumbnailUrl = postPay.clearnetThumbnailUrl,
                clearnetMediaType = postPay.clearnetMediaType,
                mediaSize = postPay.mediaMetadata?.size ?: 0L
            )
            val inserted = postDao.insertPostSafely(post, signedMediaHash = if (isV2) mediaHash else null)
            if (!inserted) {
                Logger.debug(TAG, "Sync: Dropping post ${postPay.id} — already deleted, author mismatch, or older timestamp")
                notInserted++
                continue
            }
            if (isV2) repo.recordMediaDigest(postPay.mediaId, mediaHash)
            
            if (postPay.mediaMetadata != null) {
                com.noslop.app.mesh.MediaManager.checkAndAutoDownload(
                    (if (isV2) postPay.mediaMetadata else postPay.mediaMetadata.copy(sha256 = null)).copy(originNode = peerOnion),
                    "friends",
                    postPay.authorId,
                    peerOnion
                )
            }
            
            stored++
        }
        Logger.info(TAG, "SYNC_RESPONSE: stored $stored/${syncPay.posts.size} verified posts" +
            if (stored < syncPay.posts.size) " (mesh filter: $filtered, rejected: $rejected, already stored or deleted: $notInserted)" else "")

        // Process synced comments
        var storedComments = 0
        syncPay.comments?.forEach { c ->
            // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: exactly the forms CommentPacketHandler accepts.
            val commentHash = c.mediaMetadata?.sha256
            val matched = SigningPayloads.verifyComment(
                c.postId, c.id, c.content, c.timestamp, c.authorAvatarB64, commentHash, c.signature, c.authorId
            )
            if (matched == null) {
                Logger.warn(TAG, "Sync: rejecting comment ${c.id} — invalid signature")
                return@forEach
            }
            val isV2 = matched == SigningPayloads.CommentSignature.WITH_MEDIA_HASH
            val meshComment = MeshComment(
                id = c.id,
                postId = c.postId,
                authorPublicKeyB64 = c.authorId,
                authorHandle = c.authorName,
                authorAvatarB64 = c.authorAvatarB64,
                content = c.content,
                timestamp = c.timestamp,
                signature = c.signature,
                parentCommentId = c.parentCommentId,
                mediaId = c.mediaId,
                mediaType = c.mediaType
            )
            // As for gossip, a synced comment cannot restore a deleted one or roll back an edit.
            if (!commentDao.insertCommentSafely(meshComment)) return@forEach
            if (isV2) repo.recordMediaDigest(c.mediaId, commentHash)

            // Trigger auto-download for comment media (GIFs, images)
            if (c.mediaMetadata != null && c.mediaId != null && c.mediaMetadata.id == c.mediaId) {
                // The unsigned origin is used only if it is the author's onion, and is not passed on otherwise.
                val peerOnion = PostPacketHandler.verifiedOriginOnion(c.authorId, c.mediaMetadata.originNode)
                    ?: peerDao.getPeerByPublicKey(c.authorId)?.onionAddress
                MediaManager.checkAndAutoDownload(
                    (if (isV2) c.mediaMetadata else c.mediaMetadata.copy(sha256 = null)).copy(originNode = peerOnion),
                    "friends", c.authorId, peerOnion
                )
            }
            storedComments++
        }
        if (storedComments > 0) Logger.info(TAG, "SYNC_RESPONSE: stored $storedComments comments")

        // Process synced reactions
        var storedReactions = 0
        syncPay.reactions?.forEach { r ->
            // NOSLOP_CANONICAL_SIGNATURES_ONLY_V1: the canonical form only.
            val isValid = SigningPayloads.verifies(
                SigningPayloads.reaction(r.postId, r.reactionType, r.authorId, r.timestamp), r.signature, r.authorId
            )
            if (!isValid) {
                Logger.warn(TAG, "Sync: rejecting reaction ${r.id} — invalid signature")
                return@forEach
            }
            // The row id is derived from the signed fields (the wire `id` is not signed), and the
            // reaction is applied only if newer than what we know, so a synced old reaction cannot
            // undo a later removal.
            val reactionId = "${r.postId}_${r.authorId}_${r.reactionType}"
            val meshReaction = MeshReaction(
                id = reactionId,
                postId = r.postId,
                authorPublicKeyB64 = r.authorId,
                reactionType = r.reactionType,
                timestamp = r.timestamp,
                signature = r.signature
            )
            val applied = engagementOrdering.applyRemote(
                EngagementOrdering.KIND_REACTION, reactionId, r.timestamp, isRemove = false,
                currentRowTimestamp = { reactionDao.getReactionById(reactionId)?.timestamp }
            ) { reactionDao.insertReaction(meshReaction) }
            if (applied) storedReactions++
        }
        if (storedReactions > 0) Logger.info(TAG, "SYNC_RESPONSE: stored $storedReactions reactions")

        return true
    }
}
