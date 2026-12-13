package com.noslop.app.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOSLOP_ONE_SYNC_REPLY_PER_PEER_V1 */
class PerPeerReplyGateTest {

    @Test
    fun oneReplyPerPeer_theNewestWaitingRequestIsAnsweredNext() {
        val gate = PerPeerReplyGate<String>()
        assertTrue(gate.start("bob", "r1"))
        assertFalse("a second request while r1 is answered waits", gate.start("bob", "r2"))
        assertFalse(gate.start("bob", "r3"))
        assertEquals("only the newest waiting request is kept", "r3", gate.nextOrFinish("bob"))
        assertTrue(gate.isRunning("bob"))
        assertNull(gate.nextOrFinish("bob"))
        assertFalse("nothing waiting ends the turn", gate.isRunning("bob"))
        assertTrue("the next request starts a new reply", gate.start("bob", "r4"))
    }

    @Test
    fun peersAreIndependent() {
        val gate = PerPeerReplyGate<String>()
        assertTrue(gate.start("bob", "b1"))
        assertTrue(gate.start("carol", "c1"))
        assertNull(gate.nextOrFinish("bob"))
        assertTrue(gate.isRunning("carol"))
    }

    @Test
    fun abandonEndsTheTurnAndDropsWhatWaited() {
        val gate = PerPeerReplyGate<String>()
        assertTrue(gate.start("bob", "r1"))
        assertFalse(gate.start("bob", "r2"))
        gate.abandon("bob")
        assertFalse(gate.isRunning("bob"))
        assertTrue(gate.start("bob", "r3"))
        assertNull(gate.nextOrFinish("bob"))
    }
}
