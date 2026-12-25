package com.noslop.app.mesh

/**
 * NOSLOP_RELAY_RETRY_V1: relayed posts, comments and reactions (and their edits and deletes) that could
 * not be sent to a contact, kept until that contact can be reached again. A relay used to get one
 * attempt: when the Tor connection timed out the copy was lost, and a contact that stayed online got it
 * only at a later inventory sync.
 *
 * Kept apart from the DM outbox on purpose: what is relayed is written by others, so it is only held in
 * memory, is bounded in number, size and age, and never waits in front of our own messages. Nothing here
 * opens a connection by itself; [GossipService] sends when a contact has just been reached or heard from.
 */
internal class RelayRetryQueue(private val clock: () -> Long) {

    private class Entry(val packet: NetworkPacket, val chars: Int, val queuedAt: Long)

    private val byPeer = LinkedHashMap<String, ArrayDeque<Entry>>()
    private val flushing = HashSet<String>()
    private val lastFailedAt = HashMap<String, Long>()
    private var totalChars = 0L

    /** Queues [packet] for [onion]. False when it is already queued or too large to hold. */
    @Synchronized
    fun add(onion: String, packet: NetworkPacket, chars: Int): Boolean {
        if (chars > MAX_ENTRY_CHARS) return false
        dropExpired()
        val list = byPeer.getOrPut(onion) { ArrayDeque() }
        if (list.any { it.packet.id == packet.id }) return false
        if (list.size >= MAX_PER_PEER) totalChars -= list.removeFirst().chars
        list.addLast(Entry(packet, chars, clock()))
        totalChars += chars
        while (totalChars > MAX_TOTAL_CHARS) dropOldest()
        return true
    }

    /** True when something waits for [onion]: newer relays then go behind it, so an edit never overtakes its post. */
    @Synchronized
    fun hasPending(onion: String): Boolean {
        dropExpired()
        return byPeer.containsKey(onion)
    }

    /** Claims the queue of [onion] for one sender. False when empty, being sent, or it failed moments ago. */
    @Synchronized
    fun beginFlush(onion: String): Boolean {
        dropExpired()
        if (!byPeer.containsKey(onion) || onion in flushing) return false
        val failedAt = lastFailedAt[onion]
        if (failedAt != null && clock() - failedAt < RETRY_SPACING_MS) return false
        flushing.add(onion)
        return true
    }

    /** The oldest packet waiting for [onion]; it stays queued until [sent]. */
    @Synchronized
    fun next(onion: String): NetworkPacket? {
        dropExpired()
        return byPeer[onion]?.firstOrNull()?.packet
    }

    @Synchronized
    fun sent(onion: String, packet: NetworkPacket) {
        val list = byPeer[onion] ?: return
        val entry = list.firstOrNull { it.packet === packet } ?: return
        list.remove(entry)
        totalChars -= entry.chars
        if (list.isEmpty()) byPeer.remove(onion)
    }

    @Synchronized
    fun endFlush(onion: String, failed: Boolean) {
        flushing.remove(onion)
        if (failed && byPeer.containsKey(onion)) lastFailedAt[onion] = clock() else lastFailedAt.remove(onion)
    }

    /** Forgets what waits for [onion] (no longer a contact). */
    @Synchronized
    fun drop(onion: String) {
        byPeer.remove(onion)?.forEach { totalChars -= it.chars }
        lastFailedAt.remove(onion)
    }

    @Synchronized
    fun clear() {
        byPeer.clear()
        lastFailedAt.clear()
        totalChars = 0L
    }

    @Synchronized
    fun size(onion: String): Int = byPeer[onion]?.size ?: 0

    private fun dropExpired() {
        val oldest = clock() - MAX_AGE_MS
        val lists = byPeer.entries.iterator()
        while (lists.hasNext()) {
            val (onion, list) = lists.next()
            while (list.isNotEmpty() && list.first().queuedAt < oldest) totalChars -= list.removeFirst().chars
            if (list.isEmpty()) {
                lists.remove()
                lastFailedAt.remove(onion)
            }
        }
    }

    private fun dropOldest() {
        val (onion, list) = byPeer.entries.minByOrNull { it.value.first().queuedAt } ?: return
        totalChars -= list.removeFirst().chars
        if (list.isEmpty()) {
            byPeer.remove(onion)
            lastFailedAt.remove(onion)
        }
    }

    companion object {
        /** After an hour a contact that was away asks for what it missed itself (inventory sync). */
        const val MAX_AGE_MS = 60L * 60 * 1000
        const val MAX_PER_PEER = 50
        const val MAX_ENTRY_CHARS = 512 * 1024
        const val MAX_TOTAL_CHARS = 4L * 1024 * 1024
        /** A contact that failed is not tried again sooner than this, however often it is heard from. */
        const val RETRY_SPACING_MS = 15_000L
    }
}
