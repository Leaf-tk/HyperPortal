// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.graphics.Bitmap
import android.graphics.RectF
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Fast, pure-vision image/sticker region detector for full-screen screenshots.
 * Works uniformly across standard Views, Compose, WebViews, and custom-Canvas
 * chat apps (e.g. Telegram / exteraless) without relying on app view trees.
 *
 * Typical runtime on a downsampled 240px grid is ~8–15 ms off the main thread.
 */
object ScreenRecImageDetector {

    private const val TARGET_GRID_WIDTH = 240
    private const val MAX_RESULTS = 8

    fun detect(
        bitmap: Bitmap,
        ocrTextRects: List<FRect>,
        safeTopPx: Int,
        safeBottomPx: Int,
        minSizePx: Float,
    ): List<RectF> {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return emptyList()
        }
        val origW = bitmap.width
        val origH = bitmap.height
        val scale = if (origW > TARGET_GRID_WIDTH) TARGET_GRID_WIDTH.toFloat() / origW else 1f
        val gw = max(1, (origW * scale).toInt())
        val gh = max(1, (origH * scale).toInt())
        val temp = if (scale < 0.999f) Bitmap.createScaledBitmap(bitmap, gw, gh, true) else bitmap
        val ownsTemp = temp !== bitmap
        val pixels = IntArray(gw * gh)
        temp.getPixels(pixels, 0, gw, 0, 0, gw, gh)
        if (ownsTemp && !temp.isRecycled) {
            temp.recycle()
        }

        val invX = origW.toFloat() / gw
        val invY = origH.toFloat() / gh
        val scaledTextRects = ocrTextRects.map {
            FRect(it.left / invX, it.top / invY, it.right / invX, it.bottom / invY)
        }
        val scaledSafeTop = (safeTopPx / invY).toInt().coerceIn(0, gh)
        val scaledSafeBottom = (safeBottomPx / invY).toInt().coerceIn(scaledSafeTop, gh)
        val scaledMinSize = max(8f, minSizePx / max(invX, invY))

        val boxes = detectOnRgbGrid(
            pixels = pixels,
            width = gw,
            height = gh,
            ocrTextRects = scaledTextRects,
            safeTop = scaledSafeTop,
            safeBottom = scaledSafeBottom,
            minSizeGrid = scaledMinSize,
        )
        return boxes.map { r ->
            RectF(
                (r.left * invX).coerceIn(0f, origW.toFloat()),
                (r.top * invY).coerceIn(0f, origH.toFloat()),
                (r.right * invX).coerceIn(0f, origW.toFloat()),
                (r.bottom * invY).coerceIn(0f, origH.toFloat()),
            )
        }
    }

    /**
     * Pure-JVM detection entry point operating on an ARGB pixel grid so unit tests
     * can verify sticker, photo/screenshot, and text-bubble separation directly.
     */
    internal fun detectOnRgbGrid(
        pixels: IntArray,
        width: Int,
        height: Int,
        ocrTextRects: List<FRect>,
        safeTop: Int,
        safeBottom: Int,
        minSizeGrid: Float,
    ): List<FRect> {
        if (width < 16 || height < 16 || pixels.size < width * height) {
            return emptyList()
        }
        val validTop = safeTop.coerceIn(0, height - 1)
        val validBottom = safeBottom.coerceIn(validTop + 1, height)

        // 1. Estimate dominant background color using a 4-bit-per-channel histogram (4096 bins).
        //    Sampling the full valid area weighted toward edges finds chat/page backgrounds reliably.
        val hist = IntArray(4096)
        val edgeMargin = max(2, width / 10)
        for (y in validTop until validBottom) {
            val rowOff = y * width
            for (x in 0 until width) {
                val p = pixels[rowOff + x]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val bin = ((r ushr 4) shl 8) or ((g ushr 4) shl 4) or (b ushr 4)
                val weight = if (x < edgeMargin || x >= width - edgeMargin) 3 else 1
                hist[bin] += weight
            }
        }
        var bgBin = 0
        var bgCount = -1
        for (i in hist.indices) {
            if (hist[i] > bgCount) {
                bgCount = hist[i]
                bgBin = i
            }
        }
        val bgR = ((bgBin ushr 8) and 0xF) * 16 + 8
        val bgG = ((bgBin ushr 4) and 0xF) * 16 + 8
        val bgB = (bgBin and 0xF) * 16 + 8

        // 2. Build a 4px block grid to suppress single-pixel noise and keep connected-components fast.
        val block = 4
        val bw = (width + block - 1) / block
        val bh = (height + block - 1) / block
        val textMask = BooleanArray(bw * bh)
        for (rect in ocrTextRects) {
            val padX = 2f
            val padY = 2f
            val x0 = ((rect.left - padX) / block).toInt().coerceIn(0, bw - 1)
            val x1 = ((rect.right + padX) / block).toInt().coerceIn(0, bw - 1)
            val y0 = ((rect.top - padY) / block).toInt().coerceIn(0, bh - 1)
            val y1 = ((rect.bottom + padY) / block).toInt().coerceIn(0, bh - 1)
            for (by in y0..y1) {
                val off = by * bw
                for (bx in x0..x1) {
                    textMask[off + bx] = true
                }
            }
        }

        val active = BooleanArray(bw * bh)
        for (by in 0 until bh) {
            val py0 = by * block
            val py1 = min(height, py0 + block)
            val cy = (py0 + py1) / 2
            if (cy < validTop || cy >= validBottom) continue
            for (bx in 0 until bw) {
                val idx = by * bw + bx
                if (textMask[idx]) continue
                val px0 = bx * block
                val px1 = min(width, px0 + block)

                var diffCount = 0
                var satCount = 0
                var edgeSum = 0
                var sampleCount = 0
                var prevLum = -1

                for (y in py0 until py1) {
                    val rowOff = y * width
                    for (x in px0 until px1) {
                        val p = pixels[rowOff + x]
                        val r = (p ushr 16) and 0xFF
                        val g = (p ushr 8) and 0xFF
                        val b = p and 0xFF
                        val dr = abs(r - bgR)
                        val dg = abs(g - bgG)
                        val db = abs(b - bgB)
                        val bgDist = max(dr, max(dg, db))
                        val chroma = max(r, max(g, b)) - min(r, min(g, b))
                        if (bgDist >= 26) {
                            diffCount++
                        }
                        if (chroma >= 30 && bgDist >= 18) {
                            satCount++
                        }
                        val lum = (r * 3 + g * 4 + b) ushr 3
                        if (prevLum >= 0) {
                            edgeSum += abs(lum - prevLum)
                        }
                        prevLum = lum
                        sampleCount++
                    }
                }
                if (sampleCount == 0) continue
                val avgEdge = edgeSum.toFloat() / sampleCount
                val isColorful = satCount >= sampleCount * 0.25f
                val isStrongDiff = diffCount >= sampleCount * 0.45f
                val isTextured = avgEdge >= 7.5f && diffCount >= sampleCount * 0.25f
                // Keep rich photos, screenshot cards, stickers, and distinct non-background visual blocks.
                if (isColorful || isStrongDiff || isTextured) {
                    active[idx] = true
                }
            }
        }

        // 3. Morphological closing (1x dilate + 1x erode) bridges small gaps inside stickers/screenshots
        //    without merging far-apart bubbles.
        val closed = erode(dilate(active, bw, bh), bw, bh)

        // 4. 4-connected component labeling.
        val visited = BooleanArray(bw * bh)
        val queue = ArrayDeque<Int>()
        val candidates = ArrayList<FRect>()
        val screenArea = (width * (validBottom - validTop)).toFloat().coerceAtLeast(1f)
        val minBlockArea = ((minSizeGrid / block) * (minSizeGrid / block)).coerceAtLeast(16f)

        for (by in 0 until bh) {
            for (bx in 0 until bw) {
                val start = by * bw + bx
                if (!closed[start] || visited[start]) continue
                visited[start] = true
                queue.add(start)
                var minBx = bx
                var maxBx = bx
                var minBy = by
                var maxBy = by
                var filled = 0
                while (queue.isNotEmpty()) {
                    val cur = queue.removeFirst()
                    val cx = cur % bw
                    val cy = cur / bw
                    filled++
                    if (cx < minBx) minBx = cx
                    if (cx > maxBx) maxBx = cx
                    if (cy < minBy) minBy = cy
                    if (cy > maxBy) maxBy = cy

                    if (cx > 0) {
                        val n = cur - 1
                        if (closed[n] && !visited[n]) {
                            visited[n] = true
                            queue.add(n)
                        }
                    }
                    if (cx + 1 < bw) {
                        val n = cur + 1
                        if (closed[n] && !visited[n]) {
                            visited[n] = true
                            queue.add(n)
                        }
                    }
                    if (cy > 0) {
                        val n = cur - bw
                        if (closed[n] && !visited[n]) {
                            visited[n] = true
                            queue.add(n)
                        }
                    }
                    if (cy + 1 < bh) {
                        val n = cur + bw
                        if (closed[n] && !visited[n]) {
                            visited[n] = true
                            queue.add(n)
                        }
                    }
                }

                val bboxBlocks = (maxBx - minBx + 1) * (maxBy - minBy + 1)
                if (bboxBlocks < minBlockArea) continue
                val fillRatio = filled.toFloat() / bboxBlocks.toFloat()
                if (fillRatio < 0.28f) continue

                val left = (minBx * block).toFloat()
                val top = max(validTop.toFloat(), (minBy * block).toFloat())
                val right = min(width.toFloat(), ((maxBx + 1) * block).toFloat())
                val bottom = min(validBottom.toFloat(), ((maxBy + 1) * block).toFloat())
                val rect = FRect(left, top, right, bottom)
                if (rect.width < minSizeGrid || rect.height < minSizeGrid) continue

                val aspect = rect.width / rect.height
                if (aspect < 0.20f || aspect > 4.5f) continue

                val area = rect.width * rect.height
                if (area > screenArea * 0.88f) continue

                // Reject pure-text cards where OCR text already dominates the candidate area.
                val textOverlap = estimateOverlapArea(rect, ocrTextRects)
                if (textOverlap > area * 0.38f) continue

                candidates.add(rect)
            }
        }

        // 5. Merge overlapping or tightly nested boxes and return the top quality regions.
        val merged = mergeBoxes(candidates)
        return merged
            .sortedByDescending { it.width * it.height }
            .take(MAX_RESULTS)
            .sortedBy { it.top }
    }

    private fun dilate(src: BooleanArray, bw: Int, bh: Int): BooleanArray {
        val out = BooleanArray(bw * bh)
        for (y in 0 until bh) {
            for (x in 0 until bw) {
                var on = false
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny !in 0 until bh) continue
                    val off = ny * bw
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx in 0 until bw && src[off + nx]) {
                            on = true
                            break
                        }
                    }
                    if (on) break
                }
                out[y * bw + x] = on
            }
        }
        return out
    }

    private fun erode(src: BooleanArray, bw: Int, bh: Int): BooleanArray {
        val out = BooleanArray(bw * bh)
        for (y in 0 until bh) {
            for (x in 0 until bw) {
                var allOn = true
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny !in 0 until bh) {
                        allOn = false
                        break
                    }
                    val off = ny * bw
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx !in 0 until bw || !src[off + nx]) {
                            allOn = false
                            break
                        }
                    }
                    if (!allOn) break
                }
                out[y * bw + x] = allOn
            }
        }
        return out
    }

    private fun estimateOverlapArea(target: FRect, others: List<FRect>): Float {
        var total = 0f
        for (o in others) {
            val l = max(target.left, o.left)
            val t = max(target.top, o.top)
            val r = min(target.right, o.right)
            val b = min(target.bottom, o.bottom)
            if (r > l && b > t) {
                total += (r - l) * (b - t)
            }
        }
        return total
    }

    private fun mergeBoxes(input: List<FRect>): List<FRect> {
        val list = input.toMutableList()
        var changed = true
        while (changed) {
            changed = false
            outer@ for (i in 0 until list.size) {
                for (j in i + 1 until list.size) {
                    val a = list[i]
                    val b = list[j]
                    val l = max(a.left, b.left)
                    val t = max(a.top, b.top)
                    val r = min(a.right, b.right)
                    val btm = min(a.bottom, b.bottom)
                    if (r > l && btm > t) {
                        val inter = (r - l) * (btm - t)
                        val minArea = min(a.width * a.height, b.width * b.height).coerceAtLeast(1f)
                        if (inter / minArea > 0.35f) {
                            list[i] = FRect(
                                min(a.left, b.left),
                                min(a.top, b.top),
                                max(a.right, b.right),
                                max(a.bottom, b.bottom),
                            )
                            list.removeAt(j)
                            changed = true
                            break@outer
                        }
                    }
                }
            }
        }
        return list
    }
}
