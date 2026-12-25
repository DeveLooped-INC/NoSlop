package com.noslop.app.feeds

import com.google.gson.JsonParser
import com.noslop.app.feeds.api.InternetArchiveClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InternetArchiveClientTest {

    private fun field(json: String) = JsonParser.parseString(json)

    @Test
    fun aFieldIsAStringOrTheFirstOfSeveral() {
        assertEquals("Title", InternetArchiveClient.firstText(field("\"Title\"")))
        assertEquals("First", InternetArchiveClient.firstText(field("[\"First\",\"Second\"]")))
        assertNull(InternetArchiveClient.firstText(field("[]")))
        assertNull(InternetArchiveClient.firstText(field("null")))
        assertNull(InternetArchiveClient.firstText(null))
    }

    // NOSLOP_ARCHIVE_PLAYED_DOWN_V1
    @Test
    fun theDefaultListsSkipWhatTheArchivePlaysDown_unlessSwitchedOff() {
        val noReligion = SourceFilters(religion = false)
        assertEquals("mediatype:movies AND -collection:(deemphasize OR loggedin)", InternetArchiveClient.browseQuery("mediatype:movies", noReligion))
        assertEquals("mediatype:movies", InternetArchiveClient.browseQuery("mediatype:movies", noReligion.copy(archivePlayedDown = false)))
        assertEquals(
            "mediatype:movies AND -collection:(spiritualityandreligion OR opensource_religionvideo OR audio_religion OR audio_sermons)",
            InternetArchiveClient.browseQuery("mediatype:movies", SourceFilters(archivePlayedDown = false))
        )
        assertEquals("jazz AND -subject:youtube", InternetArchiveClient.audioQuery("jazz", SourceFilters()))
        assertEquals("jazz", InternetArchiveClient.audioQuery("jazz", SourceFilters(archiveYouTubeCopies = false)))
    }

    @Test
    fun theSummarySaysWhatWasKeptAndWhyTheRestWent() {
        assertEquals(
            "Internet Archive: fetched 7 of 20 results (dropped: YouTube mirror 3, over the lookup cap 10)",
            InternetArchiveClient.fetchSummary(7, 20, mapOf("over the lookup cap" to 10, "YouTube mirror" to 3))
        )
        assertEquals("Internet Archive: fetched 20 of 20 results", InternetArchiveClient.fetchSummary(20, 20, emptyMap()))
    }
}
