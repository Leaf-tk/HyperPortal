// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ocr

import kotlin.math.hypot

/**
 * Pure-JVM mapper from ML Kit Text Recognition v2 hierarchy into [AicrOcrResult]
 * so coordinate scaling, quad preservation, and whitespace synthesis stay unit-testable
 * without Android framework dependencies.
 */
object MlKitTextMapper {

    /** Four corner points ordered TL(0), TR(1), BR(2), BL(3). */
    data class RawQuad(
        val x0: Float,
        val y0: Float,
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val x3: Float,
        val y3: Float,
    ) {
        fun scaled(sx: Float, sy: Float): FloatArray = floatArrayOf(
            x0 * sx, y0 * sy,
            x1 * sx, y1 * sy,
            x2 * sx, y2 * sy,
            x3 * sx, y3 * sy,
        )

        fun slice(t0: Float, t1: Float): RawQuad {
            val a = t0.coerceIn(0f, 1f)
            val b = t1.coerceIn(a, 1f)
            return RawQuad(
                x0 = x0 + (x1 - x0) * a,
                y0 = y0 + (y1 - y0) * a,
                x1 = x0 + (x1 - x0) * b,
                y1 = y0 + (y1 - y0) * b,
                x2 = x3 + (x2 - x3) * b,
                y2 = y3 + (y2 - y3) * b,
                x3 = x3 + (x2 - x3) * a,
                y3 = y3 + (y2 - y3) * a,
            )
        }
    }

    data class RawSymbol(
        val text: String,
        val quad: RawQuad?,
        val confidence: Float = 1f,
    )

    data class RawElement(
        val text: String,
        val quad: RawQuad?,
        val symbols: List<RawSymbol> = emptyList(),
        val confidence: Float = 1f,
    )

    data class RawLine(
        val text: String,
        val quad: RawQuad?,
        val elements: List<RawElement> = emptyList(),
        val confidence: Float = 1f,
        val recognizedLanguage: String = "",
    )

    data class RawBlock(
        val lines: List<RawLine>,
    )

    fun toAicrOcrResult(
        fullText: String,
        blocks: List<RawBlock>,
        scaleX: Float,
        scaleY: Float,
        origW: Int,
        origH: Int,
    ): AicrOcrResult {
        val outLines = ArrayList<AicrOcrResult.Line>()
        var nextLineId = 0

        for ((blockIndex, block) in blocks.withIndex()) {
            for (line in block.lines) {
                val lineText = line.text
                if (lineText.isBlank()) continue
                val lineQuad = line.quad ?: continue
                val scaledLineBox = lineQuad.scaled(scaleX, scaleY)
                val chars = ArrayList<AicrOcrResult.CharBox>()

                if (line.elements.isNotEmpty()) {
                    var cursor = 0
                    for (el in line.elements) {
                        if (el.text.isEmpty()) continue
                        val idx = lineText.indexOf(el.text, cursor)
                        if (idx > cursor && chars.isNotEmpty()) {
                            val gapText = lineText.substring(cursor, idx)
                            val prevBox = chars.last().box
                            val nextQuad = el.symbols.firstOrNull { it.quad != null }?.quad ?: el.quad
                            val nextBox = nextQuad?.scaled(scaleX, scaleY)
                            val spaceBox = buildSpaceQuad(prevBox, nextBox)
                            chars.add(AicrOcrResult.CharBox(gapText, spaceBox, spaceBox, 1f))
                        }
                        if (idx >= 0) {
                            cursor = idx + el.text.length
                        }

                        val elQuad = el.quad ?: lineQuad
                        if (el.symbols.isNotEmpty()) {
                            val symCount = el.symbols.size.toFloat()
                            for ((si, sym) in el.symbols.withIndex()) {
                                if (sym.text.isEmpty()) continue
                                val symQuad = sym.quad ?: elQuad.slice(si / symCount, (si + 1) / symCount)
                                val symBox = symQuad.scaled(scaleX, scaleY)
                                chars.add(
                                    AicrOcrResult.CharBox(
                                        sym.text,
                                        symBox,
                                        symBox,
                                        sym.confidence,
                                    ),
                                )
                            }
                        } else {
                            val lenF = el.text.length.toFloat()
                            for (ci in el.text.indices) {
                                val cBox = elQuad.slice(ci / lenF, (ci + 1) / lenF).scaled(scaleX, scaleY)
                                chars.add(
                                    AicrOcrResult.CharBox(
                                        el.text[ci].toString(),
                                        cBox,
                                        cBox,
                                        el.confidence,
                                    ),
                                )
                            }
                        }
                    }
                } else {
                    val lenF = lineText.length.toFloat()
                    for (ci in lineText.indices) {
                        val cBox = lineQuad.slice(ci / lenF, (ci + 1) / lenF).scaled(scaleX, scaleY)
                        chars.add(
                            AicrOcrResult.CharBox(
                                lineText[ci].toString(),
                                cBox,
                                cBox,
                                line.confidence,
                            ),
                        )
                    }
                }

                if (chars.isNotEmpty()) {
                    outLines.add(
                        AicrOcrResult.Line(
                            lineText,
                            scaledLineBox,
                            scaledLineBox,
                            nextLineId++,
                            blockIndex,
                            line.confidence,
                            chars,
                        ),
                    )
                }
            }
        }

        val resolvedText = if (fullText.isNotBlank()) {
            fullText
        } else {
            outLines.joinToString("\n") { it.text }
        }
        return AicrOcrResult(resolvedText, outLines, emptyList(), origW, origH)
    }

    /**
     * Synthesizes a quad spanning from the previous char's right edge (`TR..BR`)
     * to the next element's left edge (`TL..BL`), falling back to a 2px thin quad
     * extending along the previous char's reading direction when degenerate.
     */
    private fun buildSpaceQuad(prevBox: FloatArray, nextBox: FloatArray?): FloatArray {
        val prevTlX = prevBox[0]
        val prevTlY = prevBox[1]
        val prevTrX = prevBox[2]
        val prevTrY = prevBox[3]
        val prevBrX = prevBox[4]
        val prevBrY = prevBox[5]

        val dirX = prevTrX - prevTlX
        val dirY = prevTrY - prevTlY
        val dirLen = hypot(dirX, dirY)
        val ux = if (dirLen > 1e-3f) dirX / dirLen else 1f
        val uy = if (dirLen > 1e-3f) dirY / dirLen else 0f

        if (nextBox != null && nextBox.size == 8) {
            val nextTlX = nextBox[0]
            val nextTlY = nextBox[1]
            val nextBlX = nextBox[6]
            val nextBlY = nextBox[7]
            val forwardDist = (nextTlX - prevTrX) * ux + (nextTlY - prevTrY) * uy
            if (forwardDist > 0.5f) {
                return floatArrayOf(
                    prevTrX, prevTrY,
                    nextTlX, nextTlY,
                    nextBlX, nextBlY,
                    prevBrX, prevBrY,
                )
            }
        }

        val pad = 2f
        return floatArrayOf(
            prevTrX, prevTrY,
            prevTrX + ux * pad, prevTrY + uy * pad,
            prevBrX + ux * pad, prevBrY + uy * pad,
            prevBrX, prevBrY,
        )
    }
}
