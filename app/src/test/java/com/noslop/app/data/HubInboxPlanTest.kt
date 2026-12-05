// FILE: app/src/test/java/com/noslop/app/data/HubInboxPlanTest.kt
package com.noslop.app.data

import com.noslop.app.mesh.NetworkPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_HUB_INBOX_FAST_V1 and NOSLOP_DM_SYNC_THROTTLE_V1. */
class HubInboxPlanTest {

    private fun entry(seq: Long, type: String, sender: String, kind: String? = null) =
        HubInboxPlan.Entry(seq, kind, NetworkPacket(id = "p$seq", hops = 3, senderId = sender, type = type))

    @Test
    fun olderRepeatsAreSkipped_andEverythingElseGoesFirst() {
        val entries = listOf(
            entry(1, "ANNOUNCE_PEER", "gabby"),
            entry(2, "DM_SYNC_REQUEST", "gabby"),
            entry(3, "ANNOUNCE_PEER", "gabby"),
            entry(4, "DM_SYNC_REQUEST", "gabby"),
            entry(5, "CONNECTION_REQUEST", "tester"),
            entry(6, "MESSAGE", "tester"),
            entry(7, "ANNOUNCE_PEER", "tester"),
            entry(8, "ANNOUNCE_PEER", "newfan", kind = HubInboxPlan.KIND_FOLLOWER_ACCEPTED),
            entry(9, "DM_SYNC_REQUEST", "gabby"),
            entry(10, "MESSAGE", "gabby")
        )
        val plan = HubInboxPlan.plan(entries.shuffled(java.util.Random(7)))
        assertEquals(listOf(5L, 6L, 8L, 10L, 3L, 7L, 9L), plan.toProcess.map { it.seq })
        assertEquals(3, plan.skipped)
    }

    @Test
    fun messagesAndRequestsAreNeverMerged() {
        val entries = (1L..5L).map { entry(it, "MESSAGE", "gabby") } + (6L..8L).map { entry(it, "CONNECTION_REQUEST", "x$it") }
        val plan = HubInboxPlan.plan(entries)
        assertEquals((1L..8L).toList(), plan.toProcess.map { it.seq })
        assertEquals(0, plan.skipped)
    }

    @Test
    fun anEmptyPageIsEmpty() {
        val plan = HubInboxPlan.plan(emptyList())
        assertEquals(0, plan.toProcess.size)
        assertEquals(0, plan.skipped)
    }

    private val javaRoot: File by lazy {
        val root = File(".").canonicalFile
        val dir = File(root, "src/main/java").let { if (it.exists()) it else File(root, "app/src/main/java") }
        assertTrue("Could not locate src/main/java", dir.exists())
        dir
    }

    private fun source(path: String) = File(javaRoot, "com/noslop/app/$path").readText()

    @Test
    fun theInboxRunsOneRoundAtATime_inTheRepositoryScope_withThePlan() {
        val repo = source("data/NoSlopRepository.kt")
        assertTrue(repo.contains("repositoryScope.launch { pullHubInboxPages() }"))
        assertTrue(repo.contains("val plan = HubInboxPlan.plan(entries)"))
        assertTrue("pages are still acked", repo.contains("\"hub_inbox_ack\""))
    }

    @Test
    fun anAnnouncementFromAnOnlineContactAsksForADmSyncAtMostEveryTenMinutes() {
        val handler = source("mesh/HandshakePacketHandler.kt")
        assertTrue(handler.contains("minIntervalMs = if (wasOffline) 10_000L else com.noslop.app.data.MeshSocialRepository.DM_SYNC_ON_ANNOUNCE_MIN_MS"))
        assertEquals(10 * 60_000L, MeshSocialRepository.DM_SYNC_ON_ANNOUNCE_MIN_MS)
    }
}
