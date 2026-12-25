package com.noslop.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * NOSLOP_REMOVAL_CONFIRMED_V1: someone we removed is told again until their phone confirms it, but not for
 * ever, and never once they are a contact again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemovalNoticesTest {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    @Volatile private var stored: String? = null
    @Volatile private var now = 1_000_000_000L
    @Volatile private var contactAgain = false
    @Volatile private var result: Boolean? = false
    private val sent = CopyOnWriteArrayList<RemovalNotices.Notice>()

    private fun make() = RemovalNotices(scope, { stored }, { stored = it }, { contactAgain }, { sent += it; result })
        .also { it.clock = { now } }

    private fun notice() = RemovalNotices.Notice("bob", "bob.onion", "me", removedAt = 5L, signature = "sig", queuedAt = now)

    @After fun tearDown() = scope.cancel()

    private suspend fun RemovalNotices.tick(seconds: Long) { now += seconds * 1000; retryDue(); delay(60) }

    @Test
    fun aFailedNotice_isSentAgain_untilItIsConfirmed() = runBlocking<Unit> {
        val r = make()
        r.add(notice()); r.sendNow("bob"); delay(60)
        assertEquals(1, sent.size)
        r.tick(10); assertEquals("30 s first", 1, sent.size)
        r.tick(21); assertEquals(2, sent.size)
        result = true
        r.tick(61); assertEquals(3, sent.size)
        r.tick(121); assertEquals("delivered isn't confirmed", 4, sent.size)
        assertFalse("the confirmation of another removal", r.confirmed("bob", 4L))
        assertTrue(r.confirmed("bob", 5L))
        r.tick(100_000); r.heardFrom("bob"); delay(60)
        assertEquals(4, sent.size)
        assertEquals("[]", stored)
    }

    @Test
    fun hearingFromThem_sendsItAtOnce_butNotMoreOftenThanEvery15Seconds() = runBlocking<Unit> {
        val r = make()
        r.add(notice()); r.sendNow("bob"); delay(60)
        now += 5_000; r.heardFrom("bob"); delay(60); assertEquals(1, sent.size)
        now += 11_000; r.heardFrom("bob"); delay(60); assertEquals(2, sent.size)
        r.heardFrom("carol"); delay(60); assertEquals(2, sent.size)
    }

    @Test
    fun itSurvivesARestart() = runBlocking<Unit> {
        make().let { it.add(notice()); it.sendNow("bob"); delay(60) }
        val r = make()
        assertEquals(1, r.waitingFor().single().tries)
        r.tick(31)
        assertEquals(2, sent.size)
        assertEquals(notice().copy(queuedAt = 1_000_000_000L, tries = 2, lastTryAt = now), sent.last())
    }

    @Test
    fun itGivesUp_after7Days_orAfter10DeliveriesWithoutAnAnswer() = runBlocking<Unit> {
        val unreachable = make()
        unreachable.add(notice()); unreachable.sendNow("bob"); delay(60)
        repeat(8 * 8) { unreachable.tick(3 * 3600 + 1) }
        assertTrue("${sent.size} tries", sent.size in 50..60)
        assertTrue(unreachable.waitingFor().isEmpty())

        sent.clear(); result = true
        val old = make()
        old.add(notice()); old.sendNow("bob"); delay(60)
        repeat(20) { old.tick(3 * 3600 + 1) }
        assertEquals(RemovalNotices.MAX_DELIVERED, sent.size)
        assertTrue(old.waitingFor().isEmpty())
    }

    @Test
    fun aContactAgain_isNotTold() = runBlocking<Unit> {
        val r = make()
        r.add(notice()); r.sendNow("bob"); delay(60)
        contactAgain = true
        r.tick(31)
        assertEquals(1, sent.size)
        contactAgain = false
        r.tick(100_000)
        assertEquals("dropped for good", 1, sent.size)
    }

    @Test
    fun withoutTheIdentityTheyKnew_itIsDropped() = runBlocking<Unit> {
        result = null
        val r = make()
        r.add(notice()); r.sendNow("bob"); delay(60)
        assertTrue(r.waitingFor().isEmpty())
    }
}
