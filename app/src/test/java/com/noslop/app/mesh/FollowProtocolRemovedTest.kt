package com.noslop.app.mesh

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** NOSLOP_NO_FOLLOW_PROTOCOL_V1: follow/unfollow was rolled back in September 2026; its packets are gone too. */
class FollowProtocolRemovedTest {
    @Test
    fun noCodeSendsOrHandlesFollowPackets() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val hits = src.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.readText().let { it.contains("\"FOLLOW\"") || it.contains("\"UNFOLLOW\"") || it.contains("FollowPayload") || it.contains("toggleFollowPeer") || it.contains("updateFollowState") } }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), hits)
    }
}
