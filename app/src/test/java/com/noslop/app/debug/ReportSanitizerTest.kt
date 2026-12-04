// FILE: app/src/test/java/com/noslop/app/debug/ReportSanitizerTest.kt
package com.noslop.app.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOSLOP_REPORT_SANITIZER_V1 */
class ReportSanitizerTest {

    private fun clean(s: String) = ReportSanitizer.sanitize(s)

    @Test
    fun onionAddressesGoEntirely_wholeOrAsLoggerLeftThem() {
        val whole = "abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwx.onion"
        assertEquals("peer [onion] offline", clean("peer $whole offline"))
        assertEquals("peer [onion] offline", clean("peer abcdef...uvwx.onion offline"))
    }

    @Test
    fun keysAndDigestsGoEntirely() {
        assertEquals("key [key] bad", clean("key AbCdEfGh…[44b64] bad"))
        assertEquals("key [key]", clean("key AbCdEfGhIjKlMnOpQrStUvWxYz0123456789+/AbCdE="))
        assertEquals("id [hash] seen", clean("id 0a1b2c3d4e5f… seen"))
        assertEquals("sha [hash]", clean("sha " + "ab".repeat(32)))
    }

    @Test
    fun addressesAndLoginsGo_loopbackStays() {
        assertEquals("ssh [user@host] failed", clean("ssh pi@192.168.0.22 failed"))
        assertEquals("mail [user@host]", clean("mail someone@example.com"))
        assertEquals("hub [ip]:22 down", clean("hub 10.0.0.5:22 down"))
        assertEquals("socks 127.0.0.1:29603 ok", clean("socks 127.0.0.1:29603 ok"))
        assertEquals("v6 [ip] up", clean("v6 2001:db8:85a3:0:0:8a2e:370:7334 up"))
        assertEquals("v6 [ip] up", clean("v6 fe80::1c2b:3a4d up"))
    }

    @Test
    fun aTimestampIsNotAnAddress() {
        val line = "[2026-12-04 08:36:12.345] [WARN] [VIDEO] stall"
        assertEquals(line, clean(line))
    }

    @Test
    fun urlsKeepOnlyTheirOrigin_localFilesGo() {
        assertEquals("GET https://rr3.googlevideo.com/… 403", clean("GET https://rr3.googlevideo.com/videoplayback?ip=1.2.3.4&id=x 403"))
        assertEquals("open [uri] failed", clean("open content://media/external/images/1234 failed"))
        assertEquals("write [path]", clean("write /storage/emulated/0/Download/my_secret.png"))
    }

    @Test
    fun ordinaryLinesAreLeftAlone() {
        val line = "[2026-12-04 08:36:12.345] [ERROR] [GITHUB] Relay submit failed: HTTP 502 (v0.8.3-alpha)"
        assertEquals(line, clean(line))
        assertFalse(clean("com.noslop.app.ui.PreloadManager.claim").contains("["))
        assertTrue(clean("ip=1.2.3.4").contains("[ip]"))
    }
}
