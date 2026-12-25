package com.noslop.app.mesh

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * NOSLOP_IDENTITY_MISSED_V1: a new name is sent once to each contact. When that one connection failed and the
 * contact stayed online, it kept the old name (UI checks, 2026-12-24).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdentityMissedTest {
    private val settings = ConcurrentHashMap<String, String>()
    private val resent = AtomicInteger()
    @Volatile private var reachable = false
    private val b = com.noslop.app.data.Peer("b-key", "b", "", "b.onion", isTrusted = true, relationship = "ACCEPTED", isTemporary = false, isCreator = false)

    private fun start() {
        val dao = io.mockk.mockk<com.noslop.app.data.PeerDao>(relaxed = true)
        io.mockk.coEvery { dao.getAllPeersList() } returns listOf(b)
        io.mockk.coEvery { dao.getPeerByPublicKey(any()) } returns null
        val router = io.mockk.mockk<com.noslop.app.data.IdentityRouter>(relaxed = true)
        io.mockk.coEvery { router.knowsUsAsCreator(any(), any()) } returns false
        val repo = io.mockk.mockk<com.noslop.app.data.NoSlopRepository>(relaxed = true)
        io.mockk.every { repo.identityRouter } returns router
        io.mockk.coEvery { repo.getAppSetting(any()) } answers { settings[firstArg()] }
        io.mockk.coEvery { repo.putAppSetting(any(), any()) } answers { settings[firstArg()] = secondArg(); Unit }
        io.mockk.coEvery { repo.getBurnableIdentity() } returns null
        io.mockk.coEvery { repo.getLocalIdentity() } returns com.noslop.app.crypto.CryptoService.generateIdentity("a")
        io.mockk.coEvery { repo.sendIdentityUpdateTo(any(), true) } answers { if (reachable) resent.incrementAndGet(); reachable }
        val tx = io.mockk.mockk<MeshTransport>(relaxed = true)
        io.mockk.every { tx.repository } returns repo
        io.mockk.coEvery { tx.sendPacket(any(), any(), any()) } answers { reachable }
        GossipService.resetForTesting()
        GossipService.initialize(dao, tx, "local-key")
    }

    @Before fun setUp() = start()
    @After fun tearDown() = GossipService.resetForTesting()

    private suspend fun rename() {
        GossipService.broadcast(NetworkPacket(id = "u", hops = 6, senderId = "local-key", type = "IDENTITY_UPDATE", payload = com.google.gson.JsonObject()))
        delay(400)
    }

    private suspend fun heardFromB() {
        GossipService.recordSendSuccess("b.onion")
        delay(400)
    }

    @Test
    fun aContactThatMissedTheNewName_getsItWhenItIsHeardFromAgain_once() = runBlocking<Unit> {
        rename()
        assertEquals(0, resent.get())
        reachable = true
        heardFromB()
        assertEquals(1, resent.get())
        assertEquals("nobody waits any more", "", settings["identity_update_missed"])
        GossipService.clock = { System.currentTimeMillis() + 60_000 }
        heardFromB()
        assertEquals("once", 1, resent.get())
    }

    @Test
    fun aContactThatGotIt_isNotSentItAgain() = runBlocking<Unit> {
        reachable = true
        rename()
        heardFromB()
        assertEquals(0, resent.get())
    }

    @Test
    fun itIsRememberedAcrossARestart() = runBlocking<Unit> {
        rename()
        assertEquals("b-key", settings["identity_update_missed"])
        start()
        delay(400)
        reachable = true
        heardFromB()
        assertEquals(1, resent.get())
    }

    @Test
    fun aFailedRetryIsTriedAgain_notMoreOftenThanEvery15Seconds() = runBlocking<Unit> {
        rename()
        heardFromB()
        reachable = true
        heardFromB()
        assertEquals("too soon", 0, resent.get())
        GossipService.clock = { System.currentTimeMillis() + 16_000 }
        heardFromB()
        assertEquals(1, resent.get())
    }
}
