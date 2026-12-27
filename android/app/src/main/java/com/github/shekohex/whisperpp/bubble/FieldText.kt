package com.github.shekohex.whisperpp.bubble

/**
 * The whole text of the focused field with its cursor. [offset] is where [text] starts in the field, or -1
 * when the app does not tell.
 */
internal data class FieldText(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val offset: Int,
) {
    private val cursorStart: Int get() = minOf(selectionStart, selectionEnd).coerceIn(0, text.length)
    private val cursorEnd: Int get() = maxOf(selectionStart, selectionEnd).coerceIn(0, text.length)

    val beforeCursor: Int get() = cursorStart
    val afterCursor: Int get() = text.length - cursorEnd

    /** The field may hold more than was read: replacing it would keep a stray untranslated part. */
    val mayBeCut: Boolean get() = offset > 0 || beforeCursor >= MAX_CHARS || afterCursor >= MAX_CHARS

    val hasKorean: Boolean get() = text.any { it in '\uAC00'..'\uD7A3' || it in '\u3131'..'\u318E' }

    /** Same words, whatever the editor did to surrounding blanks. */
    fun sameAs(other: String): Boolean = text.trim() == other.trim()

    companion object {
        /** Characters read on each side of the cursor. */
        const val MAX_CHARS = 5_000
    }
}
