package com.github.shekohex.whisperpp.bubble

import android.accessibilityservice.InputMethod
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.SurroundingText
import androidx.annotation.RequiresApi

/**
 * Lets the dictation code (written against [android.view.inputmethod.InputConnection]) write through an
 * accessibility service's input connection, so dictation works while another keyboard is active.
 *
 * The accessibility connection has no composing region, so composing text is never shown in the field:
 * [setComposingText] only remembers the text and [finishComposingText] commits it once. Live partials
 * are shown in the bubble instead, and the final text lands exactly once (no duplicate inserts).
 * No extracted-text snapshot is reported, so dictations from the bubble have no undo entry.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class AccessibilityInputConnectionAdapter(
    dummyView: View,
    private val target: () -> InputMethod.AccessibilityInputConnection?,
) : BaseInputConnection(dummyView, false) {

    private var pendingComposing: CharSequence? = null

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (target() == null) return false
        pendingComposing = text
        return true
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean = false

    override fun finishComposingText(): Boolean {
        val text = pendingComposing
        pendingComposing = null
        if (text.isNullOrEmpty()) return true
        val ic = target() ?: return false
        return runCatching { ic.commitText(text, 1, null) }.isSuccess
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        pendingComposing = null
        val ic = target() ?: return false
        return runCatching { ic.commitText(text ?: "", newCursorPosition, null) }.isSuccess
    }

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? = null

    override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? {
        val s = surrounding(length, 0) ?: return null
        val end = minOf(s.selectionStart, s.selectionEnd).coerceIn(0, s.text.length)
        return s.text.subSequence(0, end)
    }

    override fun getTextAfterCursor(length: Int, flags: Int): CharSequence? {
        val s = surrounding(0, length) ?: return null
        val start = maxOf(s.selectionStart, s.selectionEnd).coerceIn(0, s.text.length)
        return s.text.subSequence(start, s.text.length)
    }

    override fun getSelectedText(flags: Int): CharSequence? {
        val s = surrounding(0, 0) ?: return null
        val start = minOf(s.selectionStart, s.selectionEnd).coerceIn(0, s.text.length)
        val end = maxOf(s.selectionStart, s.selectionEnd).coerceIn(0, s.text.length)
        return if (start == end) null else s.text.subSequence(start, end)
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
        call { it.deleteSurroundingText(beforeLength, afterLength) }

    override fun setSelection(start: Int, end: Int): Boolean = call { it.setSelection(start, end) }

    override fun sendKeyEvent(event: KeyEvent?): Boolean {
        val e = event ?: return false
        return call { it.sendKeyEvent(e) }
    }

    override fun performEditorAction(actionCode: Int): Boolean = call { it.performEditorAction(actionCode) }

    override fun performContextMenuAction(id: Int): Boolean = call { it.performContextMenuAction(id) }

    override fun getCursorCapsMode(reqModes: Int): Int =
        runCatching { target()?.getCursorCapsMode(reqModes) }.getOrNull() ?: 0

    override fun clearMetaKeyStates(states: Int): Boolean = call { it.clearMetaKeyStates(states) }

    override fun beginBatchEdit(): Boolean = true

    override fun endBatchEdit(): Boolean = true

    /** The focused field's whole text, up to [FieldText.MAX_CHARS] on each side of the cursor; null when the app gives none. */
    fun readField(): FieldText? {
        val s = surrounding(FieldText.MAX_CHARS, FieldText.MAX_CHARS) ?: return null
        return FieldText(s.text.toString(), s.selectionStart, s.selectionEnd, s.offset)
    }

    /** Replaces the text described by [current], which must have just been read, with [replacement]. */
    fun replaceField(current: FieldText, replacement: String): Boolean {
        pendingComposing = null
        return call { ic ->
            if (current.offset >= 0) {
                ic.setSelection(current.offset, current.offset + current.text.length)
            } else {
                // Without an offset, delete around the cursor. The empty commit first ends the keyboard's composing
                // text, which deleteSurroundingText would skip, and removes any selected text.
                ic.commitText("", 1, null)
                ic.deleteSurroundingText(current.beforeCursor, current.afterCursor)
            }
            ic.commitText(replacement, 1, null)
        }
    }

    /** Forgets text remembered by [setComposingText] without writing it. */
    fun dropPending() {
        pendingComposing = null
    }

    private fun surrounding(before: Int, after: Int): SurroundingText? =
        runCatching { target()?.getSurroundingText(before, after, 0) }.getOrNull()

    private inline fun call(block: (InputMethod.AccessibilityInputConnection) -> Unit): Boolean {
        val ic = target() ?: return false
        return runCatching { block(ic) }.isSuccess
    }
}
