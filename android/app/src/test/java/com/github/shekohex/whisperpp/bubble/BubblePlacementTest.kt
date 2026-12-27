package com.github.shekohex.whisperpp.bubble

import org.junit.Assert.assertEquals
import org.junit.Test

class BubblePlacementTest {
    private val rightEdge = BubblePlacement(anchoredLeft = false, inset = 8)

    @Test
    fun dragFollowsTheFinger_fromEitherEdge() {
        assertEquals(BubblePlacement(false, 108), rightEdge.draggedBy(-100f, SCREEN, MIC))
        assertEquals(BubblePlacement(true, 108), BubblePlacement(true, 8).draggedBy(100f, SCREEN, MIC))
    }

    @Test
    fun dragKeepsTheMicOnScreen() {
        assertEquals(BubblePlacement(false, 0), rightEdge.draggedBy(500f, SCREEN, MIC))
        assertEquals(BubblePlacement(false, SCREEN - MIC), rightEdge.draggedBy(-5000f, SCREEN, MIC))
    }

    @Test
    fun reanchorSwitchesToTheNearerEdge_atTheSameSpot() {
        assertEquals(BubblePlacement(true, 20), BubblePlacement(false, SCREEN - MIC - 20).reanchored(SCREEN, MIC))
        assertEquals(BubblePlacement(false, 20), BubblePlacement(true, SCREEN - MIC - 20).reanchored(SCREEN, MIC))
        assertEquals(rightEdge, rightEdge.reanchored(SCREEN, MIC))
    }

    @Test
    fun reanchorPullsTheMicBack_whenTheScreenGotNarrower() {
        // Unfolded position, then folded to a narrower screen.
        assertEquals(BubblePlacement(false, 0), BubblePlacement(true, 1800).reanchored(SCREEN, MIC))
    }

    private companion object {
        const val SCREEN = 1000
        const val MIC = 100
    }

    @Test
    fun caption_sitsAboveTheButtons_orBelowAtTheTopOfTheScreen() {
        assertEquals(434, captionTop(buttonsTop = 500, buttonsHeight = 56, captionHeight = 60, gap = 6))
        assertEquals(0, captionTop(buttonsTop = 66, buttonsHeight = 56, captionHeight = 60, gap = 6))
        assertEquals(102, captionTop(buttonsTop = 40, buttonsHeight = 56, captionHeight = 60, gap = 6))
    }
}
