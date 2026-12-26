package com.noslop.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NOSLOP_SIDE_BUTTONS_FIT_V1 */
class SideButtonSizeTest {
    private fun size(height: Int, count: Int, reactions: Boolean = false, font: Float = 1f) =
        SideButtonSize.forScreen(screenHeightDp = height, fontScale = font, count = count, hasReactions = reactions)

    @Test
    fun aUsualPhoneKeepsTheUsualButtons() {
        assertEquals(SideButtonSize.NORMAL, size(height = 851, count = 5, reactions = true))
        assertEquals(SideButtonSize.NORMAL, size(height = 740, count = 5))
        assertEquals("a short phone, a clearnet article", SideButtonSize.NORMAL, size(height = 640, count = 4))
    }

    /** React, Video react, Share, Chat, Edit, Delete: one more than before "Video react". */
    @Test
    fun yourOwnMeshVideoOnAShortPhone_getsSmallerButtons() {
        assertEquals(SideButtonSize.COMPACT, size(height = 740, count = 6, reactions = true))
        assertEquals(SideButtonSize.ICONS, size(height = 640, count = 6, reactions = true))
        assertEquals("large text takes room too", SideButtonSize.ICONS, size(height = 740, count = 6, reactions = true, font = 1.5f))
    }

    @Test
    fun whatIsChosenFits_downToASmallPhone() {
        for (height in 640..1000 step 10) for (count in 1..6) for (reactions in listOf(false, true)) for (font in listOf(0.85f, 1f, 1.3f, 2f)) {
            val chosen = size(height, count, reactions, font)
            val room = height - 176 - SideButtonSize.BOTTOM_DP - (if (reactions) 104 else 0)
            assertTrue("$height dp, $count buttons, $reactions, $font: $chosen", chosen.heightOf(count, font) <= room)
        }
    }

    @Test
    fun everyButtonOfTheColumnTakesTheSize() {
        val file = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }.resolve("com/noslop/app/ui/MediaComponents.kt")
        val column = file.readText().substringAfter("fun OverlayInteractions(").substringBefore("fun ClearnetAttachment(")
        val buttons = Regex("""InteractionButton\(\s""").findAll(column).count()
        assertEquals(7, buttons)
        assertEquals(buttons, Regex("""InteractionButton\(\s+size = buttonSize,""").findAll(column).count())
    }
}
