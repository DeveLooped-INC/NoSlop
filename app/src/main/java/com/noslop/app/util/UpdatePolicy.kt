package com.noslop.app.util

import com.noslop.app.BuildConfig
import com.noslop.app.ClearnetFeature
import com.noslop.app.HubFeature

/** One file attached to a GitHub release. */
internal data class ReleaseFile(val name: String, val url: String)

/**
 * What an update needs from a release. [onlyApk]: the release has one APK, so a digest written in its notes
 * can only be that APK's (with eight APKs, NOSLOP_FLAVOUR_UPDATES_V1, it could be any of them).
 */
internal data class ReleaseFiles(val apkUrl: String, val checksumUrl: String?, val onlyApk: Boolean = true)

/**
 * --- NOSLOP_GITHUB_UPDATES_V1 ---
 * The GitHub build takes updates from GitHub alone. The checker used to read noslop.me first and only
 * asked GitHub when that failed, so a release's .sha256 file was never read while the website listed the
 * APK. The website runs on a laptop behind a 5G link; GitHub is the more reliable place to ask.
 */
internal object UpdatePolicy {
    /** Tries per check, each on its own Tor circuit: GitHub limits unauthenticated calls by exit IP. */
    const val GITHUB_ATTEMPTS = 3

    /** The app checks on every return to the foreground, and that must not spend the API allowance. */
    const val MIN_CHECK_INTERVAL_MS = 60L * 60 * 1000

    private val SHA256_REGEX = Regex("""\b[0-9a-fA-F]{64}\b""")

    /**
     * A known update without its checksum can't be downloaded, so that is always worth asking about
     * again. A clock set backwards also counts as due.
     */
    fun isCheckDue(lastCheckMs: Long?, nowMs: Long, waitingForChecksum: Boolean): Boolean =
        waitingForChecksum || lastCheckMs == null || nowMs < lastCheckMs ||
            nowMs - lastCheckMs >= MIN_CHECK_INTERVAL_MS

    /** Whether the file already in the Download folder is the update on offer. */
    fun isReadyToInstall(savedVersion: String?, latestVersion: String?): Boolean =
        savedVersion != null && savedVersion == latestVersion

    // --- NOSLOP_FLAVOUR_UPDATES_V1 ---
    // A GitHub release carries eight APKs, one per build: NoSlop-<version>-<flavour>.apk, each with its
    // .sha256 (the owner's release.sh names them, NOSLOP_FLAVOUR_NAMES_V1; keep the two in step). An app
    // downloads only its own build's APK: a mesh-only app must not turn into a HUB + Clearnet one by
    // updating, and a debug app (another package, another signing key) can't install a release APK.

    /** A build's flavour: "release" or "debug", then "-HUB" and/or "-Clearnet" when the build has them. */
    fun flavourOf(debug: Boolean, hub: Boolean, clearnet: Boolean): String =
        (if (debug) "debug" else "release") + (if (hub) "-HUB" else "") + (if (clearnet) "-Clearnet" else "")

    /** This app's own flavour. */
    val installed: String
        get() = flavourOf(BuildConfig.DEBUG, HubFeature.enabled, ClearnetFeature.enabled)

    /**
     * NOSLOP_BUILD_NAME_V1: a build's name for people, as About NoSlop shows it. Every build has the mesh.
     * Product names, so not translated.
     */
    fun buildName(debug: Boolean, hub: Boolean, clearnet: Boolean): String =
        "Mesh" + (if (hub) " + HUB" else "") + (if (clearnet) " + Clearnet" else "") + (if (debug) " (debug)" else "")

    /** This app's own build name. */
    val installedName: String
        get() = buildName(BuildConfig.DEBUG, HubFeature.enabled, ClearnetFeature.enabled)

    /** The name release.sh gives a build's APK, and the name the update is saved under. */
    fun apkName(version: String, flavour: String): String = "NoSlop-$version-$flavour.apk"

    /**
     * The APK of [flavour], with the checksum named after it (or the release's only checksum). Null when the
     * release has no APK of that build: then there is no update for it, rather than another build's APK.
     */
    fun chooseFiles(files: List<ReleaseFile>, flavour: String): ReleaseFiles? {
        val apks = files.filter { it.name.endsWith(".apk") }
        val apk = apks.firstOrNull { it.name.endsWith("-$flavour.apk") } ?: return null
        val checksums = files.filter { it.name.endsWith(".sha256") }
        val checksum = checksums.firstOrNull { it.name == "${apk.name}.sha256" } ?: checksums.singleOrNull()
        return ReleaseFiles(apk.url, checksum?.url, onlyApk = apks.size == 1)
    }

    /** Handles a bare digest, `sha256sum` output and release notes that quote a digest. */
    fun digestIn(text: String): String? = SHA256_REGEX.find(text)?.value?.lowercase()

    /**
     * --- NOSLOP_UPDATE_CERT_FAIL_CLOSED_V1 ---
     * Is the downloaded APK signed by the installed app's key? Until 0.8.7 an empty list on either
     * side (certificates that couldn't be read) was logged as "Skipping cert check" and the update went
     * through. Now that is [CertCheck.UNREADABLE] and the update is refused like a mismatch: the check
     * is the only thing tying a download to this app's developer, so it must not pass by failing.
     */
    fun certCheck(installed: List<ByteArray>, archive: List<ByteArray>): CertCheck = when {
        installed.isEmpty() || archive.isEmpty() -> CertCheck.UNREADABLE
        archive.any { a -> installed.any { i -> java.security.MessageDigest.isEqual(a, i) } } -> CertCheck.MATCH
        else -> CertCheck.MISMATCH
    }

    /**
     * NOSLOP_UPDATE_DOWNLOAD_DIR_V1: the file on disk must still be the whole download before it is checked.
     * (Android may empty an app's cache folder at any time; the download was kept there until 0.8.7 and
     * vanished mid-download on a phone short of space, 2026-12-06.)
     */
    fun downloadStillIntact(exists: Boolean, lengthOnDisk: Long, bytesWritten: Long): Boolean =
        exists && bytesWritten > 0 && lengthOnDisk == bytesWritten
}

internal enum class CertCheck { MATCH, MISMATCH, UNREADABLE }
