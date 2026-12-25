package com.noslop.app.feeds.api

import com.google.gson.JsonObject
import com.noslop.app.debug.Logger
import java.util.concurrent.ConcurrentHashMap

/**
 * --- NOSLOP_YT_VISITOR_DATA_V1 ---
 * YouTube's visitor id ("visitorData"). Since December 2026 the player endpoint refuses the VISIONOS client
 * ("Sign in to confirm you're not a bot") unless the request carries one, as YouTube's own apps send.
 *
 * It works like a cookie: requests that carry the same id are tied together. So one is fetched for each
 * stream circuit over Tor (for each video with Tor off), over that circuit's own client, kept only in
 * memory and only for [TTL_MS], and never sent on another circuit: that would link circuits that stream
 * isolation keeps apart. The value is never logged.
 */
internal object YouTubeVisitorData {
    private const val TAG = "YT_INTERNAL_API"
    private const val SW_JS_DATA = "https://www.youtube.com/sw.js_data"
    internal const val TTL_MS = 30 * 60_000L
    internal const val MAX_KEPT = 200

    // In sw.js_data the id is a quoted protobuf in URL-safe base64; they all start "Cg".
    private val pattern = Regex("\"(Cg[A-Za-z0-9_\\-%=]{20,})\"")

    private data class Entry(val value: String, val at: Long)
    private val byCircuit = ConcurrentHashMap<String, Entry>()

    /** The visitor id in an sw.js_data answer, or null. */
    fun parse(body: String): String? = pattern.find(body)?.groupValues?.get(1)

    /** The visitor id YouTube put in a player answer's responseContext, or null. */
    fun fromAnswer(root: JsonObject?): String? {
        val value = root?.getAsJsonObject("responseContext")?.get("visitorData") ?: return null
        if (!value.isJsonPrimitive) return null
        return value.asString.takeIf { it.isNotBlank() }
    }

    fun cached(circuit: String, now: Long = System.currentTimeMillis()): String? {
        val entry = byCircuit[circuit] ?: return null
        if (now - entry.at > TTL_MS) {
            byCircuit.remove(circuit, entry)
            return null
        }
        return entry.value
    }

    fun remember(circuit: String, value: String, now: Long = System.currentTimeMillis()) {
        if (byCircuit.size >= MAX_KEPT) {
            byCircuit.entries.removeIf { now - it.value.at > TTL_MS }
            if (byCircuit.size >= MAX_KEPT) {
                byCircuit.entries.minByOrNull { it.value.at }?.let { byCircuit.remove(it.key) }
            }
        }
        byCircuit[circuit] = Entry(value, now)
    }

    internal fun clearForTests() = byCircuit.clear()

    /**
     * Fetches a visitor id from sw.js_data over [client] (the circuit that will ask for the player). Null when
     * the answer has none; a network failure (a dead circuit) is thrown, so the caller can move on at once.
     */
    @Throws(java.io.IOException::class)
    fun fetch(client: okhttp3.OkHttpClient): String? {
        val request = okhttp3.Request.Builder()
            .url(SW_JS_DATA)
            .header("User-Agent", com.noslop.app.net.NoSlopUserAgent.BROWSER)
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) Logger.warn(TAG, "sw.js_data answered HTTP ${response.code}")
            if (response.isSuccessful) parse(response.body?.string().orEmpty()) else null
        }
    }
}
