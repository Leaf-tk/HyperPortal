// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import com.github.leaf.hyperportal.ocr.AicrOcrResult
import com.github.leaf.hyperportal.smart.SmartActionMatcher
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Pure-JVM rectangle so [FlymeSelectionEngine] stays unit-testable without Robolectric. */
data class FRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = max(0f, right - left)
    val height: Float get() = max(0f, bottom - top)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun contains(x: Float, y: Float, padX: Float = 0f, padY: Float = 0f): Boolean =
        x >= left - padX && x <= right + padX && y >= top - padY && y <= bottom + padY

    fun isValid(): Boolean = right > left && bottom > top
}

/** Character cell equivalent to Flyme's `Lw91`. */
data class RecChar(
    val lineIndex: Int,
    val charIndex: Int,
    val text: String,
    val bounds: FRect,
    var selected: Boolean = false,
)

/** Text line equivalent to Flyme's `Lx20`, carrying paragraph-end marker. */
data class RecLine(
    val lineIndex: Int,
    val paragraphIndex: Int,
    val text: String,
    val bounds: FRect,
    val chars: List<RecChar>,
    val isParagraphEnd: Boolean,
)

/** Hand/cursor position equivalent to Flyme's `Lw91$b`. */
data class Cursor(
    val lineIndex: Int,
    val charIndex: Int,
    val wasSelected: Boolean,
) : Comparable<Cursor> {
    override fun compareTo(other: Cursor): Int {
        val lineCmp = lineIndex.compareTo(other.lineIndex)
        return if (lineCmp != 0) lineCmp else charIndex.compareTo(other.charIndex)
    }

    fun sameCell(other: Cursor): Boolean =
        lineIndex == other.lineIndex && charIndex == other.charIndex
}

/** Detected smart entity (URL / phone / email / address / app link). */
data class RecEntity(
    val text: String,
    val bounds: FRect,
    val lineIndex: Int,
    val start: Int,
    val end: Int,
    val matchResult: SmartActionMatcher.MatchResult?,
)

class ScreenRecDocument(
    val lines: List<RecLine>,
    val entities: List<RecEntity>,
) {
    companion object {
        fun empty(): ScreenRecDocument = ScreenRecDocument(emptyList(), emptyList())

        fun buildFromOcr(
            result: AicrOcrResult,
            smartMatcher: (String) -> SmartActionMatcher.MatchResult?,
        ): ScreenRecDocument {
            val rawLines = result.lines.filter { !it.text.isNullOrEmpty() }
            if (rawLines.isEmpty()) return empty()

            val lines = ArrayList<RecLine>(rawLines.size)
            for (i in rawLines.indices) {
                val src = rawLines[i]
                val lineText = src.text ?: continue
                val lineRect = toFRect(src.box, src.polygon) ?: continue
                val nextPara = if (i + 1 < rawLines.size) rawLines[i + 1].paragraphIndex else -1
                val isParaEnd = (i == rawLines.lastIndex) || (nextPara != src.paragraphIndex)

                val chars = ArrayList<RecChar>()
                if (src.chars.isNotEmpty()) {
                    var idx = 0
                    for (cb in src.chars) {
                        val cText = cb.text ?: continue
                        val cRect = toFRect(cb.box, cb.polygon) ?: continue
                        chars.add(RecChar(lines.size, idx++, cText, cRect))
                    }
                }
                if (chars.isEmpty() && lineText.isNotEmpty()) {
                    val step = lineRect.width / lineText.length.toFloat()
                    for (ci in lineText.indices) {
                        val cl = lineRect.left + ci * step
                        val cr = if (ci == lineText.lastIndex) lineRect.right else cl + step
                        chars.add(
                            RecChar(
                                lineIndex = lines.size,
                                charIndex = ci,
                                text = lineText[ci].toString(),
                                bounds = FRect(cl, lineRect.top, cr, lineRect.bottom),
                            ),
                        )
                    }
                }
                if (chars.isNotEmpty()) {
                    lines.add(
                        RecLine(
                            lineIndex = lines.size,
                            paragraphIndex = src.paragraphIndex,
                            text = lineText,
                            bounds = lineRect,
                            chars = chars,
                            isParagraphEnd = isParaEnd,
                        ),
                    )
                }
            }

            val entities = ArrayList<RecEntity>()
            val seen = HashSet<String>()

            // 1. AICR built-in NER entities
            for (e in result.entities) {
                val et = e.text?.trim().orEmpty()
                if (et.isEmpty()) continue
                val rect = toFRect(e.box, e.polygon)
                    ?: lines.firstOrNull { it.lineIndex == e.lineId }?.bounds
                    ?: continue
                val key = "$et@${rect.left.toInt() / 8},${rect.top.toInt() / 8}"
                if (seen.add(key)) {
                    entities.add(RecEntity(et, rect, e.lineId, e.start, e.end, smartMatcher(et)))
                }
            }

            // 2. Per-line SmartActionMatcher check (links/phone/email/address/schedule)
            for (line in lines) {
                val trimmed = line.text.trim()
                if (trimmed.length < 2 || isUiNoiseEntityText(trimmed)) continue
                val match = if (trimmed.length >= 4) {
                    smartMatcher(trimmed)
                } else {
                    SmartActionMatcher.matchSchedule(trimmed)
                } ?: continue
                val span = resolveEntitySpanBounds(line, match)
                val key = "${span.first}@${span.second.left.toInt() / 8},${span.second.top.toInt() / 8}"
                if (seen.add(key)) {
                    entities.add(RecEntity(span.first, span.second, line.lineIndex, span.third.first, span.third.second, match))
                }
            }
            collectAdjacentScheduleEntities(lines, entities, seen)

            return ScreenRecDocument(lines, entities)
        }

        /** Stage 1 (Flyme-style instant View-tree text): builds selectable lines immediately. */
        fun buildFromViewLines(
            viewLines: List<ScreenCaptureSessionStore.ViewTextLine>,
            smartMatcher: (String) -> SmartActionMatcher.MatchResult?,
        ): ScreenRecDocument {
            if (viewLines.isEmpty()) return empty()
            val sorted = viewLines
                .filter { it.text.isNotBlank() && it.bounds.isValid() }
                .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
            if (sorted.isEmpty()) return empty()

            val lines = ArrayList<RecLine>(sorted.size)
            val entities = ArrayList<RecEntity>()
            val seenEntities = HashSet<String>()
            for (i in sorted.indices) {
                val vl = sorted[i]
                val text = vl.text.trim()
                if (text.isEmpty()) continue
                val nextPara = if (i + 1 < sorted.size) sorted[i + 1].paragraphIndex else -1
                val isParaEnd = (i == sorted.lastIndex) || (nextPara != vl.paragraphIndex)
                val step = vl.bounds.width / text.length.toFloat()
                val chars = ArrayList<RecChar>(text.length)
                for (ci in text.indices) {
                    val cl = vl.bounds.left + ci * step
                    val cr = if (ci == text.lastIndex) vl.bounds.right else cl + step
                    chars.add(
                        RecChar(
                            lineIndex = lines.size,
                            charIndex = ci,
                            text = text[ci].toString(),
                            bounds = FRect(cl, vl.bounds.top, cr, vl.bounds.bottom),
                        ),
                    )
                }
                val lineIdx = lines.size
                lines.add(RecLine(lineIdx, vl.paragraphIndex, text, vl.bounds, chars, isParaEnd))
                if (text.length >= 2 && !isUiNoiseEntityText(text)) {
                    val match = if (text.length >= 4) {
                        smartMatcher(text)
                    } else {
                        SmartActionMatcher.matchSchedule(text)
                    }
                    if (match != null) {
                        val builtLine = lines[lineIdx]
                        val span = resolveEntitySpanBounds(builtLine, match)
                        val key = "${span.first}@${span.second.left.toInt() / 8},${span.second.top.toInt() / 8}"
                        if (seenEntities.add(key)) {
                            entities.add(RecEntity(span.first, span.second, lineIdx, span.third.first, span.third.second, match))
                        }
                    }
                }
            }
            collectAdjacentScheduleEntities(lines, entities, seenEntities)
            return ScreenRecDocument(lines, entities)
        }

        /**
         * Stage 2 merge: keeps high-precision AICR OCR lines (with per-char boxes & NER)
         * and appends any non-overlapping text lines found only in the View tree.
         */
        fun mergeViewAndOcr(
            viewDoc: ScreenRecDocument,
            ocrDoc: ScreenRecDocument,
        ): ScreenRecDocument {
            if (viewDoc.lines.isEmpty()) return ocrDoc
            if (ocrDoc.lines.isEmpty()) return viewDoc

            val extraViewLines = ArrayList<RecLine>()
            for (vl in viewDoc.lines) {
                val overlapsOcr = ocrDoc.lines.any { ol ->
                    val l = max(vl.bounds.left, ol.bounds.left)
                    val t = max(vl.bounds.top, ol.bounds.top)
                    val r = min(vl.bounds.right, ol.bounds.right)
                    val b = min(vl.bounds.bottom, ol.bounds.bottom)
                    if (r <= l || b <= t) {
                        false
                    } else {
                        val inter = (r - l) * (b - t)
                        val minArea = min(vl.bounds.width * vl.bounds.height, ol.bounds.width * ol.bounds.height)
                            .coerceAtLeast(1f)
                        inter / minArea >= 0.28f
                    }
                }
                if (!overlapsOcr) {
                    extraViewLines.add(vl)
                }
            }
            if (extraViewLines.isEmpty()) return ocrDoc

            val combined = (ocrDoc.lines + extraViewLines)
                .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
            val reindexed = combined.mapIndexed { li, line ->
                line.copy(
                    lineIndex = li,
                    chars = line.chars.mapIndexed { ci, ch -> ch.copy(lineIndex = li, charIndex = ci) },
                )
            }
            val mergedEntities = ArrayList<RecEntity>(ocrDoc.entities)
            val seen = ocrDoc.entities.mapTo(HashSet()) {
                "${it.text}@${it.bounds.left.toInt() / 8},${it.bounds.top.toInt() / 8}"
            }
            for (ve in viewDoc.entities) {
                val key = "${ve.text}@${ve.bounds.left.toInt() / 8},${ve.bounds.top.toInt() / 8}"
                if (seen.add(key)) {
                    mergedEntities.add(ve)
                }
            }
            collectAdjacentScheduleEntities(reindexed, mergedEntities, seen)
            return ScreenRecDocument(reindexed, mergedEntities)
        }

        /**
         * Pairs adjacent date + time lines (e.g. "今天" directly above "01:43") into a single
         * SmartActionMatcher schedule entity matching ColorOS 17's "智能日程" detection.
         */
        private fun collectAdjacentScheduleEntities(
            lines: List<RecLine>,
            entities: MutableList<RecEntity>,
            seen: MutableSet<String>,
        ) {
            if (lines.size < 2) return
            for (i in 0 until lines.lastIndex) {
                val first = lines[i]
                val t1 = first.text.trim()
                if (t1.isEmpty() || t1.length > 24) continue
                val h1 = first.bounds.height.coerceAtLeast(1f)
                for (j in i + 1 until min(lines.size, i + 4)) {
                    val second = lines[j]
                    val gapY = second.bounds.top - first.bounds.bottom
                    if (gapY > h1 * 2.4f) break
                    if (gapY < -h1 * 0.5f) continue
                    val horizOverlap = min(first.bounds.right, second.bounds.right) -
                        max(first.bounds.left, second.bounds.left)
                    val horizGap = max(first.bounds.left - second.bounds.right, second.bounds.left - first.bounds.right)
                    if (horizOverlap < -h1 && horizGap > h1 * 2.5f) continue
                    val t2 = second.text.trim()
                    if (t2.isEmpty() || t2.length > 16) continue
                    val combined = "$t1 $t2"
                    val match = SmartActionMatcher.matchSchedule(combined) ?: continue
                    val rect = FRect(
                        min(first.bounds.left, second.bounds.left),
                        min(first.bounds.top, second.bounds.top),
                        max(first.bounds.right, second.bounds.right),
                        max(first.bounds.bottom, second.bounds.bottom),
                    )
                    val key = "$combined@${rect.left.toInt() / 8},${rect.top.toInt() / 8}"
                    if (seen.add(key)) {
                        entities.add(RecEntity(combined, rect, first.lineIndex, 0, t1.length, match))
                    }
                    break
                }
            }
        }

        private val UI_NOISE_ENTITY_REGEX = Regex("""^(\u5c55\u5f00\s*\d+\s*\u6761\u56de\u590d.*|\u6536\u8d77.*\u56de\u590d.*|\d+[\u4e07\u5343\u767ekKmM+]*)$""")
        private val SCHEDULE_SPAN_REGEX = Regex("""(?:\d{4}\s*[\u5e74\-/.]\s*)?\d{1,2}\s*(?:\u6708\s*\d{1,2}\s*[\u65e5\u53f7]?|[\-/]\s*\d{1,2})(?!\d)|(?:\u4eca\u5929|\u660e\u5929|\u540e\u5929|\u5927\u540e\u5929|\u5468[\u4e00\u4e8c\u4e09\u56db\u4e94\u516d\u65e5\u5929]|\u661f\u671f[\u4e00\u4e8c\u4e09\u56db\u4e94\u516d\u65e5\u5929]|\d{1,2}:\d{2})""")

        private fun isUiNoiseEntityText(text: String): Boolean {
            val t = text.trim()
            return t.isEmpty() || UI_NOISE_ENTITY_REGEX.matches(t)
        }

        private fun resolveEntitySpanBounds(
            line: RecLine,
            match: SmartActionMatcher.MatchResult,
        ): Triple<String, FRect, Pair<Int, Int>> {
            val raw = line.text
            if (match.type == SmartActionMatcher.TYPE_SCHEDULE) {
                val m = SCHEDULE_SPAN_REGEX.find(raw)
                if (m != null) {
                    val s = m.range.first
                    val e = m.range.last + 1
                    val rect = sliceLineBounds(line, s, e)
                    return Triple(raw.substring(s, e), rect, s to e)
                }
            }
            return Triple(raw.trim(), line.bounds, 0 to raw.trim().length)
        }

        private fun sliceLineBounds(line: RecLine, start: Int, end: Int): FRect {
            val chars = line.chars
            if (chars.isEmpty() || start < 0 || end <= start) return line.bounds
            val sIdx = start.coerceIn(0, chars.lastIndex)
            val eIdx = (end - 1).coerceIn(sIdx, chars.lastIndex)
            val cl = chars[sIdx].bounds.left
            val cr = chars[eIdx].bounds.right
            return if (cr > cl) FRect(cl, line.bounds.top, cr, line.bounds.bottom) else line.bounds
        }

        private fun toFRect(box: FloatArray?, polygon: FloatArray?): FRect? =
            boundsOfCoords(polygon) ?: boundsOfCoords(box)

        private fun boundsOfCoords(coords: FloatArray?): FRect? {
            if (coords == null || coords.size < 4) return null
            if (coords.size == 4) {
                val l = min(coords[0], coords[2])
                val t = min(coords[1], coords[3])
                val r = max(coords[0], coords[2])
                val b = max(coords[1], coords[3])
                return if (r > l && b > t) FRect(l, t, r, b) else null
            }
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            var i = 0
            while (i + 1 < coords.size) {
                val x = coords[i]
                val y = coords[i + 1]
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
                i += 2
            }
            return if (maxX > minX && maxY > minY) FRect(minX, minY, maxX, maxY) else null
        }
    }
}

/**
 * Pure-Kotlin port of Flyme Aicy's `Lme1` (`TextSlideSelectorView`) engine:
 * - Immediate swipe-to-select on ACTION_DOWN (no long press required).
 * - Multi-block discontinuous accumulation across gestures (ACTION_UP retains flags).
 * - Reverse-swipe deselect when both anchor and second char were already selected.
 * - Blank-space edge snapping to line end (below anchor) or line start (above anchor).
 * - Five-cursor tracking: anchor, second, current, maxReached, minReached.
 */
class FlymeSelectionEngine(
    private var lines: List<RecLine> = emptyList(),
) {
    private var capturing = false
    private var anchor: Cursor? = null
    private var second: Cursor? = null
    private var current: Cursor? = null
    private var maxReached: Cursor? = null
    private var minReached: Cursor? = null
    private var targetState: Boolean = true
    private var preGestureState: HashMap<Long, Boolean>? = null

    val isCapturing: Boolean get() = capturing

    fun setLines(newLines: List<RecLine>) {
        lines = newLines
        resetGesture()
    }

    fun onDown(x: Float, y: Float): Boolean {
        val hit = hitTestChar(x, y) ?: return false
        capturing = true
        anchor = hit
        second = null
        current = hit
        maxReached = hit
        minReached = hit
        targetState = true
        preGestureState = HashMap()
        // Snapshot the anchor cell and provisionally select it on immediate press.
        snapshotCell(hit.lineIndex, hit.charIndex)
        lines[hit.lineIndex].chars[hit.charIndex].selected = true
        return true
    }

    fun onMove(x: Float, y: Float): Boolean {
        if (!capturing) return false
        val anc = anchor ?: return false
        val resolved = hitTestChar(x, y) ?: snapToEdge(x, y, anc) ?: return false

        if (second == null && !resolved.sameCell(anc)) {
            second = resolved
            // Flyme rule: if both anchor and second cell were already selected, deselect this sweep.
            targetState = !(anc.wasSelected && resolved.wasSelected)
        }
        if (current != null && resolved.sameCell(current!!)) {
            return false
        }
        current = resolved

        val prevMin = minReached ?: anc
        val prevMax = maxReached ?: anc

        val sweepStart = minOf(anc, resolved)
        val sweepEnd = maxOf(anc, resolved)

        val newMin = minOf(prevMin, sweepStart)
        val newMax = maxOf(prevMax, sweepEnd)
        minReached = newMin
        maxReached = newMax

        // Restore ONLY cells touched during THIS gesture, leaving previously selected blocks intact.
        forEachCellInRange(prevMin, prevMax) { li, ci, ch ->
            val key = cellKey(li, ci)
            val saved = preGestureState?.get(key)
            if (saved != null) {
                ch.selected = saved
            }
        }

        // Apply the active gesture's range [sweepStart, sweepEnd].
        forEachCellInRange(sweepStart, sweepEnd) { li, ci, ch ->
            snapshotCell(li, ci)
            ch.selected = targetState
        }
        return true
    }

    fun onUp() {
        resetGesture()
    }

    fun cancelGesture(restoreSnapshot: Boolean = false) {
        if (restoreSnapshot) {
            val saved = preGestureState
            if (saved != null) {
                for ((key, wasSelected) in saved) {
                    val li = (key ushr 32).toInt()
                    val ci = (key and 0xFFFF_FFFFL).toInt()
                    lines.getOrNull(li)?.chars?.getOrNull(ci)?.selected = wasSelected
                }
            }
        }
        resetGesture()
    }

    fun selectAll() {
        resetGesture()
        for (line in lines) {
            for (ch in line.chars) {
                ch.selected = true
            }
        }
    }

    fun clearSelection() {
        resetGesture()
        for (line in lines) {
            for (ch in line.chars) {
                ch.selected = false
            }
        }
    }

    fun hasSelection(): Boolean = lines.any { line -> line.chars.any { it.selected } }

    fun isAllSelected(): Boolean {
        var total = 0
        for (line in lines) {
            for (ch in line.chars) {
                total++
                if (!ch.selected) return false
            }
        }
        return total > 0
    }

    fun getSelectedText(): String {
        val sb = StringBuilder()
        var wroteInPrevSelectedLine = false
        for (line in lines) {
            var lineHasSelected = false
            val lineBuf = StringBuilder()
            for (ch in line.chars) {
                if (ch.selected) {
                    lineHasSelected = true
                    lineBuf.append(ch.text)
                }
            }
            if (lineHasSelected) {
                if (wroteInPrevSelectedLine) {
                    sb.append('\n')
                }
                sb.append(lineBuf)
                wroteInPrevSelectedLine = line.isParagraphEnd
            } else if (wroteInPrevSelectedLine) {
                // Keep paragraph break before a later non-contiguous block.
                wroteInPrevSelectedLine = true
            }
        }
        return sb.toString()
    }

    fun getSelectionBounds(): FRect? {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var found = false
        for (line in lines) {
            for (ch in line.chars) {
                if (!ch.selected) continue
                found = true
                if (ch.bounds.left < minX) minX = ch.bounds.left
                if (ch.bounds.top < minY) minY = ch.bounds.top
                if (ch.bounds.right > maxX) maxX = ch.bounds.right
                if (ch.bounds.bottom > maxY) maxY = ch.bounds.bottom
            }
        }
        return if (found) FRect(minX, minY, maxX, maxY) else null
    }

    fun hitTestChar(x: Float, y: Float): Cursor? {
        var bestLine: RecLine? = null
        var bestChar: RecChar? = null
        var bestDist = Float.MAX_VALUE
        for (line in lines) {
            val padY = max(6f, line.bounds.height * 0.25f)
            val padX = max(4f, line.bounds.height * 0.2f)
            if (!line.bounds.contains(x, y, padX, padY)) continue
            for (ch in line.chars) {
                if (ch.bounds.contains(x, y, padX * 0.6f, padY)) {
                    val dx = x - ch.bounds.centerX
                    val dy = y - ch.bounds.centerY
                    val d = dx * dx + dy * dy
                    if (d < bestDist) {
                        bestDist = d
                        bestLine = line
                        bestChar = ch
                    }
                }
            }
        }
        if (bestLine != null && bestChar != null) {
            return Cursor(bestLine.lineIndex, bestChar.charIndex, bestChar.selected)
        }
        return null
    }

    /**
     * Blank-space edge snap (Flyme rule):
     * - If finger is below the anchor line, snap to the last char of the nearest line at/above y.
     * - If finger is above the anchor line, snap to the first char of the nearest line at/below y.
     * - Otherwise on the same line, snap to left/right edge char based on x.
     */
    private fun snapToEdge(x: Float, y: Float, anc: Cursor): Cursor? {
        if (lines.isEmpty()) return null
        val anchorLine = lines.getOrNull(anc.lineIndex) ?: return null
        return when {
            y > anchorLine.bounds.bottom -> {
                val targetLine = lines
                    .filter { it.bounds.top <= y && it.chars.isNotEmpty() }
                    .maxByOrNull { it.bounds.centerY }
                    ?: lines.lastOrNull { it.chars.isNotEmpty() }
                val ch = targetLine?.chars?.lastOrNull() ?: return null
                Cursor(targetLine.lineIndex, ch.charIndex, ch.selected)
            }
            y < anchorLine.bounds.top -> {
                val targetLine = lines
                    .filter { it.bounds.bottom >= y && it.chars.isNotEmpty() }
                    .minByOrNull { it.bounds.centerY }
                    ?: lines.firstOrNull { it.chars.isNotEmpty() }
                val ch = targetLine?.chars?.firstOrNull() ?: return null
                Cursor(targetLine.lineIndex, ch.charIndex, ch.selected)
            }
            else -> {
                val sameLine = lines.minByOrNull { abs(it.bounds.centerY - y) } ?: anchorLine
                if (sameLine.chars.isEmpty()) return null
                val ch = if (x >= sameLine.bounds.centerX) sameLine.chars.last() else sameLine.chars.first()
                Cursor(sameLine.lineIndex, ch.charIndex, ch.selected)
            }
        }
    }

    private fun snapshotCell(lineIndex: Int, charIndex: Int) {
        val map = preGestureState ?: return
        val key = cellKey(lineIndex, charIndex)
        if (!map.containsKey(key)) {
            val ch = lines.getOrNull(lineIndex)?.chars?.getOrNull(charIndex) ?: return
            map[key] = ch.selected
        }
    }

    private inline fun forEachCellInRange(
        start: Cursor,
        end: Cursor,
        block: (lineIndex: Int, charIndex: Int, ch: RecChar) -> Unit,
    ) {
        val lo = minOf(start, end)
        val hi = maxOf(start, end)
        val fromLine = lo.lineIndex.coerceIn(0, max(0, lines.lastIndex))
        val toLine = hi.lineIndex.coerceIn(0, max(0, lines.lastIndex))
        for (li in fromLine..toLine) {
            val chars = lines[li].chars
            if (chars.isEmpty()) continue
            val fromChar = if (li == lo.lineIndex) lo.charIndex.coerceIn(0, chars.lastIndex) else 0
            val toChar = if (li == hi.lineIndex) hi.charIndex.coerceIn(0, chars.lastIndex) else chars.lastIndex
            for (ci in fromChar..toChar) {
                block(li, ci, chars[ci])
            }
        }
    }

    private fun cellKey(lineIndex: Int, charIndex: Int): Long =
        (lineIndex.toLong() shl 32) or (charIndex.toLong() and 0xFFFF_FFFFL)

    private fun resetGesture() {
        capturing = false
        anchor = null
        second = null
        current = null
        maxReached = null
        minReached = null
        targetState = true
        preGestureState = null
    }
}
