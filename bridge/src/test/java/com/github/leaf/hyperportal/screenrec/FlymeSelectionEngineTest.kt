// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import com.github.leaf.hyperportal.ocr.AicrOcrResult
import com.github.leaf.hyperportal.smart.SmartActionMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class FlymeSelectionEngineTest {

    private fun makeLine(
        lineIndex: Int,
        paragraphIndex: Int,
        text: String,
        top: Float,
        bottom: Float,
        isParagraphEnd: Boolean,
        charWidth: Float = 20f,
    ): RecLine {
        val chars = text.mapIndexed { idx, c ->
            RecChar(
                lineIndex = lineIndex,
                charIndex = idx,
                text = c.toString(),
                bounds = FRect(idx * charWidth, top, (idx + 1) * charWidth, bottom),
            )
        }
        return RecLine(
            lineIndex = lineIndex,
            paragraphIndex = paragraphIndex,
            text = text,
            bounds = FRect(0f, top, text.length * charWidth, bottom),
            chars = chars,
            isParagraphEnd = isParagraphEnd,
        )
    }

    @Test
    fun directForwardAndReverseSwipeSelectsWithoutLongPress() {
        val engine = FlymeSelectionEngine(
            listOf(makeLine(0, 0, "ABCDEF", 10f, 50f, true)),
        )
        assertTrue(engine.onDown(10f, 30f)) // 'A'
        engine.onMove(70f, 30f) // 'D'
        engine.onUp()
        assertEquals("ABCD", engine.getSelectedText())

        engine.clearSelection()
        assertTrue(engine.onDown(90f, 30f)) // 'E'
        engine.onMove(30f, 30f) // 'B'
        engine.onUp()
        assertEquals("BCDE", engine.getSelectedText())
    }

    @Test
    fun discontinuousMultiBlockSelectionConcatenatesInReadingOrder() {
        val engine = FlymeSelectionEngine(
            listOf(
                makeLine(0, 0, "Hello", 10f, 40f, isParagraphEnd = false),
                makeLine(1, 0, "World", 50f, 80f, isParagraphEnd = true),
                makeLine(2, 1, "Second", 100f, 130f, isParagraphEnd = true),
            ),
        )
        // Select "Sec" on line 2 first
        assertTrue(engine.onDown(10f, 115f))
        engine.onMove(50f, 115f)
        engine.onUp()
        assertEquals("Sec", engine.getSelectedText())

        // Then select "He" on line 0 (same paragraph as line 1, separated from line 2 by para end)
        assertTrue(engine.onDown(10f, 25f))
        engine.onMove(30f, 25f)
        engine.onUp()
        assertEquals("HeSec", engine.getSelectedText())

        // Select "Wo" on line 1 (which has isParagraphEnd = true) -> newline before "Sec"
        assertTrue(engine.onDown(10f, 65f))
        engine.onMove(30f, 65f)
        engine.onUp()
        assertEquals("HeWo\nSec", engine.getSelectedText())
    }

    @Test
    fun reverseSwipeOnSelectedCharsDeselectsOnlyTouchedRange() {
        val engine = FlymeSelectionEngine(
            listOf(
                makeLine(0, 0, "ABCDEF", 10f, 40f, true),
                makeLine(1, 1, "XYZ", 60f, 90f, true),
            ),
        )
        // Select ABCDEF and XY
        engine.onDown(10f, 25f)
        engine.onMove(110f, 25f)
        engine.onUp()
        engine.onDown(10f, 75f)
        engine.onMove(30f, 75f)
        engine.onUp()
        assertEquals("ABCDEF\nXY", engine.getSelectedText())

        // Sweep across 'C'..'D' (both already selected) -> deselects CD, keeps AB, EF, XY
        engine.onDown(50f, 25f)
        engine.onMove(70f, 25f)
        engine.onUp()
        assertEquals("ABEF\nXY", engine.getSelectedText())
    }

    @Test
    fun blankSpaceBelowAndAboveAnchorSnapsToLineEdge() {
        val engine = FlymeSelectionEngine(
            listOf(
                makeLine(0, 0, "AB", 10f, 40f, false),
                makeLine(1, 0, "CD", 60f, 90f, true),
            ),
        )
        // Down on 'A', drag far down into blank space -> snaps to end of line 1 ('D')
        assertTrue(engine.onDown(10f, 25f))
        engine.onMove(300f, 200f)
        engine.onUp()
        assertEquals("ABCD", engine.getSelectedText())

        engine.clearSelection()
        // Down on 'D', drag far up into blank space -> snaps to start of line 0 ('A')
        assertTrue(engine.onDown(30f, 75f))
        engine.onMove(-50f, -20f)
        engine.onUp()
        assertEquals("ABCD", engine.getSelectedText())
    }

    @Test
    fun selectAllAndClearSelectionWork() {
        val engine = FlymeSelectionEngine(
            listOf(
                makeLine(0, 0, "12", 10f, 40f, true),
                makeLine(1, 1, "34", 60f, 90f, true),
            ),
        )
        assertFalse(engine.hasSelection())
        assertFalse(engine.isAllSelected())

        engine.selectAll()
        assertTrue(engine.hasSelection())
        assertTrue(engine.isAllSelected())
        assertEquals("12\n34", engine.getSelectedText())

        engine.clearSelection()
        assertFalse(engine.hasSelection())
        assertFalse(engine.isAllSelected())
        assertEquals("", engine.getSelectedText())
    }

    @Test
    fun buildFromViewLinesAndMergeWithOcrDeduplicatesOverlap() {
        val viewDoc = ScreenRecDocument.buildFromViewLines(
            listOf(
                ScreenCaptureSessionStore.ViewTextLine("我在写网页", FRect(10f, 100f, 160f, 140f), 0),
                ScreenCaptureSessionStore.ViewTextLine("仅View文本", FRect(10f, 200f, 180f, 240f), 1),
            ),
        ) { null }
        assertEquals(2, viewDoc.lines.size)
        assertEquals(5, viewDoc.lines[0].chars.size)

        val ocrDoc = ScreenRecDocument(
            lines = listOf(makeLine(0, 0, "我在写网页", 102f, 138f, true, charWidth = 30f)),
            entities = emptyList(),
        )
        val merged = ScreenRecDocument.mergeViewAndOcr(viewDoc, ocrDoc)
        assertEquals(2, merged.lines.size)
        assertEquals("我在写网页", merged.lines[0].text)
        assertEquals("仅View文本", merged.lines[1].text)
    }

    @Test
    fun buildFromOcrParsesEightFloatQuadAndLegacyFourFloatBox() {
        val quadLine = AicrOcrResult.Line(
            "ExteraGram",
            null,
            // AICR oriented quad: TL -> BL -> BR -> TR
            floatArrayOf(100f, 200f, 102f, 240f, 500f, 238f, 498f, 198f),
            0,
            0,
            0.99f,
            listOf(
                AicrOcrResult.CharBox(
                    "E",
                    null,
                    floatArrayOf(100f, 200f, 102f, 240f, 140f, 239f, 138f, 199f),
                    0.99f,
                ),
            ),
        )
        val legacyLine = AicrOcrResult.Line(
            "Legacy",
            null,
            floatArrayOf(20f, 300f, 220f, 340f),
            1,
            1,
            0.95f,
            emptyList(),
        )
        val doc = ScreenRecDocument.buildFromOcr(
            AicrOcrResult("ExteraGram\nLegacy", listOf(quadLine, legacyLine)),
        ) { null }
        assertEquals(2, doc.lines.size)
        val qBounds = doc.lines[0].bounds
        assertEquals(100f, qBounds.left, 0.01f)
        assertEquals(198f, qBounds.top, 0.01f)
        assertEquals(500f, qBounds.right, 0.01f)
        assertEquals(240f, qBounds.bottom, 0.01f)
        assertEquals(400f, qBounds.width, 0.01f)
        assertEquals(40f, doc.lines[0].chars[0].bounds.width, 0.01f)

        val lBounds = doc.lines[1].bounds
        assertEquals(20f, lBounds.left, 0.01f)
        assertEquals(300f, lBounds.top, 0.01f)
        assertEquals(220f, lBounds.right, 0.01f)
        assertEquals(340f, lBounds.bottom, 0.01f)
    }

    @Test
    fun slantedOcrQuadPreservesAngleAndAccurateRotatedHitTesting() {
        // 30-degree slanted line starting at (100, 300), length 240, thickness 40
        val angle = Math.toRadians(30.0)
        val ux = cos(angle).toFloat()
        val uy = sin(angle).toFloat()
        val vx = -uy
        val vy = ux
        val len = 240f
        val thick = 40f
        fun pt(u: Float, v: Float) = (100f + ux * u + vx * v) to (300f + uy * u + vy * v)
        fun aicrQuad(u0: Float, u1: Float): FloatArray {
            val tl = pt(u0, 0f)
            val bl = pt(u0, thick)
            val br = pt(u1, thick)
            val tr = pt(u1, 0f)
            // AICR wire order: TL -> BL -> BR -> TR
            return floatArrayOf(tl.first, tl.second, bl.first, bl.second, br.first, br.second, tr.first, tr.second)
        }

        val line = AicrOcrResult.Line(
            "ABCD",
            aicrQuad(0f, len),
            aicrQuad(0f, len),
            0,
            0,
            0.99f,
            emptyList(),
        )
        val doc = ScreenRecDocument.buildFromOcr(AicrOcrResult("ABCD", listOf(line))) { null }
        val q = doc.lines[0].quad
        assertNotNull(q)
        assertTrue(q!!.isRotated)
        assertEquals(30f, q.angleDeg, 0.5f)
        assertEquals(4, doc.lines[0].chars.size)

        val engine = FlymeSelectionEngine(doc.lines)
        // Center of char index 1 ('B'): u=90, v=20 -> MUST hit 'B'
        val onB = pt(90f, 20f)
        val hit = engine.hitTestChar(onB.first, onB.second)
        assertNotNull(hit)
        assertEquals(1, hit!!.charIndex)

        // Point inside the axis-aligned bounding box (top-right corner above line start)
        // but far outside the slanted quad -> MUST miss!
        val outsideInAabb = pt(20f, -90f)
        val miss = engine.hitTestChar(outsideInAabb.first, outsideInAabb.second)
        assertNull(miss)
    }

    @Test
    fun commentTimestampsAndCrossScreenCountsDoNotCreateNoisyEntities() {
        val scheduleMatcher: (String) -> SmartActionMatcher.MatchResult? = { text ->
            SmartActionMatcher.matchSchedule(text)
        }
        val viewDoc = ScreenRecDocument.buildFromViewLines(
            listOf(
                ScreenCaptureSessionStore.ViewTextLine("05-02 山东 回复", FRect(120f, 400f, 420f, 440f), 0),
                ScreenCaptureSessionStore.ViewTextLine("作者赞过", FRect(120f, 450f, 280f, 490f), 1),
                ScreenCaptureSessionStore.ViewTextLine("14", FRect(950f, 400f, 1020f, 440f), 2),
                ScreenCaptureSessionStore.ViewTextLine("今天", FRect(120f, 600f, 220f, 640f), 3),
                ScreenCaptureSessionStore.ViewTextLine("01:43", FRect(120f, 650f, 230f, 690f), 4),
            ),
            scheduleMatcher,
        )
        // Bare comment date "05-02 山东 回复", "作者赞过", and like count "14" must NOT generate entities.
        assertEquals(1, viewDoc.entities.size)
        val entity = viewDoc.entities[0]
        assertEquals("今天 01:43", entity.text)
        // Anchored strictly on "今天" line (never spanning two rows).
        assertEquals(600f, entity.bounds.top, 0.5f)
        assertEquals(640f, entity.bounds.bottom, 0.5f)

        // Merging with an overlapping OCR doc containing the same schedule must not duplicate it.
        val ocrLines = listOf(
            AicrOcrResult.Line("今天", null, floatArrayOf(122f, 602f, 222f, 642f), 0, 0, 0.99f, emptyList()),
            AicrOcrResult.Line("01:43", null, floatArrayOf(122f, 652f, 232f, 692f), 1, 1, 0.99f, emptyList()),
        )
        val ocrDoc = ScreenRecDocument.buildFromOcr(AicrOcrResult("今天\n01:43", ocrLines), scheduleMatcher)
        val merged = ScreenRecDocument.mergeViewAndOcr(viewDoc, ocrDoc)
        assertEquals(1, merged.entities.size)
    }

    @Test
    fun multiPointPolygonDoesNotTruncateLineAndPrefersEightFloatBox() {
        // 16-float multi-point contour (8 vertices across a 400px-wide horizontal line)
        val polygon16 = floatArrayOf(
            100f, 200f,
            230f, 200f,
            360f, 200f,
            500f, 200f,
            500f, 240f,
            360f, 240f,
            230f, 240f,
            100f, 240f,
        )
        assertNull(FQuad.fromCoords(polygon16))

        // 8-float oriented quad box in AICR TL->BL->BR->TR order
        val box8 = floatArrayOf(100f, 200f, 100f, 240f, 500f, 240f, 500f, 200f)
        val line = AicrOcrResult.Line(
            "LineageOS24",
            polygon16,
            box8,
            0,
            0,
            0.99f,
            emptyList(),
        )
        val doc = ScreenRecDocument.buildFromOcr(AicrOcrResult("LineageOS24", listOf(line))) { null }
        assertEquals(1, doc.lines.size)
        assertEquals(400f, doc.lines[0].bounds.width, 0.01f)
        assertEquals(40f, doc.lines[0].bounds.height, 0.01f)
        assertNotNull(doc.lines[0].quad)
        assertFalse(doc.lines[0].quad!!.isRotated)
    }
}
