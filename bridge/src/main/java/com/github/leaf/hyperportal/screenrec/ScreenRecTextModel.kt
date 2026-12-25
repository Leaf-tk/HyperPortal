// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import com.github.leaf.hyperportal.ocr.AicrNerEntity
import com.github.leaf.hyperportal.ocr.AicrOcrResult
import com.github.leaf.hyperportal.smart.SmartActionMatcher
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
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

/**
 * Pure-JVM oriented quadrilateral representing corners `TL(0), TR(1), BR(2), BL(3)`
 * ordered along the text reading direction (`TL -> TR`).
 */
data class FQuad(
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val x3: Float,
    val y3: Float,
) {
    val angleRad: Float get() = atan2(y1 - y0, x1 - x0)
    val angleDeg: Float get() = Math.toDegrees(angleRad.toDouble()).toFloat()
    val isRotated: Boolean get() = abs(angleDeg) > 2.5f
    val centerX: Float get() = (x0 + x1 + x2 + x3) * 0.25f
    val centerY: Float get() = (y0 + y1 + y2 + y3) * 0.25f
    val length: Float get() = hypot(x1 - x0, y1 - y0)
    val thickness: Float get() = hypot(x3 - x0, y3 - y0)

    fun boundingRect(): FRect = FRect(
        left = min(min(x0, x1), min(x2, x3)),
        top = min(min(y0, y1), min(y2, y3)),
        right = max(max(x0, x1), max(x2, x3)),
        bottom = max(max(y0, y1), max(y2, y3)),
    )

    fun contains(px: Float, py: Float, padX: Float = 0f, padY: Float = 0f): Boolean {
        val len = length
        if (len <= 0.001f) return false
        val ux = (x1 - x0) / len
        val uy = (y1 - y0) / len
        val vx = -uy
        val vy = ux
        val dx = px - x0
        val dy = py - y0
        val uCoord = dx * ux + dy * uy
        val vCoord = dx * vx + dy * vy
        val signedThick = (x3 - x0) * vx + (y3 - y0) * vy
        val minV = min(0f, signedThick)
        val maxV = max(0f, signedThick)
        return uCoord in -padX..(len + padX) && vCoord in (minV - padY)..(maxV + padY)
    }

    /**
     * Projects `other`'s 4 vertices into this quad's local orthonormal `(u, v)` frame
     * rooted at `(x0, y0)` with `u` along `TL->TR` and `v = (-uy, ux)`.
     * Returns `[minU, minV, maxU, maxV]`.
     */
    fun projectSpan(other: FQuad): FloatArray {
        val len = length.coerceAtLeast(0.001f)
        val ux = (x1 - x0) / len
        val uy = (y1 - y0) / len
        val vx = -uy
        val vy = ux
        var minU = Float.MAX_VALUE
        var minV = Float.MAX_VALUE
        var maxU = -Float.MAX_VALUE
        var maxV = -Float.MAX_VALUE
        val xs = floatArrayOf(other.x0, other.x1, other.x2, other.x3)
        val ys = floatArrayOf(other.y0, other.y1, other.y2, other.y3)
        for (i in 0..3) {
            val dx = xs[i] - x0
            val dy = ys[i] - y0
            val u = dx * ux + dy * uy
            val v = dx * vx + dy * vy
            if (u < minU) minU = u
            if (u > maxU) maxU = u
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }
        return floatArrayOf(minU, minV, maxU, maxV)
    }

    /** Projects an axis-aligned rectangle's 4 corners into this quad's local `(u, v)` frame. */
    fun projectRect(r: FRect): FloatArray = projectSpan(
        FQuad(r.left, r.top, r.right, r.top, r.right, r.bottom, r.left, r.bottom),
    )

    /** Returns `[minU, minV, maxU, maxV]` spanning this quad itself in its own local frame. */
    fun localBounds(): FloatArray = projectSpan(this)

    companion object {
        fun fromCoords(
            coords: FloatArray?,
            hintDirX: Float = 0f,
            hintDirY: Float = 0f,
            preferLongEdge: Boolean = false,
        ): FQuad? {
            if (coords == null || coords.size != 8) return null
            var px = floatArrayOf(coords[0], coords[2], coords[4], coords[6])
            var py = floatArrayOf(coords[1], coords[3], coords[5], coords[7])
            // Check signed cross product (p1-p0) x (p2-p0): in screen coords (y down),
            // positive means clockwise (TL->TR->BR->BL), negative means CCW (e.g. AICR TL->BL->BR->TR).
            val cross = (px[1] - px[0]) * (py[2] - py[0]) - (py[1] - py[0]) * (px[2] - px[0])
            if (cross < 0f) {
                px = floatArrayOf(px[0], px[3], px[2], px[1])
                py = floatArrayOf(py[0], py[3], py[2], py[1])
            }
            val hasHint = hypot(hintDirX, hintDirY) > 0.001f
            val bestShift = if (hasHint) {
                val hLen = hypot(hintDirX, hintDirY)
                val hx = hintDirX / hLen
                val hy = hintDirY / hLen
                var shift = 0
                var bestDot = -Float.MAX_VALUE
                for (s in 0..3) {
                    val nx = (s + 1) and 3
                    val ex = px[nx] - px[s]
                    val ey = py[nx] - py[s]
                    val eLen = hypot(ex, ey)
                    if (eLen <= 0.001f) continue
                    val dot = (ex / eLen) * hx + (ey / eLen) * hy
                    if (dot > bestDot) {
                        bestDot = dot
                        shift = s
                    }
                }
                shift
            } else {
                // Pick a valid edge across any CW/CCW starting corner:
                // prefer long edges for multi-char lines, pointing rightwards (or downwards if vertical).
                val edgeLen = FloatArray(4) { s ->
                    val nx = (s + 1) and 3
                    hypot(px[nx] - px[s], py[nx] - py[s])
                }
                val maxEdge = max(max(edgeLen[0], edgeLen[1]), max(edgeLen[2], edgeLen[3]))
                var shift = 0
                var bestScore = -Float.MAX_VALUE
                var foundForward = false
                for (s in 0..3) {
                    if (preferLongEdge && edgeLen[s] < maxEdge * 0.99f) continue
                    val nx = (s + 1) and 3
                    val ex = px[nx] - px[s]
                    val ey = py[nx] - py[s]
                    val forward = ex >= -abs(ey) * 0.25f
                    if (foundForward && !forward) continue
                    val score = if (forward) ex + ey * 0.001f else ey
                    if ((forward && !foundForward) || score > bestScore) {
                        foundForward = forward
                        bestScore = score
                        shift = s
                    }
                }
                shift
            }
            val i0 = bestShift and 3
            val i1 = (bestShift + 1) and 3
            val i2 = (bestShift + 2) and 3
            val i3 = (bestShift + 3) and 3
            val quad = FQuad(
                px[i0], py[i0],
                px[i1], py[i1],
                px[i2], py[i2],
                px[i3], py[i3],
            )
            if (quad.length < 2f || quad.thickness < 2f) return null
            return quad
        }

        fun sliceAlong(lineQuad: FQuad, t0: Float, t1: Float): FQuad {
            val a = t0.coerceIn(0f, 1f)
            val b = t1.coerceIn(a, 1f)
            val tlX = lineQuad.x0 + (lineQuad.x1 - lineQuad.x0) * a
            val tlY = lineQuad.y0 + (lineQuad.y1 - lineQuad.y0) * a
            val trX = lineQuad.x0 + (lineQuad.x1 - lineQuad.x0) * b
            val trY = lineQuad.y0 + (lineQuad.y1 - lineQuad.y0) * b
            val blX = lineQuad.x3 + (lineQuad.x2 - lineQuad.x3) * a
            val blY = lineQuad.y3 + (lineQuad.y2 - lineQuad.y3) * a
            val brX = lineQuad.x3 + (lineQuad.x2 - lineQuad.x3) * b
            val brY = lineQuad.y3 + (lineQuad.y2 - lineQuad.y3) * b
            return FQuad(tlX, tlY, trX, trY, brX, brY, blX, blY)
        }
    }
}

/** Character cell equivalent to Flyme's `Lw91`. */
data class RecChar(
    val lineIndex: Int,
    val charIndex: Int,
    val text: String,
    val bounds: FRect,
    var selected: Boolean = false,
    val quad: FQuad? = null,
)

/** Text line equivalent to Flyme's `Lx20`, carrying paragraph-end marker. */
data class RecLine(
    val lineIndex: Int,
    val paragraphIndex: Int,
    val text: String,
    val bounds: FRect,
    val chars: List<RecChar>,
    val isParagraphEnd: Boolean,
    val quad: FQuad? = null,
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
    val quad: FQuad? = null,
)

class ScreenRecDocument(
    val lines: List<RecLine>,
    val entities: List<RecEntity>,
) {
    /**
     * Merges offline {@code INerService} entities into this document while keeping
     * high-priority ShortX rule matches intact and filtering comment-metadata noise.
     */
    fun withNerEntities(
        nerEntities: List<AicrNerEntity>,
        nerSucceeded: Boolean = false,
        nerMatcher: (AicrNerEntity) -> SmartActionMatcher.MatchResult?,
    ): ScreenRecDocument {
        if (lines.isEmpty() || (!nerSucceeded && nerEntities.isEmpty())) return this

        val lineStarts = IntArray(lines.size)
        var offset = 0
        for (i in lines.indices) {
            lineStarts[i] = offset
            offset += lines[i].text.length + 1
        }

        val mergedEntities = ArrayList<RecEntity>()
        val seen = HashSet<String>()

        // 1. Preserve high-priority rule-based matches (ShortX cloud/nolink/app links).
        for (existing in entities) {
            val sc = existing.matchResult?.scenario
            if (sc == "cloud_rule" || sc == "nolink_rule" || sc == "app_link") {
                addEntityIfUnique(mergedEntities, seen, existing)
            }
        }

        // 2. Map INerService entities back to exact line bounds/quads.
        for (ner in nerEntities) {
            val nerText = ner.text.trim()
            if (nerText.isEmpty() || isUiNoiseEntityText(nerText)) continue
            val hostIdx = findHostLineIndex(lines, lineStarts, ner) ?: continue
            val hostLine = lines[hostIdx]
            if ((ner.type == AicrNerEntity.TYPE_LOC || ner.type == AicrNerEntity.TYPE_SCHEDULER) &&
                isCommentMetaLine(hostLine.text)
            ) {
                continue
            }
            val match = nerMatcher(ner) ?: continue
            val lineStart = lineStarts[hostIdx]
            val lineLen = hostLine.text.length
            val rawStart = ner.start - lineStart
            val rawEnd = ner.end - lineStart
            val localStart: Int
            val localEnd: Int
            if (rawStart in 0 until lineLen && rawEnd > rawStart) {
                localStart = rawStart
                localEnd = min(lineLen, rawEnd)
            } else {
                val found = hostLine.text.indexOf(nerText)
                if (found >= 0) {
                    localStart = found
                    localEnd = min(lineLen, found + nerText.length)
                } else {
                    localStart = 0
                    localEnd = lineLen
                }
            }
            val bounds = sliceLineBounds(hostLine, localStart, localEnd)
            val quad = sliceLineQuad(hostLine, localStart, localEnd)
            addEntityIfUnique(
                mergedEntities,
                seen,
                RecEntity(
                    text = nerText.replace('\n', ' ').trim(),
                    bounds = bounds,
                    lineIndex = hostLine.lineIndex,
                    start = localStart,
                    end = localEnd,
                    matchResult = match,
                    quad = quad,
                ),
            )
        }

        // 3. Keep remaining non-overlapping fallback entities (let successful NER supersede weak regex addresses).
        for (existing in entities) {
            if (nerSucceeded && existing.matchResult?.ruleName == "address") {
                continue
            }
            addEntityIfUnique(mergedEntities, seen, existing)
        }

        return ScreenRecDocument(lines, mergedEntities)
    }

    companion object {
        fun empty(): ScreenRecDocument = ScreenRecDocument(emptyList(), emptyList())

        fun buildNerInputText(lines: List<RecLine>): String =
            if (lines.isEmpty()) "" else lines.joinToString("\n") { it.text }

        private fun findHostLineIndex(
            lines: List<RecLine>,
            lineStarts: IntArray,
            ner: AicrNerEntity,
        ): Int? {
            if (ner.start >= 0 && ner.end > ner.start) {
                for (i in lines.indices) {
                    val start = lineStarts[i]
                    val end = start + lines[i].text.length
                    if (ner.start in start until end) {
                        return i
                    }
                }
            }
            val needle = ner.text.trim()
            if (needle.isNotEmpty()) {
                val firstLine = needle.lineSequence().firstOrNull()?.trim().orEmpty()
                if (firstLine.isNotEmpty()) {
                    for (i in lines.indices) {
                        if (lines[i].text.contains(firstLine)) {
                            return i
                        }
                    }
                }
            }
            return null
        }

        private fun isCommentMetaLine(text: String): Boolean {
            val t = text.trim()
            if (t.isEmpty()) return false
            return COMMENT_META_LINE_REGEX.matches(t)
        }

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
                var hintX = 0f
                var hintY = 0f
                if (src.chars.size >= 2) {
                    val firstC = toFRect(src.chars.first().box, src.chars.first().polygon)
                    val lastC = toFRect(src.chars.last().box, src.chars.last().polygon)
                    if (firstC != null && lastC != null) {
                        hintX = lastC.centerX - firstC.centerX
                        hintY = lastC.centerY - firstC.centerY
                    }
                }
                val fullRect = toFRect(src.box, src.polygon) ?: continue
                var lineQuad = FQuad.fromCoords(src.box, hintX, hintY, preferLongEdge = lineText.length >= 2)
                    ?: FQuad.fromCoords(src.polygon, hintX, hintY, preferLongEdge = lineText.length >= 2)
                if (lineQuad != null) {
                    val qBounds = lineQuad.boundingRect()
                    if (qBounds.width < fullRect.width * 0.5f || qBounds.height < fullRect.height * 0.5f) {
                        lineQuad = null
                    }
                }
                val lineRect = lineQuad?.boundingRect() ?: fullRect
                val lineUx = if (lineQuad != null && lineQuad.length > 0.001f) (lineQuad.x1 - lineQuad.x0) else hintX
                val lineUy = if (lineQuad != null && lineQuad.length > 0.001f) (lineQuad.y1 - lineQuad.y0) else hintY
                val nextPara = if (i + 1 < rawLines.size) rawLines[i + 1].paragraphIndex else -1
                val isParaEnd = (i == rawLines.lastIndex) || (nextPara != src.paragraphIndex)

                val chars = ArrayList<RecChar>()
                if (src.chars.isNotEmpty()) {
                    var idx = 0
                    for (cb in src.chars) {
                        val cText = cb.text ?: continue
                        val cQuad = FQuad.fromCoords(cb.box, lineUx, lineUy)
                            ?: FQuad.fromCoords(cb.polygon, lineUx, lineUy)
                        val cRect = cQuad?.boundingRect() ?: toFRect(cb.box, cb.polygon) ?: continue
                        chars.add(RecChar(lines.size, idx++, cText, cRect, quad = cQuad))
                    }
                }
                if (chars.isEmpty() && lineText.isNotEmpty()) {
                    val lenF = lineText.length.toFloat()
                    val step = lineRect.width / lenF
                    for (ci in lineText.indices) {
                        val cQuad = lineQuad?.let { FQuad.sliceAlong(it, ci / lenF, (ci + 1) / lenF) }
                        val cRect = if (cQuad != null) {
                            cQuad.boundingRect()
                        } else {
                            val cl = lineRect.left + ci * step
                            val cr = if (ci == lineText.lastIndex) lineRect.right else cl + step
                            FRect(cl, lineRect.top, cr, lineRect.bottom)
                        }
                        chars.add(
                            RecChar(
                                lineIndex = lines.size,
                                charIndex = ci,
                                text = lineText[ci].toString(),
                                bounds = cRect,
                                quad = cQuad,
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
                            quad = lineQuad,
                        ),
                    )
                }
            }

            val entities = ArrayList<RecEntity>()
            val seen = HashSet<String>()

            // 1. AICR built-in NER entities (strictly filtered to actionable, non-noise spans)
            for (e in result.entities) {
                val et = e.text?.trim().orEmpty()
                if (et.isEmpty() || isUiNoiseEntityText(et)) continue
                val match = smartMatcher(et) ?: continue
                if (match.type == SmartActionMatcher.TYPE_SCHEDULE && isBareCommentDateNoise(et, et)) {
                    continue
                }
                val hostLine = lines.firstOrNull { it.lineIndex == e.lineId }
                val eQuad = FQuad.fromCoords(e.box) ?: FQuad.fromCoords(e.polygon)
                val rect = eQuad?.boundingRect()
                    ?: toFRect(e.box, e.polygon)
                    ?: hostLine?.bounds
                    ?: continue
                if (hostLine != null) {
                    if (!rectsOverlap(rect, hostLine.bounds)) continue
                    if (rect.width > hostLine.bounds.width * 1.2f) continue
                }
                addEntityIfUnique(
                    entities,
                    seen,
                    RecEntity(et, rect, e.lineId, e.start, e.end, match, eQuad ?: hostLine?.quad),
                )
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
                if (match.type == SmartActionMatcher.TYPE_SCHEDULE &&
                    isBareCommentDateNoise(trimmed, span.first)
                ) {
                    continue
                }
                addEntityIfUnique(
                    entities,
                    seen,
                    RecEntity(
                        text = span.first,
                        bounds = span.second,
                        lineIndex = line.lineIndex,
                        start = span.third.first,
                        end = span.third.second,
                        matchResult = match,
                        quad = span.fourth,
                    ),
                )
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
                val rawText = vl.text
                val trimStart = rawText.indexOfFirst { !it.isWhitespace() }
                if (trimStart < 0) continue
                val trimEnd = rawText.indexOfLast { !it.isWhitespace() } + 1
                val text = rawText.substring(trimStart, trimEnd)
                val nextPara = if (i + 1 < sorted.size) sorted[i + 1].paragraphIndex else -1
                val isParaEnd = (i == sorted.lastIndex) || (nextPara != vl.paragraphIndex)
                val edges = vl.charXs?.takeIf { it.size == rawText.length + 1 }?.let { rawEdges ->
                    if (trimStart == 0 && trimEnd == rawText.length) {
                        rawEdges
                    } else {
                        rawEdges.copyOfRange(trimStart, trimEnd + 1)
                    }
                }
                val step = vl.bounds.width / text.length.toFloat()
                val chars = ArrayList<RecChar>(text.length)
                for (ci in text.indices) {
                    val cl: Float
                    val finalRight: Float
                    if (edges != null) {
                        cl = edges[ci].coerceIn(vl.bounds.left, vl.bounds.right)
                        val cr = edges[ci + 1].coerceIn(cl, vl.bounds.right)
                        finalRight = if (cr > cl) cr else (cl + 1f).coerceAtMost(vl.bounds.right)
                    } else {
                        cl = vl.bounds.left + ci * step
                        finalRight = if (ci == text.lastIndex) vl.bounds.right else cl + step
                    }
                    chars.add(
                        RecChar(
                            lineIndex = lines.size,
                            charIndex = ci,
                            text = text[ci].toString(),
                            bounds = FRect(cl, vl.bounds.top, finalRight, vl.bounds.bottom),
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
                        if (match.type != SmartActionMatcher.TYPE_SCHEDULE ||
                            !isBareCommentDateNoise(text, span.first)
                        ) {
                            addEntityIfUnique(
                                entities,
                                seenEntities,
                                RecEntity(
                                    text = span.first,
                                    bounds = span.second,
                                    lineIndex = lineIdx,
                                    start = span.third.first,
                                    end = span.third.second,
                                    matchResult = match,
                                    quad = span.fourth,
                                ),
                            )
                        }
                    }
                }
            }
            collectAdjacentScheduleEntities(lines, entities, seenEntities)
            return ScreenRecDocument(lines, entities)
        }

        /**
         * Stage 2 merge (View-First, Flyme-style): preserves exact View-tree / Canvas-captured
         * text lines whenever available, and appends only non-overlapping OCR lines (e.g. text
         * rendered inside images, videos, or WebViews).
         */
        fun mergeViewAndOcr(
            viewDoc: ScreenRecDocument,
            ocrDoc: ScreenRecDocument,
        ): ScreenRecDocument {
            if (viewDoc.lines.isEmpty()) return ocrDoc
            if (ocrDoc.lines.isEmpty()) return viewDoc

            val extraOcrLines = ArrayList<RecLine>()
            for (ol in ocrDoc.lines) {
                val overlapsView = viewDoc.lines.any { vl ->
                    val l = max(ol.bounds.left, vl.bounds.left)
                    val t = max(ol.bounds.top, vl.bounds.top)
                    val r = min(ol.bounds.right, vl.bounds.right)
                    val b = min(ol.bounds.bottom, vl.bounds.bottom)
                    if (r <= l || b <= t) {
                        false
                    } else {
                        val inter = (r - l) * (b - t)
                        val minArea = min(ol.bounds.width * ol.bounds.height, vl.bounds.width * vl.bounds.height)
                            .coerceAtLeast(1f)
                        if (inter / minArea >= 0.25f) {
                            true
                        } else {
                            val vertRatio = (b - t) / min(ol.bounds.height, vl.bounds.height).coerceAtLeast(1f)
                            val horizRatio = (r - l) / min(ol.bounds.width, vl.bounds.width).coerceAtLeast(1f)
                            vertRatio >= 0.45f && horizRatio >= 0.35f
                        }
                    }
                }
                if (!overlapsView) {
                    extraOcrLines.add(ol)
                }
            }
            if (extraOcrLines.isEmpty()) return viewDoc

            val combined = (viewDoc.lines + extraOcrLines)
                .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
            val reindexed = combined.mapIndexed { li, line ->
                line.copy(
                    lineIndex = li,
                    chars = line.chars.mapIndexed { ci, ch -> ch.copy(lineIndex = li, charIndex = ci) },
                )
            }
            val mergedEntities = ArrayList<RecEntity>()
            val seen = HashSet<String>()
            for (ve in viewDoc.entities) {
                addEntityIfUnique(mergedEntities, seen, ve)
            }
            for (oe in ocrDoc.entities) {
                addEntityIfUnique(mergedEntities, seen, oe)
            }
            collectAdjacentScheduleEntities(reindexed, mergedEntities, seen)
            return ScreenRecDocument(reindexed, mergedEntities)
        }

        private fun addEntityIfUnique(
            entities: MutableList<RecEntity>,
            seen: MutableSet<String>,
            candidate: RecEntity,
        ): Boolean {
            if (candidate.matchResult == null) return false
            val key = "${candidate.text}@${candidate.bounds.left.toInt() / 8},${candidate.bounds.top.toInt() / 8}"
            if (key in seen) return false
            val duplicate = entities.any { existing ->
                val minRatio = overlapMinRatio(existing.bounds, candidate.bounds)
                if (minRatio >= 0.35f) {
                    true
                } else {
                    val hMin = min(existing.bounds.height, candidate.bounds.height).coerceAtLeast(1f)
                    val sameBand = abs(existing.bounds.centerY - candidate.bounds.centerY) < hMin * 0.6f
                    val horizOv = min(existing.bounds.right, candidate.bounds.right) -
                        max(existing.bounds.left, candidate.bounds.left)
                    sameBand && horizOv > 0f
                }
            }
            if (duplicate) return false
            seen.add(key)
            entities.add(candidate)
            return true
        }

        private fun rectsOverlap(a: FRect, b: FRect): Boolean {
            val l = max(a.left, b.left)
            val t = max(a.top, b.top)
            val r = min(a.right, b.right)
            val bt = min(a.bottom, b.bottom)
            return r > l && bt > t
        }

        private fun overlapMinRatio(a: FRect, b: FRect): Float {
            val l = max(a.left, b.left)
            val t = max(a.top, b.top)
            val r = min(a.right, b.right)
            val bt = min(a.bottom, b.bottom)
            if (r <= l || bt <= t) return 0f
            val inter = (r - l) * (bt - t)
            val minArea = min(a.width * a.height, b.width * b.height).coerceAtLeast(1f)
            return inter / minArea
        }

        /**
         * Pairs adjacent date-only + time lines (e.g. "今天" directly above "01:43") into a single
         * SmartActionMatcher schedule entity anchored on the date line (never spanning two rows).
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
                if (t1.isEmpty() || t1.length > 20) continue
                if (!SCHEDULE_DATE_ONLY_REGEX.containsMatchIn(t1)) continue
                if (SCHEDULE_TIME_ONLY_REGEX.containsMatchIn(t1)) continue
                val h1 = first.bounds.height.coerceAtLeast(1f)
                for (j in i + 1 until min(lines.size, i + 4)) {
                    val second = lines[j]
                    val gapY = second.bounds.top - first.bounds.bottom
                    if (gapY > h1 * 1.6f) break
                    if (gapY < -h1 * 0.15f) continue
                    val horizOverlap = min(first.bounds.right, second.bounds.right) -
                        max(first.bounds.left, second.bounds.left)
                    if (horizOverlap <= 0f) continue
                    val t2 = second.text.trim()
                    if (t2.isEmpty() || t2.length > 12) continue
                    if (!SCHEDULE_TIME_ONLY_REGEX.containsMatchIn(t2)) continue
                    val combined = "$t1 $t2"
                    val match = SmartActionMatcher.matchSchedule(combined) ?: continue
                    addEntityIfUnique(
                        entities,
                        seen,
                        RecEntity(combined, first.bounds, first.lineIndex, 0, t1.length, match, first.quad),
                    )
                    break
                }
            }
        }

        private val UI_NOISE_ENTITY_REGEX = Regex("""^(\u5c55\u5f00\s*\d+\s*\u6761\u56de\u590d.*|\u6536\u8d77.*\u56de\u590d.*|\d+[\u4e07\u5343\u767ekKmM+]*)$""")
        private val COMMENT_META_LINE_REGEX = Regex(
            """^(?:\d+\s*(?:\u5929|\u5c0f\u65f6|\u5206\u949f)\u524d.*|(?:\u6628\u5929|\u524d\u5929)\s+\d{1,2}:\d{2}.*|\d{1,2}-\d{1,2}\s*[\u00b7\s].*(?:\u56de\u590d|\u5317\u4eac|\u4e0a\u6d77|\u5e7f\u4e1c|\u6c5f\u82cf|\u6d59\u6c5f|\u5c71\u4e1c|\u6cb3\u5357|\u56db\u5ddd|\u6e56\u5317|\u6e56\u5357|\u798f\u5efa|\u5b89\u5fbd|\u6cb3\u5317|\u9655\u897f|\u8fbd\u5b81|\u9ed1\u9f99\u6c5f|\u5409\u6797|\u6c5f\u897f|\u5e7f\u897f|\u4e91\u5357|\u5c71\u897f|\u8d35\u5dde|\u91cd\u5e86|\u5929\u6d25|\u5185\u8499\u53e4|\u65b0\u7586|\u7518\u8083|\u6d77\u5357|\u5b81\u590f|\u9752\u6d77|\u897f\u85cf|\u9999\u6e2f|\u6fb3\u95e8|\u53f0\u6e7e).*)$""",
        )
        private val SCHEDULE_DATE_ONLY_REGEX = Regex("""\u4eca\u5929|\u4eca\u65e5|\u660e\u5929|\u660e\u65e5|\u540e\u5929|\u5927\u540e\u5929|(?:\u4e0b|\u672c)?(?:\u5468|\u661f\u671f|\u793c\u62dc)[\u4e00\u4e8c\u4e09\u56db\u4e94\u516d\u65e5\u5929]|(?:\d{4}\s*[\u5e74\-/.]\s*)?\d{1,2}\s*\u6708\s*\d{1,2}\s*[\u65e5\u53f7]?""")
        private val SCHEDULE_TIME_ONLY_REGEX = Regex("""\d{1,2}\s*[:：]\s*\d{2}(?!\d)|\d{1,2}\s*[\u70b9\u65f6]""")
        private val BARE_SLASH_DATE_REGEX = Regex("""^\d{1,2}\s*[\-/]\s*\d{1,2}$""")
        private val SCHEDULE_SPAN_REGEX = Regex("""(?:\d{4}\s*[\u5e74\-/.]\s*)?\d{1,2}\s*(?:\u6708\s*\d{1,2}\s*[\u65e5\u53f7]?|[\-/]\s*\d{1,2})(?!\d)|(?:\u4eca\u5929|\u660e\u5929|\u540e\u5929|\u5927\u540e\u5929|\u5468[\u4e00\u4e8c\u4e09\u56db\u4e94\u516d\u65e5\u5929]|\u661f\u671f[\u4e00\u4e8c\u4e09\u56db\u4e94\u516d\u65e5\u5929]|\d{1,2}:\d{2})""")

        private fun isUiNoiseEntityText(text: String): Boolean {
            val t = text.trim()
            return t.isEmpty() || UI_NOISE_ENTITY_REGEX.matches(t)
        }

        private fun isBareCommentDateNoise(rawLineText: String, spanText: String): Boolean {
            val span = spanText.trim()
            if (BARE_SLASH_DATE_REGEX.matches(span)) {
                val hasTimeOnLine = SCHEDULE_TIME_ONLY_REGEX.containsMatchIn(rawLineText)
                val hasChineseDate = rawLineText.contains('月') || rawLineText.contains('年')
                if (!hasTimeOnLine && !hasChineseDate) return true
            }
            return false
        }

        private data class EntitySpan(
            val first: String,
            val second: FRect,
            val third: Pair<Int, Int>,
            val fourth: FQuad?,
        )

        private fun resolveEntitySpanBounds(
            line: RecLine,
            match: SmartActionMatcher.MatchResult,
        ): EntitySpan {
            val raw = line.text
            if (match.type == SmartActionMatcher.TYPE_SCHEDULE) {
                val m = SCHEDULE_SPAN_REGEX.find(raw)
                if (m != null) {
                    val s = m.range.first
                    val e = m.range.last + 1
                    val rect = sliceLineBounds(line, s, e)
                    val quad = sliceLineQuad(line, s, e)
                    return EntitySpan(raw.substring(s, e), rect, s to e, quad)
                }
            }
            return EntitySpan(raw.trim(), line.bounds, 0 to raw.trim().length, line.quad)
        }

        private fun sliceLineQuad(line: RecLine, start: Int, end: Int): FQuad? {
            val lq = line.quad ?: return null
            val len = line.text.length.coerceAtLeast(1).toFloat()
            return FQuad.sliceAlong(lq, start / len, end / len)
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
                val cq = ch.quad
                val hit = if (cq != null && cq.isRotated) {
                    cq.contains(x, y, padX * 0.6f, padY)
                } else {
                    ch.bounds.contains(x, y, padX * 0.6f, padY)
                }
                if (hit) {
                    val cx = if (cq != null && cq.isRotated) cq.centerX else ch.bounds.centerX
                    val cy = if (cq != null && cq.isRotated) cq.centerY else ch.bounds.centerY
                    val dx = x - cx
                    val dy = y - cy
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
