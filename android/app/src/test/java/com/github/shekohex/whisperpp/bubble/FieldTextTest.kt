package com.github.shekohex.whisperpp.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldTextTest {
    private fun field(text: String, start: Int = text.length, end: Int = start, offset: Int = 0) =
        FieldText(text, start, end, offset)

    @Test
    fun countsAroundTheSelection_inEitherDirection() {
        assertEquals(1 to 2, field("abcde", 1, 3).let { it.beforeCursor to it.afterCursor })
        assertEquals(1 to 2, field("abcde", 3, 1).let { it.beforeCursor to it.afterCursor })
    }

    @Test
    fun findsKorean_alsoInMixedText() {
        assertTrue(field("MOQ는 500 pcs").hasKorean)
        assertTrue(field("ok ㅎㅎ").hasKorean)
        assertFalse(field("MOQ is 500 pcs").hasKorean)
    }

    @Test
    fun noticesTextThatMayNotBeComplete() {
        assertFalse(field("안녕하세요").mayBeCut)
        assertFalse(field("안녕하세요", offset = -1).mayBeCut)
        assertTrue(field("안녕하세요", offset = 7).mayBeCut)
        assertTrue(field("가".repeat(FieldText.MAX_CHARS)).mayBeCut)
        assertTrue(field("가".repeat(FieldText.MAX_CHARS), start = 0).mayBeCut)
    }

    @Test
    fun comparesWithoutSurroundingBlanks() {
        assertTrue(field("Hello. ").sameAs("Hello."))
        assertFalse(field("Hello there.").sameAs("Hello."))
    }
}
