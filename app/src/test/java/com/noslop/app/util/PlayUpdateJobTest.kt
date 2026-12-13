package com.noslop.app.util

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_NO_UPDATE_JOB_ON_PLAY_V1: the daily GitHub update check is scheduled only where the in-app updater is on. */
class PlayUpdateJobTest {
    @Test
    fun updateJob_isCancelledWhereTheUpdaterIsOff_andScheduledOnlyOtherwise() {
        val app = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/noslop/app/NoSlopApp.kt").readText()
        val gate = app.indexOf("if (!BuildConfig.ENABLE_IN_APP_UPDATER) {")
        val cancel = app.indexOf("cancelUniqueWork(\"update_check_daily\")")
        val schedule = app.indexOf("PeriodicWorkRequestBuilder<com.noslop.app.util.UpdateCheckWorker>")
        assertTrue(gate > 0 && cancel > gate && schedule > cancel)
        assertTrue(app.substring(cancel, schedule).contains("} else try {"))
        val gradle = listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).first { it.isFile && it.readText().contains("productFlavors") }.readText()
        val play = gradle.substring(gradle.indexOf("create(\"play\")"), gradle.indexOf("create(\"github\")"))
        assertTrue(play.contains("buildConfigField(\"boolean\", \"ENABLE_IN_APP_UPDATER\", \"false\")"))
    }
}
