package com.github.shekohex.whisperpp.bubble

/**
 * Horizontal position of the mic: its distance [inset] in px from the screen edge it is anchored to.
 * Anchoring to the nearer edge lets the side buttons and the caption grow towards the middle of the
 * screen, so the mic never moves under the finger when they appear.
 */
internal data class BubblePlacement(val anchoredLeft: Boolean, val inset: Int) {
    /** Follows a finger that moved [dx] px to the right, keeping the mic on screen. */
    fun draggedBy(dx: Float, screenWidth: Int, micWidth: Int): BubblePlacement {
        val moved = if (anchoredLeft) inset + dx else inset - dx
        return copy(inset = moved.toInt().coerceIn(0, maxInset(screenWidth, micWidth)))
    }

    /** The same spot, anchored to whichever edge is nearer. */
    fun reanchored(screenWidth: Int, micWidth: Int): BubblePlacement {
        val max = maxInset(screenWidth, micWidth)
        val current = inset.coerceIn(0, max)
        val opposite = max - current
        return if (opposite < current) BubblePlacement(!anchoredLeft, opposite) else copy(inset = current)
    }

    private fun maxInset(screenWidth: Int, micWidth: Int): Int = (screenWidth - micWidth).coerceAtLeast(0)
}

/** Top of a caption [captionHeight] px high: above buttons that start at [buttonsTop], or below them when it does not fit. */
internal fun captionTop(buttonsTop: Int, buttonsHeight: Int, captionHeight: Int, gap: Int): Int {
    val above = buttonsTop - gap - captionHeight
    return if (above >= 0) above else buttonsTop + buttonsHeight + gap
}
