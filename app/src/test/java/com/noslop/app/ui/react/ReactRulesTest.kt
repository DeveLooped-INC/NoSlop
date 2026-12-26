package com.noslop.app.ui.react

import com.noslop.app.data.MeshPost
import com.noslop.app.feeds.api.YouTubeRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_REACT_VIDEO_V1, NOSLOP_PLAY_NO_YOUTUBE_V1 */
class ReactRulesTest {
    private val app: File = listOf(File("."), File("app")).first { File(it, "src/main/java").isDirectory }
    private fun read(p: String) = File(app, "src/main/java/com/noslop/app/$p").readText()

    private fun post(privacy: String, mediaUrl: String?) = MeshPost(
        id = "p", authorPublicKeyB64 = "a", authorHandle = "h", authorTripcode = "t", content = "", timestamp = 1L,
        signature = "s", mediaUrl = mediaUrl, privacy = privacy
    )

    @Test
    fun videoAndSoundCanBeReactedTo_picturesAndTextCannot() {
        assertEquals(ReactRules.Kind.VIDEO, ReactRules.kindOf("video", "http://127.0.0.1:1/media?id=x"))
        assertEquals(ReactRules.Kind.VIDEO, ReactRules.kindOf(null, "https://www.youtube.com/watch?v=aqz-KE-bpKQ"))
        assertEquals(ReactRules.Kind.AUDIO, ReactRules.kindOf("audio", "https://example.org/stream"))
        assertEquals(ReactRules.Kind.AUDIO, ReactRules.kindOf(null, "https://example.org/a.mp3"))
        assertNull(ReactRules.kindOf("image", "https://example.org/a.jpg"))
        assertNull(ReactRules.kindOf(null, "https://example.org/article"))
        assertNull(ReactRules.kindOf("video", null))
    }

    @Test
    fun aReactionToAFriendsOnlyPostStaysWithFriends_andGoesNoFurther() {
        val original = post("friends", "noslop://x.onion/post_20261225-120000.mp4")
        assertTrue(ReactRules.mayReactTo(original))
        val reaction = "noslop://y.onion/post_" + ReactRules.fileName(friendsOnly = true, atMs = 5)
        assertTrue(ReactRules.isFriendsOnlyReaction(reaction))
        assertFalse("friends of friends at most", ReactRules.mayReactTo(post("friends", reaction)))

        val public = "noslop://y.onion/post_" + ReactRules.fileName(friendsOnly = false, atMs = 5)
        assertFalse(ReactRules.isFriendsOnlyReaction(public))
        assertTrue(ReactRules.mayReactTo(post("public", public)))
        assertTrue(ReactRules.mayReactTo(post("friends", public)))
        assertTrue(ReactRules.isReactionFile(ReactRules.fileName(true, 5)) && ReactRules.isReactionFile(ReactRules.fileName(false, 5)))
    }

    @Test
    fun thePostWindowKeepsItSo_alsoWhenEditing() {
        val feed = read("ui/UnifiedFeedTab.kt")
        assertTrue(feed.contains("enabled = !isBusy && !(friendsOnlyReaction && priv == \"public\")"))
        assertTrue(feed.contains("ReactRules.isFriendsOnlyReaction(editingPost?.mediaUrl)"))
        assertTrue("the slide behind is silent, and doesn't pop out", feed.contains("isCurrentSlide && reactTarget == null &&"))
        val cards = read("ui/components/FeedCard.kt")
        assertTrue(cards.contains("ReactRules.mayReactTo(post)"))
        assertTrue(cards.contains("friendsOnly = post.privacy == \"friends\""))
    }

    @Test
    fun theOriginalGoesTheUsualWayToTheInternet_andMeshMediaIsNotKeptInTheClear() {
        val screen = read("ui/react/ReactScreen.kt")
        assertTrue(screen.contains("OkHttpDataSource.Factory(mediaClientFor(url, target.url))"))
        assertTrue(screen.contains("dataSource = if (local) upstream else {"))
        assertTrue("the headset goes on playing", screen.contains("phoneMicrophoneOnly = true"))
    }

    /** NOSLOP_REACT_TAP_V1 */
    @Test
    fun aTapPausesAndResumesTheOriginal_andStartsItAgainAtItsEnd() {
        assertEquals(ReactRules.Tap.PAUSE, ReactRules.onTap(ended = false, wantsToPlay = true))
        assertEquals(ReactRules.Tap.PLAY, ReactRules.onTap(ended = false, wantsToPlay = false))
        assertEquals("Media3's play() does nothing there", ReactRules.Tap.PLAY_AGAIN, ReactRules.onTap(ended = true, wantsToPlay = true))
        assertEquals(ReactRules.Tap.PLAY_AGAIN, ReactRules.onTap(ended = true, wantsToPlay = false))
        val screen = read("ui/react/ReactScreen.kt")
        assertTrue("the picture", screen.contains("detectTapGestures { toggleOriginal() }"))
        assertTrue("the button", screen.contains("onClick = { toggleOriginal() }"))
        assertTrue("the camera's picture lies over it", screen.indexOf("{ toggleOriginal() } },") < screen.indexOf("detectDragGestures {"))
    }

    /** NOSLOP_REACT_FITS_SCREEN_V1: the buttons were below the edge of the screen (2026-12-25). */
    @Test
    fun theScreenKeepsItsButtonsAboveTheNavigationBar() {
        val dialog = read("ui/react/ReactScreen.kt").substringAfter("properties = DialogProperties(").substringBefore("val original = player")
        assertTrue(dialog.substringBefore(")").contains("decorFitsSystemWindows = false"))
        assertTrue(dialog.contains(".safeDrawingPadding()"))
        assertTrue(ReactRules.hasRoomForHints(640))
        assertFalse("a phone on its side", ReactRules.hasRoomForHints(360))
    }

    @Test
    fun youTubeIsNotInThePlayBuild() {
        assertEquals("as the build says, in both flavours", com.noslop.app.BuildConfig.ENABLE_YOUTUBE, YouTubeRoute.inThisBuild)
        assertFalse(YouTubeRoute.available(useTorForClearnet = false, inBuild = false))
        val youTube = "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
        assertFalse(ReactRules.isReachable(youTube, youTubeAvailable = false))
        assertTrue(ReactRules.isReachable(youTube, youTubeAvailable = true))
        assertTrue(ReactRules.isReachable("https://example.org/a.mp4", youTubeAvailable = false))
        val gradle = File(app, "build.gradle.kts").readText()
        assertTrue(gradle.substringAfter("create(\"play\")").substringBefore("create(\"github\")").contains("\"ENABLE_YOUTUBE\", \"false\""))
        assertTrue(gradle.substringAfter("create(\"github\")").contains("\"ENABLE_YOUTUBE\", \"true\""))
        assertTrue("channel search asks YouTube too", read("feeds/api/YouTubeInternalClient.kt").contains("if (!YouTubeRoute.inThisBuild) emptyList()"))
        assertTrue(read("ui/tabs/SettingsTab.kt").contains("if (!com.noslop.app.ContentFilterLock.locked) Card("))
    }
}
