// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ocr

import com.github.leaf.hyperportal.data.HyperPortalPreferences
import com.github.leaf.hyperportal.screenrec.FlymeSelectionEngine
import com.github.leaf.hyperportal.screenrec.ScreenRecDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MlKitTextMapperTest {

    @Test
    fun synthesizesSpacesBetweenLatinElementsForSelection() {
        val line = MlKitTextMapper.RawLine(
            text = "Hello World",
            quad = MlKitTextMapper.RawQuad(10f, 10f, 200f, 10f, 200f, 40f, 10f, 40f),
            elements = listOf(
                MlKitTextMapper.RawElement(
                    text = "Hello",
                    quad = MlKitTextMapper.RawQuad(10f, 10f, 90f, 10f, 90f, 40f, 10f, 40f),
                    symbols = listOf(
                        MlKitTextMapper.RawSymbol("H", MlKitTextMapper.RawQuad(10f, 10f, 26f, 10f, 26f, 40f, 10f, 40f)),
                        MlKitTextMapper.RawSymbol("e", MlKitTextMapper.RawQuad(26f, 10f, 42f, 10f, 42f, 40f, 26f, 40f)),
                        MlKitTextMapper.RawSymbol("l", MlKitTextMapper.RawQuad(42f, 10f, 58f, 10f, 58f, 40f, 42f, 40f)),
                        MlKitTextMapper.RawSymbol("l", MlKitTextMapper.RawQuad(58f, 10f, 74f, 10f, 74f, 40f, 58f, 40f)),
                        MlKitTextMapper.RawSymbol("o", MlKitTextMapper.RawQuad(74f, 10f, 90f, 10f, 90f, 40f, 74f, 40f)),
                    ),
                ),
                MlKitTextMapper.RawElement(
                    text = "World",
                    quad = MlKitTextMapper.RawQuad(110f, 10f, 200f, 10f, 200f, 40f, 110f, 40f),
                    symbols = listOf(
                        MlKitTextMapper.RawSymbol("W", MlKitTextMapper.RawQuad(110f, 10f, 128f, 10f, 128f, 40f, 110f, 40f)),
                        MlKitTextMapper.RawSymbol("o", MlKitTextMapper.RawQuad(128f, 10f, 146f, 10f, 146f, 40f, 128f, 40f)),
                        MlKitTextMapper.RawSymbol("r", MlKitTextMapper.RawQuad(146f, 10f, 164f, 10f, 164f, 40f, 146f, 40f)),
                        MlKitTextMapper.RawSymbol("l", MlKitTextMapper.RawQuad(164f, 10f, 182f, 10f, 182f, 40f, 164f, 40f)),
                        MlKitTextMapper.RawSymbol("d", MlKitTextMapper.RawQuad(182f, 10f, 200f, 10f, 200f, 40f, 182f, 40f)),
                    ),
                ),
            ),
        )
        val result = MlKitTextMapper.toAicrOcrResult(
            fullText = "Hello World",
            blocks = listOf(MlKitTextMapper.RawBlock(listOf(line))),
            scaleX = 1f,
            scaleY = 1f,
            origW = 500,
            origH = 500,
        )
        assertEquals(1, result.lines.size)
        assertEquals(11, result.lines[0].chars.size)
        val spaceChar = result.lines[0].chars[5]
        assertEquals(" ", spaceChar.text)
        assertEquals(90f, spaceChar.box[0], 0.01f)
        assertEquals(110f, spaceChar.box[2], 0.01f)

        val doc = ScreenRecDocument.buildFromOcr(result) { null }
        val engine = FlymeSelectionEngine(doc.lines)
        engine.selectAll()
        assertEquals("Hello World", engine.getSelectedText())
    }

    @Test
    fun doesNotInsertSpacesBetweenAdjacentCjkElements() {
        val line = MlKitTextMapper.RawLine(
            text = "中文日本語한국어",
            quad = MlKitTextMapper.RawQuad(0f, 0f, 240f, 0f, 240f, 30f, 0f, 30f),
            elements = listOf(
                MlKitTextMapper.RawElement("中文", MlKitTextMapper.RawQuad(0f, 0f, 60f, 0f, 60f, 30f, 0f, 30f)),
                MlKitTextMapper.RawElement("日本語", MlKitTextMapper.RawQuad(60f, 0f, 150f, 0f, 150f, 30f, 60f, 30f)),
                MlKitTextMapper.RawElement("한국어", MlKitTextMapper.RawQuad(150f, 0f, 240f, 0f, 240f, 30f, 150f, 30f)),
            ),
        )
        val result = MlKitTextMapper.toAicrOcrResult(
            fullText = "中文日本語한국어",
            blocks = listOf(MlKitTextMapper.RawBlock(listOf(line))),
            scaleX = 1f,
            scaleY = 1f,
            origW = 300,
            origH = 100,
        )
        val chars = result.lines[0].chars
        assertEquals(8, chars.size)
        assertFalse(chars.any { it.text.isBlank() })
        assertEquals("中文日本語한국어", chars.joinToString("") { it.text })
    }

    @Test
    fun assignsParagraphIndicesAndScalesRotatedQuads() {
        val rotated = MlKitTextMapper.RawQuad(10f, 20f, 110f, 40f, 104f, 70f, 4f, 50f)
        val blocks = listOf(
            MlKitTextMapper.RawBlock(
                listOf(
                    MlKitTextMapper.RawLine("Line1", rotated),
                    MlKitTextMapper.RawLine("Line2", MlKitTextMapper.RawQuad(10f, 80f, 110f, 80f, 110f, 100f, 10f, 100f)),
                ),
            ),
            MlKitTextMapper.RawBlock(
                listOf(
                    MlKitTextMapper.RawLine("Para2", MlKitTextMapper.RawQuad(10f, 140f, 110f, 140f, 110f, 160f, 10f, 160f)),
                ),
            ),
        )
        val result = MlKitTextMapper.toAicrOcrResult(
            fullText = "",
            blocks = blocks,
            scaleX = 2f,
            scaleY = 1.5f,
            origW = 1080,
            origH = 2400,
        )
        assertEquals(3, result.lines.size)
        assertEquals(0, result.lines[0].paragraphIndex)
        assertEquals(0, result.lines[1].paragraphIndex)
        assertEquals(1, result.lines[2].paragraphIndex)
        assertEquals(0, result.lines[0].lineId)
        assertEquals(1, result.lines[1].lineId)
        assertEquals(2, result.lines[2].lineId)

        // Rotated quad scaled by (2f, 1.5f)
        val p = result.lines[0].polygon
        assertEquals(20f, p[0], 0.01f)
        assertEquals(30f, p[1], 0.01f)
        assertEquals(220f, p[2], 0.01f)
        assertEquals(60f, p[3], 0.01f)
        assertEquals(208f, p[4], 0.01f)
        assertEquals(105f, p[5], 0.01f)
        assertEquals(8f, p[6], 0.01f)
        assertEquals(75f, p[7], 0.01f)
        assertEquals(1080, result.imageWidth)
        assertEquals(2400, result.imageHeight)
        assertEquals("Line1\nLine2\nPara2", result.text)
    }

    @Test
    fun mergedRecognizerBinaryPbContainsAllFourScripts() {
        val candidates = listOf(
            File("src/main/assets/mlkit-google-ocr-models/taser_tflite_gocrjapanese_and_latin_mbv2_aksara_layout_gcn_mobile_recognizer.binarypb"),
            File("bridge/src/main/assets/mlkit-google-ocr-models/taser_tflite_gocrjapanese_and_latin_mbv2_aksara_layout_gcn_mobile_recognizer.binarypb"),
        )
        val pbFile = candidates.firstOrNull { it.isFile }
        assertTrue("4-in-1 recognizer.binarypb asset missing", pbFile != null)
        val bytes = pbFile!!.readBytes()
        assertEquals(482, bytes.size)

        val topFields = parseProtoFields(bytes)
        assertEquals("type.googleapis.com/google_ocr.MultiPassLineRecognitionMutatorConfig", topFields.first { it.first == 1 }.second.toString(Charsets.UTF_8))
        val innerFields = parseProtoFields(topFields.first { it.first == 2 }.second)
        val scripts = innerFields
            .filter { it.first == 1 }
            .map { parseProtoFields(it.second).first { f -> f.first == 1 }.second.toString(Charsets.UTF_8) }
        assertEquals(listOf("Latn", "Jpan", "Hani", "Kore"), scripts)
    }

    @Test
    fun normalizesOcrEnginePreference() {
        assertEquals(HyperPortalPreferences.OCR_ENGINE_MLKIT, HyperPortalPreferences.normalizeScreenRecOcrEngine(null))
        assertEquals(HyperPortalPreferences.OCR_ENGINE_MLKIT, HyperPortalPreferences.normalizeScreenRecOcrEngine("unknown"))
        assertEquals(HyperPortalPreferences.OCR_ENGINE_MLKIT, HyperPortalPreferences.normalizeScreenRecOcrEngine("mlkit"))
        assertEquals(HyperPortalPreferences.OCR_ENGINE_AICR, HyperPortalPreferences.normalizeScreenRecOcrEngine("aicr"))
    }

    private fun parseProtoFields(buf: ByteArray): List<Pair<Int, ByteArray>> {
        val out = ArrayList<Pair<Int, ByteArray>>()
        var i = 0
        while (i < buf.size) {
            val (tag, nextI) = readVarint(buf, i)
            i = nextI
            val fieldNum = (tag ushr 3).toInt()
            when ((tag and 7L).toInt()) {
                0 -> {
                    val (_, after) = readVarint(buf, i)
                    i = after
                }
                1 -> i += 8
                5 -> i += 4
                2 -> {
                    val (len, afterLen) = readVarint(buf, i)
                    i = afterLen
                    val slice = buf.copyOfRange(i, i + len.toInt())
                    i += len.toInt()
                    out.add(fieldNum to slice)
                }
                else -> throw AssertionError("Unexpected wire type at $i")
            }
        }
        return out
    }

    private fun readVarint(buf: ByteArray, start: Int): Pair<Long, Int> {
        var i = start
        var value = 0L
        var shift = 0
        while (true) {
            val b = buf[i++].toInt() and 0xff
            value = value or ((b and 0x7f).toLong() shl shift)
            if ((b and 0x80) == 0) return value to i
            shift += 7
        }
    }
}
