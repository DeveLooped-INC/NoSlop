package com.noslop.app.feeds.api

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_YT_VISIONOS_V1 / NOSLOP_YT_VISITOR_DATA_V1 — from about 2026-12-08 no YouTube video started.
 * VISIONOS with visitor data is asked first and plays as HLS; the clients that can only answer OK with
 * nothing playable are gone; each circuit gets its own visitor id.
 */
class YouTubeVisionOsTest {

    private val src: File = listOf(File("src/main/java/com/noslop/app"), File("app/src/main/java/com/noslop/app"))
        .first { it.isDirectory }
    private val client get() = File(src, "feeds/api/YouTubeInternalClient.kt").readText()

    private val hls = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/id/abc/file/index.m3u8"

    @Test
    fun visitorDataIsFoundInSwJsData() {
        val body = ")]}'\n[[\"yt.sw.adr\",null,[[[\"en\",\"US\",null,null,null,null,null,null,null,null,null,null,null," +
            "\"CgtHV3VDWDdRbVRrcyiAgOS7BjIKCgJBVRIEGgAgSQ%3D%3D\",null]]]]]"
        assertEquals("CgtHV3VDWDdRbVRrcyiAgOS7BjIKCgJBVRIEGgAgSQ%3D%3D", YouTubeVisitorData.parse(body))
        assertNull(YouTubeVisitorData.parse(")]}'\n[[\"yt.sw.adr\",null,[]]]"))
        assertNull("too short to be one", YouTubeVisitorData.parse("\"Cgabc\""))
    }

    @Test
    fun visitorDataIsFoundInARefusedAnswer() {
        val refused = JsonParser.parseString(
            """{"responseContext":{"visitorData":"CgtsY2dYQmFZdDhBYyiAgOS7Bg%3D%3D"},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
        ).asJsonObject
        assertEquals("CgtsY2dYQmFZdDhBYyiAgOS7Bg%3D%3D", YouTubeVisitorData.fromAnswer(refused))
        assertNull(YouTubeVisitorData.fromAnswer(JsonParser.parseString("""{"responseContext":{}}""").asJsonObject))
        assertNull(YouTubeVisitorData.fromAnswer(null))
    }

    @Test
    fun eachCircuitKeepsItsOwnVisitorDataForAWhile() {
        YouTubeVisitorData.clearForTests()
        YouTubeVisitorData.remember("yt_abc_0", "CgOne", now = 1_000L)
        assertEquals("CgOne", YouTubeVisitorData.cached("yt_abc_0", now = 2_000L))
        assertNull("never lent to another circuit", YouTubeVisitorData.cached("yt_abc_1", now = 2_000L))
        assertNull("forgotten after the TTL", YouTubeVisitorData.cached("yt_abc_0", now = 1_000L + YouTubeVisitorData.TTL_MS + 1))
        for (i in 0..YouTubeVisitorData.MAX_KEPT + 10) YouTubeVisitorData.remember("c$i", "Cg$i", now = 5_000L + i)
        assertNull("the oldest go first", YouTubeVisitorData.cached("c0", now = 6_000L))
        assertEquals("Cg${YouTubeVisitorData.MAX_KEPT + 10}", YouTubeVisitorData.cached("c${YouTubeVisitorData.MAX_KEPT + 10}", now = 6_000L))
        YouTubeVisitorData.clearForTests()
    }

    @Test
    fun theVisionOsRequestCarriesItsDeviceAndTheVisitorData() {
        val with = YouTubeInternalClient.buildPlayerPayload("aqz-KE-bpKQ", YouTubeInternalClient.VISIONOS_CLIENT, "CgVisitor")
        val c = with.getAsJsonObject("context").getAsJsonObject("client")
        assertEquals("VISIONOS", c.get("clientName").asString)
        assertEquals("1.02", c.get("clientVersion").asString)
        assertEquals("RealityDevice17,1", c.get("deviceModel").asString)
        assertEquals("visionOS", c.get("osName").asString)
        assertEquals("CgVisitor", c.get("visitorData").asString)
        assertEquals("aqz-KE-bpKQ", with.get("videoId").asString)
        assertTrue(with.has("playbackContext"))
        val without = YouTubeInternalClient.buildPlayerPayload("aqz-KE-bpKQ", YouTubeInternalClient.VISIONOS_CLIENT, null)
        assertFalse(without.getAsJsonObject("context").getAsJsonObject("client").has("visitorData"))
        assertEquals("101", YouTubeInternalClient.VISIONOS_CLIENT.clientId)
    }

    @Test
    fun anHlsOnlyAnswerResolvesToItsManifest() {
        val answer = JsonParser.parseString(
            """{"playabilityStatus":{"status":"OK"},"streamingData":{"hlsManifestUrl":"$hls","adaptiveFormats":[{"itag":135}]}}"""
        ).asJsonObject
        assertEquals(hls, YouTubeInternalClient.extractUrlFromPlayerResponse(answer, "low", isTor = true))
        assertEquals(hls, YouTubeInternalClient.extractUrlFromPlayerResponse(answer, "high", isTor = false))
        val sabrOnly = JsonParser.parseString(
            """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"itag":135},{"itag":140}],"serverAbrStreamingUrl":"https://x"}}"""
        ).asJsonObject
        assertNull("adaptive formats without addresses are nothing to play", YouTubeInternalClient.extractUrlFromPlayerResponse(sabrOnly, "low", isTor = false))
    }

    @Test
    fun visionOsIsAskedFirstWithVisitorDataPerCircuit() {
        val text = client
        val roster = text.substringAfter("val configs = YouTubePlayability.winnerFirst(listOf(").substringBefore(")) { it.clientName == lastWinningClient }")
        val names = Regex("""InnerTubeClientConfig\(\s*"([A-Z0-9_]+)"""").findAll(roster).map { it.groupValues[1] }.toList()
        assertTrue(roster.trimStart().startsWith("VISIONOS_CLIENT,"))
        assertEquals(listOf("TVHTML5"), names)
        for (gone in listOf("\"IOS\"", "\"ANDROID\"", "\"ANDROID_VR\"", "\"TVHTML5_SIMPLY_EMBEDDED_PLAYER\"")) {
            assertFalse("$gone is not asked any more", text.contains("InnerTubeClientConfig($gone") || text.contains("$gone ->"))
        }
        assertTrue(text.contains("visitorDataFor(videoId, currentStreamId, activePlayerClient)"))
        assertTrue("a dead circuit moves on at once", text.substringAfter("visitorDataFor(videoId, currentStreamId, activePlayerClient)").substringBefore("var refusedThisAttempt").contains("continue"))
        assertTrue(text.contains("playerRequest(videoId, config, visitorData)"))
        assertTrue(text.contains("requestBuilder.header(\"X-Goog-Visitor-Id\", visitorData)"))
        val helper = File(src, "feeds/api/YouTubeVisitorData.kt").readText()
        assertFalse("the visitor id is never logged", Regex("""Logger\.\w+\([^)]*\$\{?(value|visitorData|learned)""").containsMatchIn(helper + text))
    }
}
