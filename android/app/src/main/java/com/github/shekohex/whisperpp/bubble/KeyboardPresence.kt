package com.github.shekohex.whisperpp.bubble

import android.view.accessibility.AccessibilityWindowInfo

/** Decides from the windows on screen whether the user has a keyboard to type with. */
internal object KeyboardPresence {
    /**
     * An empty [windowTypes] means the system did not report windows, which must not hide the bubble for good.
     * With a [hardwareKeyboard] there may be no on-screen keyboard at all, so field focus alone decides.
     */
    fun isShown(windowTypes: List<Int>, hardwareKeyboard: Boolean): Boolean =
        hardwareKeyboard || windowTypes.isEmpty() || AccessibilityWindowInfo.TYPE_INPUT_METHOD in windowTypes
}
