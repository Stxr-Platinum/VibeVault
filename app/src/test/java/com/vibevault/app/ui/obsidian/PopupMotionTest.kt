package com.vibevault.app.ui.obsidian

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupMotionTest {
    private val closed = popupFrame(0f, true)
    private val open = popupFrame(500f, true)

    @Test fun `the button comes back only once the popup has its exact bounds`() {
        val from = PopupMorphSample(open, 0f)
        assertTrue(popupMorphSample(275f, false, from).frame.height < 0f)
        assertEquals(0f, popupMorphSample(299f, false, from).triggerAlpha, 0f)
        val handoff = popupMorphSample(320f, false, from)
        assertEquals(closed, handoff.frame)
        assertEquals(0.5f, handoff.triggerAlpha, 0f)
        assertEquals(PopupMorphSample(closed, 1f), popupMorphSample(340f, false, from))
    }

    @Test fun `turning around midway does not jump`() {
        for (opening in listOf(true, false)) {
            val midway = popupFrame(109f, !opening)
            assertEquals(midway, popupFrame(0f, opening, midway))
            assertEquals(if (opening) open else closed, popupFrame(500f, opening, midway))
        }
    }

    @Test fun `the popup runs from the button to its full size`() {
        val target = Rect(60f, 300f, 1020f, 1700f)
        val buttons = mapOf(
            PopupAnchor.TOP_END to Rect(900f, 100f, 1020f, 220f),
            PopupAnchor.BOTTOM_CENTER to Rect(700f, 2000f, 820f, 2120f),
        )
        for ((anchor, button) in buttons) {
            for (rtl in listOf(false, true)) {
                assertEquals(button, popupBounds(button, target, closed, anchor, rtl))
                assertEquals(target, popupBounds(button, target, open, anchor, rtl))
            }
        }
    }
}
