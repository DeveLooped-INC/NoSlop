// FILE: app/src/test/java/com/noslop/app/data/PeerClockTest.kt
package com.noslop.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOSLOP_DM_CLOCK_ORDER_V1: the per-contact clock offset estimate and the display order built on it. */
class PeerClockTest {

    private val t = 1_800_000_000_000L
    private val bob = "bob-key"
    private val me = "me-key"

    private fun msg(id: String, sender: String, ts: Long) =
        ChatMessage(id = id, chatWithPeerPub = bob, senderPub = sender, ciphertext = "", nonce = "", timestamp = ts)

    private fun estimate(vararg samples: PeerClock.Sample): Long =
        PeerClock.offset(samples.fold(emptyList()) { acc, s -> PeerClock.add(acc, s, s.at) })

    @Test
    fun aClockAhead_isFoundFromTheirMessagesAlone() {
        // Their clock is 210 s ahead; their messages took 2 s and 30 s to arrive.
        val off = estimate(
            PeerClock.fromIncoming(sentAt = t + 210_000, receivedAt = t + 2_000),
            PeerClock.fromIncoming(sentAt = t + 300_000, receivedAt = t + 120_000)
        )
        assertEquals(208_000L, off)
    }

    @Test
    fun aClockBehind_isFoundFromTheirAcks() {
        // Their clock is 210 s behind; we wrote at t, they acked 2 s later, the ACK was back 4 s after t.
        val ack = PeerClock.fromAck(sentAt = t, ackedAt = t + 2_000 - 210_000, receivedAt = t + 4_000)!!
        assertEquals(-210_000L, estimate(ack))
        // Their messages alone say nothing either way about a clock behind ours.
        assertEquals(0L, estimate(PeerClock.fromIncoming(sentAt = t - 208_000, receivedAt = t)))
    }

    @Test
    fun clocksInStep_giveNoCorrection() {
        val off = estimate(
            PeerClock.fromAck(sentAt = t, ackedAt = t + 1_500, receivedAt = t + 3_000)!!,
            PeerClock.fromIncoming(sentAt = t + 10_000, receivedAt = t + 11_200)
        )
        assertEquals(0L, off)
    }

    @Test
    fun aLateDelivery_neverPullsTheEstimate() {
        val good = PeerClock.fromAck(sentAt = t, ackedAt = t + 212_000, receivedAt = t + 4_000)!!
        val lateMessage = PeerClock.fromIncoming(sentAt = t + 100_000, receivedAt = t + 3_600_000)
        val lateAck = PeerClock.fromAck(sentAt = t, ackedAt = t + 5_000_000, receivedAt = t + 4_800_000)!!
        assertEquals(estimate(good), estimate(good, lateMessage, lateAck))
        assertEquals(210_000L, estimate(good))
    }

    @Test
    fun aCorrectedClock_replacesTheOldSamples() {
        val wrong = PeerClock.fromAck(sentAt = t, ackedAt = t + 212_000, receivedAt = t + 4_000)!!
        val fixed = PeerClock.fromAck(sentAt = t + 60_000, ackedAt = t + 62_000, receivedAt = t + 64_000)!!
        val samples = PeerClock.add(PeerClock.add(emptyList(), wrong, wrong.at), fixed, fixed.at)
        assertEquals(listOf(fixed), samples)
        assertEquals(0L, PeerClock.offset(samples))
    }

    @Test
    fun oldAndSurplusSamplesAreDropped_andAnAckFromBeforeWeSentIsIgnored() {
        var samples = emptyList<PeerClock.Sample>()
        repeat(PeerClock.MAX_SAMPLES + 5) { i ->
            val s = PeerClock.fromIncoming(sentAt = t + i * 1_000L, receivedAt = t + i * 1_000L + 500)
            samples = PeerClock.add(samples, s, s.at)
        }
        assertEquals(PeerClock.MAX_SAMPLES, samples.size)
        val later = PeerClock.fromIncoming(sentAt = t + PeerClock.MAX_SAMPLE_AGE_MS * 2, receivedAt = t + PeerClock.MAX_SAMPLE_AGE_MS * 2)
        assertEquals(1, PeerClock.add(samples, later, later.at).size)
        assertNull(PeerClock.fromAck(sentAt = t, ackedAt = t, receivedAt = t - 1))
    }

    @Test
    fun samplesSurviveEncoding() {
        val samples = listOf(PeerClock.Sample(t, -2_000, 2_000), PeerClock.Sample(t + 1, 5, null))
        assertEquals(samples, PeerClock.decode(PeerClock.encode(samples)))
        assertEquals(emptyList<PeerClock.Sample>(), PeerClock.decode(null))
        assertEquals(listOf(samples[1]), PeerClock.decode("garbage;${PeerClock.encode(listOf(samples[1]))}"))
    }

    @Test
    fun theChatIsShownInTheOrderItWasWritten() {
        // Bob's clock is 210 s ahead. On our clock: we wrote at t, Bob answered at t+60 s, we replied at t+90 s.
        val stored = listOf(
            msg("we-1", me, t),
            msg("we-2", me, t + 90_000),
            msg("bob-1", bob, t + 60_000 + 210_000)
        )
        val shown = PeerClock.sortForDisplay(stored, mapOf(bob to 210_000L))
        assertEquals(listOf("we-1", "bob-1", "we-2"), shown.map { it.id })
        assertEquals(t + 60_000, PeerClock.localTime(shown[1], mapOf(bob to 210_000L)))
        assertEquals("our own messages keep their time", t + 90_000, PeerClock.localTime(shown[2], mapOf(bob to 210_000L)))
    }

    @Test
    fun withNoOffsets_theStoredOrderIsKeptAsIs() {
        val stored = listOf(msg("a", me, t), msg("b", bob, t), msg("c", me, t + 1))
        assertSame(stored, PeerClock.sortForDisplay(stored, emptyMap()))
        assertTrue(PeerClock.sortForDisplay(stored, mapOf(bob to 0L)) === stored)
    }
}
