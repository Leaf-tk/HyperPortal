// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.bigbang

import androidx.compose.runtime.Immutable

@Immutable
data class BigBangToken(
    val id: Int,
    val text: String,
    val start: Int,
    val end: Int,
    val isPunctuation: Boolean,
    val paragraphBreakAfter: Boolean = false,
)

/**
 * Pure-Kotlin token model backing the Miuix GlassBottomSheet BigBang UI.
 * Reuses [TextSegmenter]'s IntArray output format: pairs of [start, endInclusive]
 * word ranges before `-1`, followed by pairs of punctuation ranges after `-1`.
 */
object BigBangGlassModel {

    fun buildTokens(segment: IntArray, text: String): List<BigBangToken> {
        if (text.isEmpty()) return emptyList()
        val sepIndex = segment.indexOf(-1)
        val raw = ArrayList<RawToken>()
        if (sepIndex >= 0) {
            var i = 0
            while (i + 1 < sepIndex) {
                val s = segment[i]
                val e = segment[i + 1]
                if (s in 0..e && e < text.length) {
                    val piece = text.substring(s, e + 1)
                    if (piece.isNotBlank()) {
                        raw.add(RawToken(piece, s, e, isPunctuation = false))
                    }
                }
                i += 2
            }
            i = sepIndex + 1
            while (i + 1 < segment.size) {
                val s = segment[i]
                val e = segment[i + 1]
                if (s in 0..e && e < text.length) {
                    val piece = text.substring(s, e + 1)
                    if (piece.isNotBlank()) {
                        raw.add(RawToken(piece, s, e, isPunctuation = true))
                    }
                }
                i += 2
            }
            raw.sortWith(compareBy<RawToken> { it.start }.thenBy { it.end })
        }

        if (raw.isEmpty()) {
            return buildFallbackTokens(text)
        }

        return raw.mapIndexed { idx, item ->
            val next = raw.getOrNull(idx + 1)
            val breakAfter = if (next != null && next.start > item.end + 1) {
                text.substring(item.end + 1, next.start).contains('\n')
            } else {
                false
            }
            BigBangToken(
                id = idx,
                text = item.text,
                start = item.start,
                end = item.end,
                isPunctuation = item.isPunctuation,
                paragraphBreakAfter = breakAfter,
            )
        }
    }

    private fun buildFallbackTokens(text: String): List<BigBangToken> {
        val result = ArrayList<BigBangToken>()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch.isWhitespace()) {
                if (ch == '\n' && result.isNotEmpty()) {
                    val prev = result.removeAt(result.lastIndex)
                    result.add(prev.copy(paragraphBreakAfter = true))
                }
                i++
                continue
            }
            val start = i
            if (ch.code < 128 && (ch.isLetterOrDigit() || ch == '_' || ch == '-')) {
                while (i < text.length && text[i].code < 128 &&
                    (text[i].isLetterOrDigit() || text[i] == '_' || text[i] == '-')
                ) {
                    i++
                }
                val end = i - 1
                result.add(
                    BigBangToken(
                        id = result.size,
                        text = text.substring(start, i),
                        start = start,
                        end = end,
                        isPunctuation = false,
                    ),
                )
            } else {
                val isPunct = !ch.isLetterOrDigit()
                result.add(
                    BigBangToken(
                        id = result.size,
                        text = ch.toString(),
                        start = start,
                        end = start,
                        isPunctuation = isPunct,
                    ),
                )
                i++
            }
        }
        return result
    }

    fun extractSelectedText(
        tokens: List<BigBangToken>,
        selectedIds: Set<Int>,
        originalText: String,
    ): String {
        if (selectedIds.isEmpty() || tokens.isEmpty()) return ""
        if (selectedIds.size >= tokens.size && tokens.all { it.id in selectedIds }) {
            return originalText
        }
        val sb = StringBuilder()
        var prevIdx = -1
        for (idx in tokens.indices) {
            val token = tokens[idx]
            if (token.id !in selectedIds) continue
            if (prevIdx >= 0) {
                var sawBreak = false
                for (k in prevIdx until idx) {
                    if (tokens[k].paragraphBreakAfter) {
                        sawBreak = true
                        break
                    }
                }
                if (sawBreak) {
                    sb.append('\n')
                } else {
                    val prev = tokens[prevIdx]
                    val gapStart = (prev.end + 1).coerceIn(0, originalText.length)
                    val gapEnd = token.start.coerceIn(gapStart, originalText.length)
                    val gapHasSpace = gapEnd > gapStart &&
                        originalText.substring(gapStart, gapEnd).any { it.isWhitespace() }
                    val prevAscii = prev.text.lastOrNull()?.let { it.code < 128 && it.isLetterOrDigit() } == true
                    val nextAscii = token.text.firstOrNull()?.let { it.code < 128 && it.isLetterOrDigit() } == true
                    if (gapHasSpace && (prevAscii || nextAscii)) {
                        sb.append(' ')
                    }
                }
            }
            sb.append(token.text)
            prevIdx = idx
        }
        return sb.toString()
    }

    fun canSplitSelection(tokens: List<BigBangToken>, selectedIds: Set<Int>): Boolean =
        tokens.any { it.id in selectedIds && it.text.length > 1 }

    fun splitSelectedTokensToChars(
        tokens: List<BigBangToken>,
        selectedIds: Set<Int>,
    ): Pair<List<BigBangToken>, Set<Int>> {
        if (selectedIds.isEmpty()) return tokens to selectedIds
        val out = ArrayList<BigBangToken>(tokens.size + 8)
        val newSelected = LinkedHashSet<Int>()
        for (token in tokens) {
            val selected = token.id in selectedIds
            if (selected && token.text.length > 1) {
                var offset = 0
                while (offset < token.text.length) {
                    val cp = token.text.codePointAt(offset)
                    val charLen = Character.charCount(cp)
                    val piece = token.text.substring(offset, offset + charLen)
                    val isLast = offset + charLen >= token.text.length
                    val newId = out.size
                    out.add(
                        BigBangToken(
                            id = newId,
                            text = piece,
                            start = token.start + offset,
                            end = token.start + offset + charLen - 1,
                            isPunctuation = token.isPunctuation,
                            paragraphBreakAfter = isLast && token.paragraphBreakAfter,
                        ),
                    )
                    newSelected.add(newId)
                    offset += charLen
                }
            } else {
                val newId = out.size
                out.add(token.copy(id = newId))
                if (selected) {
                    newSelected.add(newId)
                }
            }
        }
        return out to newSelected
    }

    fun groupParagraphs(tokens: List<BigBangToken>): List<List<BigBangToken>> {
        if (tokens.isEmpty()) return emptyList()
        val result = ArrayList<List<BigBangToken>>()
        var current = ArrayList<BigBangToken>()
        for (token in tokens) {
            current.add(token)
            if (token.paragraphBreakAfter) {
                result.add(current)
                current = ArrayList()
            }
        }
        if (current.isNotEmpty()) {
            result.add(current)
        }
        return result
    }

    private data class RawToken(
        val text: String,
        val start: Int,
        val end: Int,
        val isPunctuation: Boolean,
    )
}
