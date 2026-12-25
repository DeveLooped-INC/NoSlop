package com.noslop.app.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOSLOP_RELAY_RETRY_V1: the limits and the order of the queue for relayed content. */
class RelayRetryQueueTest {
    private var now = 1_000_000L
    private val queue = RelayRetryQueue { now }
    private val c = "c.onion"

    private fun packet(id: String) = NetworkPacket(id = id, hops = 5, senderId = "relay", type = "POST", payload = null)

    @Test
    fun oldestFirst_andAPacketStaysUntilItWasSent() {
        val post = packet("post")
        val edit = packet("edit")
        assertTrue(queue.add(c, post, 10))
        assertTrue(queue.add(c, edit, 10))
        assertFalse("queued once", queue.add(c, packet("post"), 10))
        assertEquals("post", queue.next(c)?.id)
        assertEquals("still there until sent", "post", queue.next(c)?.id)
        queue.sent(c, post)
        assertEquals("edit", queue.next(c)?.id)
        queue.sent(c, edit)
        assertNull(queue.next(c))
        assertFalse(queue.hasPending(c))
    }

    @Test
    fun oneSenderAtATime_andAPauseAfterAFailure() {
        assertFalse("nothing waits", queue.beginFlush(c))
        queue.add(c, packet("a"), 10)
        assertTrue(queue.beginFlush(c))
        assertFalse("being sent", queue.beginFlush(c))
        queue.endFlush(c, failed = true)
        assertFalse("failed just now", queue.beginFlush(c))
        now += RelayRetryQueue.RETRY_SPACING_MS
        assertTrue(queue.beginFlush(c))
        queue.endFlush(c, failed = false)
        assertTrue("no pause after a success", queue.beginFlush(c))
    }

    @Test
    fun numberSizeAndAgeAreBounded() {
        repeat(RelayRetryQueue.MAX_PER_PEER + 5) { queue.add(c, packet("p$it"), 10) }
        assertEquals(RelayRetryQueue.MAX_PER_PEER, queue.size(c))
        assertEquals("the oldest went", "p5", queue.next(c)?.id)
        assertFalse("too large", queue.add("d.onion", packet("big"), RelayRetryQueue.MAX_ENTRY_CHARS + 1))
        assertFalse(queue.hasPending("d.onion"))

        now += RelayRetryQueue.MAX_AGE_MS + 1
        assertFalse("given up after an hour", queue.hasPending(c))

        val fits = (RelayRetryQueue.MAX_TOTAL_CHARS / RelayRetryQueue.MAX_ENTRY_CHARS).toInt()
        repeat(fits + 3) {
            now++
            queue.add("peer$it.onion", packet("x"), RelayRetryQueue.MAX_ENTRY_CHARS)
        }
        assertEquals("all contacts together", fits, (0 until fits + 3).count { queue.hasPending("peer$it.onion") })
        assertFalse(queue.hasPending("peer0.onion"))
    }

    @Test
    fun aRemovedContactAndAResetLeaveNothing() {
        queue.add(c, packet("a"), 10)
        queue.drop(c)
        assertFalse(queue.hasPending(c))
        queue.add(c, packet("b"), 10)
        queue.clear()
        assertFalse(queue.hasPending(c))
    }
}
