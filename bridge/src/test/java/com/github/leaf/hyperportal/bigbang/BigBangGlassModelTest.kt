// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.bigbang

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BigBangGlassModelTest {

    @Test
    fun buildTokens_parsesWordsPunctuationAndParagraphBreaks() {
        val text = "你好，世界\nHello world!"
        // Words: [0,1]="你好", [3,4]="世界", [6,10]="Hello", [12,16]="world"
        // Punc:  [2,2]="，", [17,17]="!"
        val seg = intArrayOf(0, 1, 3, 4, 6, 10, 12, 16, -1, 2, 2, 17, 17)

        val tokens = BigBangGlassModel.buildTokens(seg, text)

        assertEquals(listOf("你好", "，", "世界", "Hello", "world", "!"), tokens.map { it.text })
        assertFalse(tokens[0].isPunctuation)
        assertTrue(tokens[1].isPunctuation)
        assertTrue(tokens[2].paragraphBreakAfter)
        assertFalse(tokens[3].paragraphBreakAfter)
        assertTrue(tokens[5].isPunctuation)

        val paragraphs = BigBangGlassModel.groupParagraphs(tokens)
        assertEquals(2, paragraphs.size)
        assertEquals(listOf("你好", "，", "世界"), paragraphs[0].map { it.text })
        assertEquals(listOf("Hello", "world", "!"), paragraphs[1].map { it.text })
    }

    @Test
    fun extractSelectedText_handlesFullPartialSpacingAndBreaks() {
        val text = "你好，世界\nHello world!"
        val seg = intArrayOf(0, 1, 3, 4, 6, 10, 12, 16, -1, 2, 2, 17, 17)
        val tokens = BigBangGlassModel.buildTokens(seg, text)

        assertEquals(text, BigBangGlassModel.extractSelectedText(tokens, tokens.map { it.id }.toSet(), text))
        assertEquals("世界\nHello world", BigBangGlassModel.extractSelectedText(tokens, setOf(2, 3, 4), text))
        assertEquals("", BigBangGlassModel.extractSelectedText(tokens, emptySet(), text))
    }

    @Test
    fun splitSelectedTokensToChars_splitsOnlySelectedMultiCharTokens() {
        val text = "你好，世界"
        val seg = intArrayOf(0, 1, 3, 4, -1, 2, 2)
        val tokens = BigBangGlassModel.buildTokens(seg, text)

        assertTrue(BigBangGlassModel.canSplitSelection(tokens, setOf(0)))
        assertFalse(BigBangGlassModel.canSplitSelection(tokens, setOf(1)))

        val (splitTokens, splitSelected) = BigBangGlassModel.splitSelectedTokensToChars(tokens, setOf(0))
        assertEquals(listOf("你", "好", "，", "世界"), splitTokens.map { it.text })
        assertEquals(setOf(0, 1), splitSelected)
    }

    @Test
    fun buildTokens_fallbackWorksWhenSegmentIsEmpty() {
        val text = "Hello 世界\n测试"
        val tokens = BigBangGlassModel.buildTokens(IntArray(0), text)

        assertEquals(listOf("Hello", "世", "界", "测", "试"), tokens.map { it.text })
        assertTrue(tokens[2].paragraphBreakAfter)
    }
}
