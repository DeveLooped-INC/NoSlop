package com.noslop.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOSLOP_HUB_QR_SESSION_ID_V1: only a Hub-issued UUID v4 is ever signed for a QR login. */
class HubQrSessionIdTest {

    @Test
    fun acceptsAHubSessionId() {
        assertTrue(HubFeature.isHubSessionId("3f2a9c1e-5b7d-4e8a-9c21-7d4e5f6a8b90"))
        assertTrue(HubFeature.isHubSessionId("3F2A9C1E-5B7D-4E8A-9C21-7D4E5F6A8B90"))
    }

    @Test
    fun refusesAnythingThatCouldBeASignedPayload() {
        listOf(
            "",
            "post1|comment1|hello|1700000000000",                 // a pipe-joined comment
            "5:post18:comment15:hello13:1700000000000",            // an encodeForSigning() payload
            "3f2a9c1e-5b7d-4e8a-9c21-7d4e5f6a8b90|x",              // a UUID with a tail
            " 3f2a9c1e-5b7d-4e8a-9c21-7d4e5f6a8b90",               // leading space
            "3f2a9c1e-5b7d-1e8a-9c21-7d4e5f6a8b90",                // version 1, not 4
            "3f2a9c1e5b7d4e8a9c217d4e5f6a8b90"                     // no hyphens
        ).forEach { assertFalse("must refuse: '$it'", HubFeature.isHubSessionId(it)) }
    }
}
