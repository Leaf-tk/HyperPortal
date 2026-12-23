// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenRecImageDetectorTest {

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun fillRect(pixels: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int, color: Int) {
        for (y in y0 until y1) {
            val off = y * w
            for (x in x0 until x1) {
                pixels[off + x] = color
            }
        }
    }

    @Test
    fun detectsStickerAndScreenshotWhileIgnoringTextBubbleAndBars() {
        val w = 240
        val h = 520
        val bg = argb(232, 232, 234)
        val pixels = IntArray(w * h) { bg }

        // Status bar content (must be ignored)
        fillRect(pixels, w, 10, 4, 230, 26, argb(30, 30, 30))

        // Text bubble with OCR mask (must be ignored)
        fillRect(pixels, w, 24, 52, 160, 88, argb(255, 255, 255))
        val ocrLines = listOf(FRect(24f, 52f, 160f, 88f))

        // Red sticker (like the chat sticker in user's screenshot)
        fillRect(pixels, w, 28, 120, 108, 200, argb(220, 62, 74))

        // Orange-red screenshot card
        fillRect(pixels, w, 72, 260, 212, 460, argb(242, 102, 56))
        fillRect(pixels, w, 96, 290, 188, 430, argb(220, 224, 232))

        val boxes = ScreenRecImageDetector.detectOnRgbGrid(
            pixels = pixels,
            width = w,
            height = h,
            ocrTextRects = ocrLines,
            safeTop = 32,
            safeBottom = 500,
            minSizeGrid = 24f,
        )

        assertEquals("Expected sticker + screenshot card, got: $boxes", 2, boxes.size)
        assertTrue("First box should cover sticker: ${boxes[0]}", boxes[0].contains(68f, 160f))
        assertTrue("Second box should cover screenshot: ${boxes[1]}", boxes[1].contains(142f, 360f))
    }
}
