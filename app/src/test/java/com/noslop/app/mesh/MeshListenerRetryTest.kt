package com.noslop.app.mesh

import android.content.Context
import androidx.room.Room
import com.noslop.app.data.NoSlopDatabase
import com.noslop.app.data.NoSlopRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * NOSLOP_MESH_LISTENER_RETRY_V1: a mesh port held by another app is reported, and the listener binds
 * as soon as the port is free, with a real loopback socket standing in for the other app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeshListenerRetryTest {

    private lateinit var context: Context
    private lateinit var db: NoSlopDatabase
    private lateinit var repo: NoSlopRepository

    @Before
    fun setup() {
        GossipService.resetForTesting()
        EnvelopeAuth.resetForTesting()
        context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, NoSlopDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = NoSlopRepository(context, db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun waitFor(timeoutMs: Long = 5_000, condition: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (condition()) return true
            Thread.sleep(20)
        }
        return condition()
    }

    /** Another app's listener on a free loopback port. */
    private fun otherAppHoldingAPort(): ServerSocket =
        ServerSocket().apply { bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 50) }

    @Test
    fun aHeldPortIsReported_andTakenOnceItIsFree() {
        val other = otherAppHoldingAPort()
        val port = other.localPort
        val transport = MeshTransport(repo, listenPort = port, bindRetryMs = 100L)
        try {
            transport.startListening()
            assertTrue("a held port is reported", waitFor { transport.listenerBlocked.value })
            assertFalse("nothing listens while the port is held", transport.isListening)

            other.close()
            assertTrue("the listener binds once the port is free", waitFor { transport.isListening })
            assertEquals(port, transport.boundPort)
            assertFalse("the notice goes away", transport.listenerBlocked.value)
            Socket(InetAddress.getByName("127.0.0.1"), port).use { assertTrue("it accepts connections", it.isConnected) }
        } finally {
            transport.stopListening()
            if (!other.isClosed) other.close()
        }
        assertFalse(transport.listenerBlocked.value)
        assertFalse(transport.isListening)
    }

    @Test
    fun theNoticeIsClearedBeforeListeningIsReported() {
        // NOSLOP_LISTENER_STATE_ORDER_V1: isListening and listenerBlocked are read from other threads.
        val src = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/noslop/app/mesh/MeshTransport.kt").readText()
        val bound = src.indexOf("serverSocket = s")
        val cleared = src.indexOf("_listenerBlocked.value = false", bound)
        val listening = src.indexOf("listening = true", bound)
        assertTrue(bound > 0 && cleared > bound && listening > cleared)
    }

    @Test
    fun stoppingWhileThePortIsHeld_endsTheRetries() {
        val other = otherAppHoldingAPort()
        val port = other.localPort
        val transport = MeshTransport(repo, listenPort = port, bindRetryMs = 100L)
        try {
            transport.startListening()
            assertTrue(waitFor { transport.listenerBlocked.value })
            transport.stopListening()
            assertFalse("stopping clears the notice", transport.listenerBlocked.value)
            other.close()
            Thread.sleep(500)
            assertFalse("a stopped listener does not bind later", transport.isListening)
            assertEquals(-1, transport.boundPort)
        } finally {
            transport.stopListening()
            if (!other.isClosed) other.close()
        }
    }

    @Test
    fun aFreePortIsTakenAtOnce_andStartingTwiceIsHarmless() {
        val transport = MeshTransport(repo, listenPort = 0, bindRetryMs = 100L)
        try {
            transport.startListening()
            transport.startListening()
            assertTrue(waitFor { transport.isListening })
            assertTrue(transport.boundPort > 0)
            assertFalse(transport.listenerBlocked.value)
        } finally {
            transport.stopListening()
        }
    }
}
