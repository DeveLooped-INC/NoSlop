package com.noslop.app.mesh

/**
 * NOSLOP_ONE_SYNC_REPLY_PER_PEER_V1: at most one reply per peer runs at a time, and at most one request
 * per peer waits for it (the newest; an older waiting request is replaced).
 *
 * The caller that [start]s a reply keeps answering until [nextOrFinish] returns null, which also ends its
 * turn. Both happen under one lock, so a request that arrives between "nothing waiting" and "finished" can
 * never be stranded. [abandon] ends the turn after a failure and drops what was waiting.
 */
internal class PerPeerReplyGate<T> {
    private val running = HashSet<String>()
    private val waiting = HashMap<String, T>()

    /** True: the caller now owns this peer's reply. False: a reply is running; [request] waits for it. */
    @Synchronized
    fun start(peer: String, request: T): Boolean {
        if (running.add(peer)) return true
        waiting[peer] = request
        return false
    }

    /** The request that arrived while the reply ran, or null; null also ends the caller's turn. */
    @Synchronized
    fun nextOrFinish(peer: String): T? {
        val next = waiting.remove(peer)
        if (next == null) running.remove(peer)
        return next
    }

    @Synchronized
    fun abandon(peer: String) {
        running.remove(peer)
        waiting.remove(peer)
    }

    @Synchronized
    fun isRunning(peer: String): Boolean = peer in running
}
