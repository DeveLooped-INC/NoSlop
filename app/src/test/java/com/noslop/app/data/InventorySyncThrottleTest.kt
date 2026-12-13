package com.noslop.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOSLOP_INVENTORY_SYNC_THROTTLE_V1 */
class InventorySyncThrottleTest {
    private val now = 1_800_000_000_000L
    private val window = MeshSocialRepository.INVENTORY_SYNC_ON_OPEN_MIN_MS

    @Test
    fun aPeerNeverAskedIsDue() = assertTrue(MeshSocialRepository.inventoryRequestDue(null, now))

    @Test
    fun aPeerAskedWithinTheWindowIsSkipped() =
        assertFalse(MeshSocialRepository.inventoryRequestDue(now - window + 1, now))

    @Test
    fun aPeerAskedAtLeastAWindowAgoIsDue() {
        assertTrue(MeshSocialRepository.inventoryRequestDue(now - window, now))
        assertTrue(MeshSocialRepository.inventoryRequestDue(now - 10 * window, now))
    }
}
