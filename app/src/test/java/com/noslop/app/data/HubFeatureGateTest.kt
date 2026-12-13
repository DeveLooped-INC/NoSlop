package com.noslop.app.data

import android.content.Context
import androidx.room.Room
import com.noslop.app.HubFeature
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * NOSLOP_HUB_BUILD_SWITCH_V1: a build without the HUB reads no Hub link, so every Hub path stays idle,
 * and the stored link survives for a later build that has the HUB.
 *
 * NOSLOP_HUB_COMPILE_TIME_V1: [HubFeature.enabled] is a compile-time constant, so a test can no longer flip
 * it. The rule is checked both ways through [HubFeature.hidesSetting]; the repository is checked with the
 * value this build has (release.sh runs the tests with and without the HUB).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HubFeatureGateTest {

    private lateinit var context: Context
    private lateinit var db: NoSlopDatabase
    private lateinit var repo: NoSlopRepository

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, NoSlopDatabase::class.java).allowMainThreadQueries().build()
        repo = NoSlopRepository(context, db)
    }

    @After
    fun tearDown() {
        repo.stopPresenceHeartbeat()
        db.close()
    }

    @Test
    fun theRule_hidesOnlyTheHubLink_andOnlyWithoutTheHub() {
        assertTrue(HubFeature.hidesSetting(HubFeature.STATUS_KEY, hubBuilt = false))
        assertFalse(HubFeature.hidesSetting(HubFeature.STATUS_KEY, hubBuilt = true))
        assertFalse(HubFeature.hidesSetting("foreground_service_enabled", hubBuilt = false))
        assertFalse(HubFeature.hidesSetting("foreground_service_enabled", hubBuilt = true))
    }

    @Test
    fun thisBuild_readsTheLinkOnlyIfItHasTheHub() = runBlocking<Unit> {
        repo.putAppSetting(HubFeature.STATUS_KEY, "Active at 192.168.1.20")
        if (HubFeature.enabled) {
            assertEquals("Active at 192.168.1.20", repo.getAppSetting(HubFeature.STATUS_KEY))
        } else {
            assertNull(repo.getAppSetting(HubFeature.STATUS_KEY))
        }
    }

    @Test
    fun theLinkIsKeptForALaterHubBuild() = runBlocking<Unit> {
        repo.putAppSetting(HubFeature.STATUS_KEY, "Active at 192.168.1.20")
        // Stored as is in either build; only the read is gated.
        assertEquals("Active at 192.168.1.20", db.appSettingDao().getSetting(HubFeature.STATUS_KEY))
    }

    @Test
    fun otherSettingsAreNotAffected() = runBlocking<Unit> {
        repo.putAppSetting("foreground_service_enabled", "true")
        assertEquals("true", repo.getAppSetting("foreground_service_enabled"))
    }
}
