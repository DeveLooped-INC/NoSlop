package com.noslop.app.tor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_TOR_STATUS_HONEST_V1 — Settings > Network said "Active Tor Proxy" as soon as Tor's local port was
 * open (PROXY_READY), also on an emulator without network where Tor stayed at 0% for good; the UI check that
 * waits for Tor passed on it. Active now means READY; starting shows "Connecting to Tor". The check scripts
 * stop the other NoSlop build on a device and say when a device has no network.
 */
class TorStatusHonestTest {
    private val root: File = listOf(File("."), File("..")).first { File(it, "scripts/ui_checks.sh").isFile }
    private fun read(p: String) = File(root, p).readText()

    @Test
    fun activeOnlyOnceTorReachedTheNetwork() {
        val vm = read("app/src/main/java/com/noslop/app/ui/NoSlopViewModel.kt")
        val block = vm.substringAfter("NOSLOP_TOR_STATUS_HONEST_V1").substringBefore("refreshTorStatus()")
        assertTrue(block.contains("if (state == TorState.READY && !_torReadyState.value.first)"))
        assertTrue(block.contains("} else if (state == TorState.PROXY_READY) {"))
        assertTrue(block.contains("_torReadyState.value = Pair(false, \"Connecting to the Tor network…\")"))
        assertFalse("PROXY_READY must not set Active", Regex("""PROXY_READY\)\s*\{\s*retryCount = 0\s*if \(!_torReadyState""").containsMatchIn(vm))
    }

    @Test
    fun settingsShowsConnectingWhileTorStarts() {
        val s = read("app/src/main/java/com/noslop/app/ui/tabs/SettingsTab.kt")
        assertTrue(s.contains("val torDaemonState by com.noslop.app.tor.TorService.torState.collectAsState()"))
        assertTrue(s.contains("torConnecting -> \"Connecting to Tor\".tr"))
        assertTrue(s.contains("torConnecting -> TemporaryAmber"))
        assertFalse(s.contains("text = if (torState.first) \"Active Tor Proxy\".tr else \"Tor Disconnected\".tr"))
    }

    @Test
    fun theCheckScriptsStopTheOtherBuildAndNameAMissingNetwork() {
        val ui = read("scripts/ui_checks.sh")
        assertTrue(ui.contains("adb -s \"\$d\" shell am force-stop \"\$OTHER_PKG\""))
        assertTrue(ui.contains("flow \"\$d\" \"\${p}tor-\$l\" \"14\" common/wait_tor.yaml || { no_network_hint \"\$d\"; return 1; }"))
        assertTrue(ui.contains("grep -q \"Network is unreachable\""))
        val dc = read("scripts/device_checks.sh")
        assertTrue(dc.contains("elif grep -q \"Network is unreachable\" < <(our_lines); then"))
        assertTrue(dc.contains("SH am force-stop com.noslop.app.debug"))
    }
}
