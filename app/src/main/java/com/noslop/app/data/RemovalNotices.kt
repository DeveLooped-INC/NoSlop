package com.noslop.app.data

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import com.noslop.app.debug.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * NOSLOP_REMOVAL_CONFIRMED_V1: the people we removed from our contacts whose phone hasn't confirmed it yet.
 *
 * A PEER_REMOVED notice used to be sent once: when that one connection failed, the other phone kept us as a
 * contact. It is now sent again until the other phone answers PEER_REMOVED_ACK: after 30 s, 1, 2, 5, 10 and
 * 30 min, 1 h, then every 3 h, and as soon as we hear from them (they still have us, or they wouldn't write),
 * but at most every 15 s. It ends without an answer
 *  - after 7 days, like an undelivered DM, or
 *  - after 10 deliveries without an answer (a NoSlop version from before the answer existed),
 * and at once when that person is a contact again, or a request between us is open: a late notice would
 * remove the new contact.
 *
 * Kept across restarts through [read] and [write]. [send] returns whether the notice was delivered, or null
 * when it can never be sent (the identity they knew is gone).
 */
class RemovalNotices(
    private val scope: CoroutineScope,
    private val read: suspend () -> String?,
    private val write: suspend (String) -> Unit,
    private val isContactAgain: suspend (String) -> Boolean,
    private val send: suspend (Notice) -> Boolean?
) {
    /** One removal: who, where, which of our identities they knew, and the signed time of the removal. */
    data class Notice(
        val peerPub: String,
        val onion: String,
        val ourPub: String,
        val removedAt: Long,
        val signature: String,
        val queuedAt: Long,
        val tries: Int = 0,
        val delivered: Int = 0,
        val lastTryAt: Long = 0L
    )

    private val lock = Mutex()
    private var loaded = false
    private val notices = LinkedHashMap<String, Notice>() // by public key; only under [lock]
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The keys in [notices], for [heardFrom], which runs for every arriving packet. */
    @Volatile private var waiting: Set<String> = emptySet()

    /** Time source; replaced only by tests. */
    internal var clock: () -> Long = { System.currentTimeMillis() }

    suspend fun add(notice: Notice) = lock.withLock {
        load()
        notices[notice.peerPub] = notice
        save()
    }

    /** Sends the notice to this person now. */
    fun sendNow(peerPub: String) = attempt(peerPub) { 0L }

    /** An authenticated packet from this person arrived. */
    fun heardFrom(peerPub: String) {
        if (peerPub in waiting) attempt(peerPub) { HEARD_SPACING_MS }
    }

    /** Sends what is due (every 10 s, while Tor is ready). */
    suspend fun retryDue() {
        val all = lock.withLock { load(); notices.keys.toList() }
        for (peerPub in all) attempt(peerPub) { waitAfter(it.tries) }
    }

    /** Their phone confirmed the removal made at [removedAt]. */
    suspend fun confirmed(peerPub: String, removedAt: Long): Boolean = lock.withLock {
        load()
        val notice = notices[peerPub] ?: return@withLock false
        if (notice.removedAt != removedAt) return@withLock false
        notices.remove(peerPub)
        save()
        Logger.info(TAG, "${peerPub.take(12)} confirmed that we are no longer contacts (sent ${notice.tries} time(s))")
        true
    }

    /** They removed us too: nothing left to tell them. */
    suspend fun drop(peerPub: String) = lock.withLock {
        load()
        if (notices.remove(peerPub) != null) save()
    }

    suspend fun clear() = lock.withLock {
        loaded = true
        notices.clear()
        save()
    }

    suspend fun waitingFor(): List<Notice> = lock.withLock { load(); notices.values.toList() }

    private fun attempt(peerPub: String, wait: (Notice) -> Long) {
        if (!inFlight.add(peerPub)) return
        scope.launch {
            try {
                val now = clock()
                val notice = lock.withLock { load(); notices[peerPub] } ?: return@launch
                val since = now - notice.lastTryAt
                if (notice.tries > 0 && since >= 0 && since < wait(notice)) return@launch
                val giveUp = when {
                    now - notice.queuedAt > MAX_AGE_MS -> "no answer in 7 days"
                    notice.delivered >= MAX_DELIVERED -> "delivered ${notice.delivered} times without an answer"
                    isContactAgain(peerPub) -> "they are a contact again, or a request is open"
                    else -> null
                }
                if (giveUp != null) return@launch forget(notice, giveUp)
                val tried = notice.copy(tries = notice.tries + 1, lastTryAt = now)
                replace(notice, tried)
                // The answer arrives while this is sending, and takes the notice off the list ([confirmed]).
                val sent = send(tried) ?: return@launch forget(tried, "the identity they knew is gone")
                if (sent) replace(tried, tried.copy(delivered = tried.delivered + 1))
                else Logger.info(TAG, "Removal notice to ${peerPub.take(12)} not delivered (try ${tried.tries}); it will be sent again")
            } finally {
                inFlight.remove(peerPub)
            }
        }
    }

    /** Only when it is still the same notice: it may have been confirmed or replaced meanwhile. */
    private suspend fun replace(old: Notice, new: Notice) = lock.withLock {
        if (notices[old.peerPub] == old) {
            notices[old.peerPub] = new
            save()
        }
    }

    private suspend fun forget(notice: Notice, why: String) = lock.withLock {
        if (notices[notice.peerPub]?.removedAt == notice.removedAt) {
            notices.remove(notice.peerPub)
            save()
            Logger.info(TAG, "Removal notice to ${notice.peerPub.take(12)} dropped after ${notice.tries} time(s): $why")
        }
    }

    // Plain JSON arrays, no reflection (R8-safe), as the DM outbox is stored.
    private suspend fun load() {
        if (loaded) return
        val stored = read()
        loaded = true
        if (!stored.isNullOrBlank()) try {
            for (e in JsonParser.parseString(stored).asJsonArray) {
                val a = e.asJsonArray
                val n = Notice(
                    a[0].asString, a[1].asString, a[2].asString, a[3].asLong, a[4].asString, a[5].asLong,
                    a[6].asInt, a[7].asInt, a[8].asLong
                )
                notices.putIfAbsent(n.peerPub, n)
            }
        } catch (e: Exception) {
            Logger.warn(TAG, "Couldn't read the waiting removal notices: ${e.message}")
        }
        waiting = notices.keys.toSet()
    }

    private suspend fun save() {
        waiting = notices.keys.toSet()
        val out = JsonArray()
        for (n in notices.values) out.add(JsonArray().apply {
            add(n.peerPub); add(n.onion); add(n.ourPub); add(n.removedAt); add(n.signature); add(n.queuedAt)
            add(n.tries); add(n.delivered); add(n.lastTryAt)
        })
        write(out.toString())
    }

    companion object {
        private const val TAG = "REMOVAL"
        const val SETTING_KEY = "removal_notices"
        internal const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
        internal const val MAX_DELIVERED = 10
        internal const val HEARD_SPACING_MS = 15_000L
        private val WAITS_S = longArrayOf(30, 60, 120, 300, 600, 1_800, 3_600, 10_800)

        /** How long to wait after the [tries]th try. */
        internal fun waitAfter(tries: Int): Long =
            if (tries <= 0) 0L else WAITS_S[(tries - 1).coerceAtMost(WAITS_S.size - 1)] * 1000
    }
}
