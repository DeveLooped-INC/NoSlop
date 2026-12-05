// FILE: app/src/main/java/com/noslop/app/ui/ArticleRequestPolicy.kt
package com.noslop.app.ui

import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/*
 * --- NOSLOP_ARTICLE_BLOCKING_V1 ---
 * Which requests the in-app article view lets through. Only used with Route Clearnet via Tor off:
 * with it on, the article view is never shown (C04, MediaComponents.ArticleWebViewDialog).
 *
 * Owner decision B (2026-12-04): block third-party scripts and iframes plus a small built-in list of
 * tracker hosts; allow third-party images. Third-party stylesheets, fonts and audio/video are allowed
 * too, so pages keep their layout (most sites load CSS and fonts from a CDN on another domain); a
 * third-party request whose kind can't be told (XHR, fetch, beacons, a script without a .js name)
 * is blocked. Requests to the page's own site are never filtered; its scripts still run only when
 * the user turns JavaScript on (off by default).
 *
 * Pure Kotlin (no Android types) so it can be tested on the JVM. The client in MediaComponents
 * calls [decide] from shouldInterceptRequest, which runs on a WebView background thread.
 *
 * Known limits (TECHNICAL_REFERENCE §16.75): the site is an approximation of the registrable domain
 * (last two labels, three under a two-letter country code with a common second level such as co.uk);
 * redirects of a subresource are not seen again; a service worker started by a page with JavaScript
 * on is not filtered.
 */
internal object ArticleRequestPolicy {

    enum class Kind { IMAGE, STYLE, FONT, MEDIA, SCRIPT, FRAME, OTHER }

    enum class Reason {
        NOT_HTTP,
        FIRST_PARTY,
        THIRD_PARTY_ALLOWED,
        TRACKER,
        THIRD_PARTY_SCRIPT,
        THIRD_PARTY_FRAME,
        THIRD_PARTY_OTHER
    }

    data class Verdict(val blocked: Boolean, val kind: Kind, val reason: Reason)

    /**
     * Built-in tracker and ad hosts, blocked as third parties whatever the request kind (a tracking
     * pixel is an image). An entry matches itself and its subdomains. Kept small on purpose; it is
     * not a full block list.
     */
    val TRACKER_HOSTS: Set<String> = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "googletagmanager.com",
        "googletagservices.com", "google-analytics.com", "adservice.google.com",
        "connect.facebook.net", "facebook.com", // facebook.com/tr is the Meta pixel; iframes are blocked anyway
        "analytics.twitter.com", "ads-twitter.com", "bat.bing.com", "clarity.ms",
        "scorecardresearch.com", "quantserve.com", "quantcount.com", "chartbeat.com", "chartbeat.net",
        "hotjar.com", "hotjar.io", "mixpanel.com", "segment.io", "cdn.segment.com", "amplitude.com",
        "parsely.com", "parse.ly", "nr-data.net", "js-agent.newrelic.com", "optimizely.com",
        "taboola.com", "outbrain.com", "zemanta.com", "criteo.com", "criteo.net", "adnxs.com",
        "rubiconproject.com", "pubmatic.com", "openx.net", "casalemedia.com", "amazon-adsystem.com",
        "moatads.com", "krxd.net", "bluekai.com", "demdex.net", "omtrdc.net", "everesttech.net",
        "adsrvr.org", "bidswitch.net", "3lift.com", "sharethrough.com", "teads.tv", "yieldmo.com",
        "media.net", "adform.net", "smartadserver.com"
    )

    /** Second-level labels that sit under a two-letter country code as part of the public suffix. */
    private val COUNTRY_SECOND_LEVELS = setOf(
        "co", "com", "net", "org", "gov", "edu", "ac", "ne", "or", "go", "gob", "mil", "nic", "ltd", "plc", "sch", "gv", "info", "biz"
    )

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "svg", "ico", "bmp", "apng")
    private val FONT_EXT = setOf("woff", "woff2", "ttf", "otf", "eot")
    private val MEDIA_EXT = setOf("mp4", "webm", "m4v", "mov", "mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac", "m3u8", "mpd")
    private val SCRIPT_EXT = setOf("js", "mjs", "cjs")

    /** The decision for one subresource of a page on [pageSite] (from [siteOf]; null if unknown). */
    fun decide(pageSite: String?, requestUrl: String, headers: Map<String, String>): Verdict {
        val kind = kindOf(requestUrl, headers)
        val scheme = requestUrl.substringBefore(':', "").lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return Verdict(false, kind, Reason.NOT_HTTP)
        val host = hostOf(requestUrl) ?: return Verdict(true, kind, Reason.THIRD_PARTY_OTHER)
        val site = siteOfHost(host)
        if (pageSite != null && site == pageSite) return Verdict(false, kind, Reason.FIRST_PARTY)
        if (isTrackerHost(host)) return Verdict(true, kind, Reason.TRACKER)
        return when (kind) {
            Kind.IMAGE, Kind.STYLE, Kind.FONT, Kind.MEDIA -> Verdict(false, kind, Reason.THIRD_PARTY_ALLOWED)
            Kind.SCRIPT -> Verdict(true, kind, Reason.THIRD_PARTY_SCRIPT)
            Kind.FRAME -> Verdict(true, kind, Reason.THIRD_PARTY_FRAME)
            Kind.OTHER -> Verdict(true, kind, Reason.THIRD_PARTY_OTHER)
        }
    }

    /** The site (approximate registrable domain) of a URL, or null when it has no host. */
    fun siteOf(url: String): String? = hostOf(url)?.let { siteOfHost(it) }

    fun isTrackerHost(host: String): Boolean {
        val h = host.lowercase(Locale.ROOT).trimEnd('.')
        return TRACKER_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    /** The lower-case host of an absolute URL, without user info, port or IPv6 brackets. */
    fun hostOf(url: String): String? {
        val afterScheme = url.indexOf("://").takeIf { it > 0 }?.let { url.substring(it + 3) } ?: return null
        var authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        authority = authority.substringAfterLast('@')
        val host = if (authority.startsWith("[")) {
            authority.substringAfter('[').substringBefore(']')
        } else {
            authority.substringBefore(':')
        }
        val h = host.lowercase(Locale.ROOT).trimEnd('.')
        return h.ifEmpty { null }
    }

    fun siteOfHost(host: String): String {
        val h = host.lowercase(Locale.ROOT).trimEnd('.')
        if (isIpLiteral(h)) return h
        val labels = h.split('.').filter { it.isNotEmpty() }
        if (labels.size <= 2) return labels.joinToString(".")
        val tld = labels[labels.size - 1]
        val second = labels[labels.size - 2]
        val keep = if (tld.length == 2 && second in COUNTRY_SECOND_LEVELS) 3 else 2
        return labels.takeLast(keep).joinToString(".")
    }

    private fun isIpLiteral(h: String): Boolean =
        h.contains(':') || (h.isNotEmpty() && h.all { it.isDigit() || it == '.' })

    /**
     * What a request is for. Sec-Fetch-Dest first (when the engine passes it), then the Accept
     * header (images, stylesheets and frames each send their own), then the file extension.
     */
    fun kindOf(url: String, headers: Map<String, String>): Kind {
        val dest = header(headers, "Sec-Fetch-Dest")?.trim()?.lowercase(Locale.ROOT)
        if (dest != null) {
            when (dest) {
                "image" -> return Kind.IMAGE
                "style" -> return Kind.STYLE
                "font" -> return Kind.FONT
                "audio", "video", "track" -> return Kind.MEDIA
                "script", "worker", "sharedworker", "serviceworker", "audioworklet", "paintworklet" -> return Kind.SCRIPT
                "iframe", "frame", "document", "embed", "object", "fencedframe" -> return Kind.FRAME
                // "empty" (fetch/XHR/beacon) and anything new: fall through to the extension below.
            }
        }
        val accept = header(headers, "Accept")?.lowercase(Locale.ROOT).orEmpty()
        when {
            accept.startsWith("image/") -> return Kind.IMAGE
            accept.startsWith("text/css") -> return Kind.STYLE
            accept.startsWith("text/html") || accept.startsWith("application/xhtml") -> return Kind.FRAME
            accept.startsWith("video/") || accept.startsWith("audio/") -> return Kind.MEDIA
        }
        val ext = extensionOf(url)
        return when (ext) {
            in SCRIPT_EXT -> Kind.SCRIPT
            in IMAGE_EXT -> Kind.IMAGE
            "css" -> Kind.STYLE
            in FONT_EXT -> Kind.FONT
            in MEDIA_EXT -> Kind.MEDIA
            "html", "htm", "xhtml" -> Kind.FRAME
            else -> Kind.OTHER
        }
    }

    private fun header(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun extensionOf(url: String): String? {
        val afterScheme = url.indexOf("://").takeIf { it > 0 }?.let { url.substring(it + 3) } ?: url
        val slash = afterScheme.indexOf('/')
        if (slash < 0) return null
        val path = afterScheme.substring(slash).substringBefore('?').substringBefore('#')
        val last = path.substringAfterLast('/')
        val dot = last.lastIndexOf('.')
        if (dot < 0 || dot == last.length - 1) return null
        return last.substring(dot + 1).lowercase(Locale.ROOT)
    }

    /** Counts for one article view, logged once when it closes (no hosts or URLs). */
    class Stats {
        val allowed = AtomicInteger(0)
        val trackers = AtomicInteger(0)
        val scripts = AtomicInteger(0)
        val frames = AtomicInteger(0)
        val other = AtomicInteger(0)

        fun record(v: Verdict) {
            when {
                !v.blocked -> allowed.incrementAndGet()
                v.reason == Reason.TRACKER -> trackers.incrementAndGet()
                v.reason == Reason.THIRD_PARTY_SCRIPT -> scripts.incrementAndGet()
                v.reason == Reason.THIRD_PARTY_FRAME -> frames.incrementAndGet()
                else -> other.incrementAndGet()
            }
        }

        val blockedTotal: Int get() = trackers.get() + scripts.get() + frames.get() + other.get()

        fun summary(): String =
            "blocked ${blockedTotal} (trackers ${trackers.get()}, third-party scripts ${scripts.get()}, " +
                "frames ${frames.get()}, other ${other.get()}), allowed ${allowed.get()}"
    }
}
