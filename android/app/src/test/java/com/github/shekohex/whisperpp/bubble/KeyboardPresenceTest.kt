package com.github.shekohex.whisperpp.bubble

import android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
import android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
import android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardPresenceTest {
    @Test
    fun shownWhileTheKeyboardWindowIsUp() {
        assertTrue(KeyboardPresence.isShown(listOf(TYPE_APPLICATION, TYPE_INPUT_METHOD), hardwareKeyboard = false))
    }

    @Test
    fun hiddenOnceTheKeyboardWindowIsGone() {
        assertFalse(KeyboardPresence.isShown(listOf(TYPE_ACCESSIBILITY_OVERLAY, TYPE_APPLICATION), hardwareKeyboard = false))
    }

    @Test
    fun hardwareKeyboardNeedsNoKeyboardWindow() {
        assertTrue(KeyboardPresence.isShown(listOf(TYPE_APPLICATION), hardwareKeyboard = true))
    }

    @Test
    fun unknownWindowsDoNotHideTheBubble() {
        assertTrue(KeyboardPresence.isShown(emptyList(), hardwareKeyboard = false))
    }
}
