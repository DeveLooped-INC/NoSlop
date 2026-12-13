package com.noslop.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** NOSLOP_SAVED_ORDER_V1 */
class SavedTimestampsTest {

    @Test
    fun keepsTimesOfItemsStillSaved_andDropsEmptyStaleAndUnparseableRows() {
        val rows = listOf(
            AppSetting("saved_at_a", "1000"),
            AppSetting("saved_at_b", ""),        // left behind by an unsave in older builds
            AppSetting("saved_at_c", "3000"),    // item no longer saved
            AppSetting("saved_at_d", "not-a-number")
        )
        val (kept, stale) = NoSlopRepository.partitionSavedTimestamps(rows, savedIds = setOf("a", "b", "d"))
        assertEquals(mapOf("a" to 1000L), kept)
        assertEquals(listOf("saved_at_b", "saved_at_c", "saved_at_d"), stale)
    }

    @Test
    fun prefixQueryInTheFakeMatchesOnlyThePrefix() = kotlinx.coroutines.runBlocking {
        val dao = FakeAppSettingDao()
        dao.insertSetting(AppSetting("saved_at_x", "1"))
        dao.insertSetting(AppSetting("savedXatYz", "2"))
        dao.insertSetting(AppSetting("other", "3"))
        assertEquals(listOf("saved_at_x"), dao.getSettingsWithPrefix(NoSlopRepository.SAVED_AT_PREFIX).map { it.key })
    }
}
