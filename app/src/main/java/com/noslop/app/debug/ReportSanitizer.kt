// FILE: app/src/main/java/com/noslop/app/debug/ReportSanitizer.kt
package com.noslop.app.debug

/**
 * --- NOSLOP_REPORT_SANITIZER_V1 ---
 * A last pass over log lines before they leave the device in a bug report.
 *
 * [Logger] already scrubs what it stores in release builds, but it keeps parts of each value so a user
 * reading their own log can match lines up (6+4 characters of an onion address, 8 of a key, 12 of a
 * digest), and a build with SHOW_SENSITIVE_LOGS (every debug build) stores everything raw. A report can
 * end up on a public GitHub issue, so here every one of those goes entirely, whatever the build, along
 * with things the Logger never looked for: IP addresses, user@host pairs and e-mail addresses, and
 * local file or content URIs.
 *
 * Kept on purpose: loopback addresses (127.x, ::1), which only say which local port was used, and the
 * origin of http(s) URLs (scheme://host/…), which says which source failed and nothing about what the
 * user looked at.
 *
 * Pure Kotlin, no Android, so it is tested directly (ReportSanitizerTest).
 */
object ReportSanitizer {

    // Onion addresses, whole (56 chars) or as Logger leaves them ("abcdef...wxyz.onion").
    private val onion = Regex("""\b[a-z2-7]{1,56}(?:\.\.\.[a-z2-7]{1,56})?\.onion\b""", RegexOption.IGNORE_CASE)

    // Base64 as Logger leaves it ("AbCdEfGh…[44b64]"), then any long Base64 or Base58 left whole.
    private val loggedBase64 = Regex("""[A-Za-z0-9+/]{1,8}…\[\d+b64]""")
    // Needs a character hex doesn't have, so a long hex digest is left to [hex].
    private val base64 = Regex("""\b(?=[A-Za-z0-9+/]*[g-zG-Z+/])[A-Za-z0-9+/]{40,}={0,2}""")

    // Hex digests as Logger leaves them ("0a1b2c3d4e5f…"), then any 32+ hex run left whole.
    private val loggedHex = Regex("""\b[0-9a-f]{12}…""", RegexOption.IGNORE_CASE)
    private val hex = Regex("""\b[0-9a-f]{32,}\b""", RegexOption.IGNORE_CASE)

    // user@host, which also covers e-mail addresses and ssh logins.
    private val userAtHost = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\b""")

    private val ipv4 = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")

    // Four or more groups, so "08:36:12" in a timestamp is not taken for an address.
    private val ipv6Full = Regex("""(?<![\w:])(?:[0-9a-f]{1,4}:){3,7}[0-9a-f]{1,4}(?![\w:])""", RegexOption.IGNORE_CASE)
    private val ipv6Compressed = Regex("""(?<![\w:])(?:[0-9a-f]{1,4}:){1,6}:(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){0,5})?(?![\w:])""", RegexOption.IGNORE_CASE)

    // Local files and content providers name what the user picked or saved.
    private val localUri = Regex("""\b(?:content|file)://\S+""", RegexOption.IGNORE_CASE)
    private val storagePath = Regex("""(?:/storage/|/sdcard/|/data/user/\d+/|/data/data/)\S+""")

    // Anything after the host in a URL; Logger does this in release builds only.
    private val urlPath = Regex("""\b(https?|wss?|socks5h?)://([^/?#\s]+)[/?#][^\s"'()<>]*""", RegexOption.IGNORE_CASE)

    fun sanitize(text: String): String {
        var out = text
        out = localUri.replace(out, "[uri]")
        out = storagePath.replace(out, "[path]")
        out = urlPath.replace(out) { m -> "${m.groupValues[1]}://${m.groupValues[2]}/…" }
        out = onion.replace(out, "[onion]")
        out = loggedBase64.replace(out, "[key]")
        out = loggedHex.replace(out, "[hash]")
        out = base64.replace(out, "[key]")
        out = hex.replace(out, "[hash]")
        out = userAtHost.replace(out, "[user@host]")
        out = ipv4.replace(out) { m -> if (m.value.startsWith("127.") || m.value == "0.0.0.0") m.value else "[ip]" }
        out = ipv6Full.replace(out, "[ip]")
        out = ipv6Compressed.replace(out) { m -> if (m.value == "::1") m.value else "[ip]" }
        return out
    }
}
