// FILE: app/src/main/java/com/noslop/app/data/PeerClock.kt
package com.noslop.app.data

import kotlin.math.abs

/**
 * NOSLOP_DM_CLOCK_ORDER_V1 (2026-12-05): keeps a chat in the order it was written when a contact's clock
 * is wrong.
 *
 * A DM carries its sender's own clock time, sealed into the encryption (AAD), so it cannot be rewritten.
 * Chats used to be sorted on it alone, so a contact whose clock was minutes off had their messages
 * interleaved wrongly with ours. Per contact we now estimate their offset (their clock minus ours) from
 * traffic that already flows, and sort and label their messages on our clock. Nothing on the wire or in
 * the database changes.
 *
 * Every sample is a bound that holds however late a packet arrived:
 *  - a DM they sent at `sentAt` (their clock) that reached us at `receivedAt` (ours): offset >= sentAt - receivedAt
 *  - their authenticated DM_ACK, stamped `ackedAt` (their clock), for our message written at `sentAt`
 *    and received back at `receivedAt`: sentAt <= ack <= receivedAt on our clock, so
 *    ackedAt - receivedAt <= offset <= ackedAt - sentAt
 * The estimate is the middle of the tightest range the recent samples allow. With no upper bound yet it is
 * the lower bound when that is positive (their clock is at least that far ahead), else 0. A new sample that
 * contradicts the older ones (a clock was corrected) drops them. Offsets under a second are ignored.
 * Only the sender's own messages move: a contact can shift where their own messages appear, as they
 * already could by choosing the time, but never anyone else's.
 */
object PeerClock {
    const val KEY_PREFIX = "dm_clock_"
    const val MAX_SAMPLES = 20
    const val MAX_SAMPLE_AGE_MS = 7L * 24 * 3_600_000
    const val MIN_APPLIED_MS = 1_000L

    /** Bounds on (their clock - ours), observed at [at] (our clock). [hi] is null for a lower bound only. */
    data class Sample(val at: Long, val lo: Long, val hi: Long?)

    fun fromIncoming(sentAt: Long, receivedAt: Long): Sample = Sample(receivedAt, sentAt - receivedAt, null)

    fun fromAck(sentAt: Long, ackedAt: Long, receivedAt: Long): Sample? =
        if (receivedAt < sentAt) null else Sample(receivedAt, ackedAt - receivedAt, ackedAt - sentAt)

    /** [samples] plus [sample], keeping the newest samples that agree with each other. */
    fun add(samples: List<Sample>, sample: Sample, now: Long): List<Sample> {
        val recent = (samples.filter { now - it.at <= MAX_SAMPLE_AGE_MS } + sample).sortedBy { it.at }.takeLast(MAX_SAMPLES)
        var lo = Long.MIN_VALUE
        var hi = Long.MAX_VALUE
        val kept = ArrayDeque<Sample>()
        for (s in recent.asReversed()) {
            val nextLo = maxOf(lo, s.lo)
            val nextHi = minOf(hi, s.hi ?: Long.MAX_VALUE)
            if (nextLo > nextHi) break
            lo = nextLo
            hi = nextHi
            kept.addFirst(s)
        }
        return kept.toList()
    }

    /** Their clock minus ours, in ms; 0 when unknown or under [MIN_APPLIED_MS]. */
    fun offset(samples: List<Sample>): Long {
        if (samples.isEmpty()) return 0L
        val lo = samples.maxOf { it.lo }
        val upper = samples.mapNotNull { it.hi }
        val estimate = if (upper.isEmpty()) maxOf(lo, 0L) else lo + (upper.min() - lo) / 2
        return if (abs(estimate) < MIN_APPLIED_MS) 0L else estimate
    }

    fun encode(samples: List<Sample>): String =
        samples.joinToString(";") { "${it.at}:${it.lo}:${it.hi ?: "-"}" }

    fun decode(value: String?): List<Sample> {
        if (value.isNullOrBlank()) return emptyList()
        return value.split(";").mapNotNull { part ->
            val f = part.split(":")
            if (f.size != 3) return@mapNotNull null
            val at = f[0].toLongOrNull() ?: return@mapNotNull null
            val lo = f[1].toLongOrNull() ?: return@mapNotNull null
            val hi = if (f[2] == "-") null else (f[2].toLongOrNull() ?: return@mapNotNull null)
            Sample(at, lo, hi)
        }
    }

    /** When [msg] was written, on our clock. */
    fun localTime(msg: ChatMessage, offsets: Map<String, Long>): Long = msg.timestamp - (offsets[msg.senderPub] ?: 0L)

    /** [messages] (stored in sender-time order) in the order they were written, on our clock. */
    fun sortForDisplay(messages: List<ChatMessage>, offsets: Map<String, Long>): List<ChatMessage> =
        if (offsets.values.all { it == 0L }) messages
        else messages.sortedWith(compareBy<ChatMessage>({ localTime(it, offsets) }, { it.timestamp }))
}
