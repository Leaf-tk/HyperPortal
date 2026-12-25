// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.github.leaf.hyperportal.util.PortalLog
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bundled, offline Google ML Kit Text Recognition v2 client.
 *
 * Uses [JapaneseTextRecognizerOptions] whose recognizer protobuf is overridden in
 * `assets/mlkit-google-ocr-models/` to run `Latn + Jpan + Hani + Kore` in a single pass.
 *
 * Only valid inside the HyperPortal app process (SystemUI does not package the assets
 * or ML Kit initialization provider).
 */
object MlKitOcrClient {
    private const val TAG = "HyperPortal/MlKitOcr"
    private val MAIN = Handler(Looper.getMainLooper())

    @Volatile
    private var cachedRecognizer: TextRecognizer? = null

    private fun getRecognizer(): TextRecognizer {
        cachedRecognizer?.let { return it }
        return synchronized(this) {
            cachedRecognizer ?: TextRecognition.getClient(
                JapaneseTextRecognizerOptions.Builder().build(),
            ).also { cachedRecognizer = it }
        }
    }

    @JvmStatic
    fun recognize(
        context: Context,
        bitmap: Bitmap,
        callback: AicrOcrClient.Callback,
    ): OcrRequest = recognizeForScreenRec(
        context = context,
        fullBitmap = bitmap,
        maxEdge = Int.MAX_VALUE,
    ) { result, error ->
        callback.onComplete(result?.text, error)
    }

    @JvmStatic
    fun recognizeForScreenRec(
        @Suppress("UNUSED_PARAMETER") context: Context,
        fullBitmap: Bitmap,
        maxEdge: Int,
        callback: AicrOcrClient.ResultCallback,
    ): OcrRequest {
        val cancelled = AtomicBoolean(false)
        val delivered = AtomicBoolean(false)
        val request = object : OcrRequest {
            override fun cancel() {
                cancelled.set(true)
            }
        }

        fun deliver(result: AicrOcrResult?, error: Exception?) {
            if (!delivered.compareAndSet(false, true)) return
            val run = Runnable {
                if (cancelled.get()) {
                    callback.onComplete(null, CancellationException("ML Kit OCR 已取消"))
                } else {
                    callback.onComplete(if (error == null) result else null, error)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                run.run()
            } else {
                MAIN.post(run)
            }
        }

        if (fullBitmap.isRecycled) {
            deliver(null, IOException("截图无效或已释放"))
            return request
        }

        val startedAt = SystemClock.elapsedRealtime()
        val origW = fullBitmap.width
        val origH = fullBitmap.height
        val safeMaxEdge = maxOf(480, maxEdge)

        var input: Bitmap = fullBitmap
        var ownedInput: Bitmap? = null

        try {
            if (fullBitmap.config == Bitmap.Config.HARDWARE) {
                val swCopy = fullBitmap.copy(Bitmap.Config.ARGB_8888, false)
                    ?: throw IOException("无法读取硬件位图进行 OCR")
                input = swCopy
                ownedInput = swCopy
            }

            if (maxOf(input.width, input.height) > safeMaxEdge) {
                val scale = safeMaxEdge.toFloat() / maxOf(input.width, input.height)
                val dstW = maxOf(1, Math.round(input.width * scale))
                val dstH = maxOf(1, Math.round(input.height * scale))
                val scaled = Bitmap.createScaledBitmap(input, dstW, dstH, true)
                if (scaled !== input) {
                    ownedInput?.let { if (!it.isRecycled) it.recycle() }
                    input = scaled
                    ownedInput = scaled
                }
            }

            val scaleX = origW.toFloat() / input.width
            val scaleY = origH.toFloat() / input.height
            val inputW = input.width
            val inputH = input.height
            val bitmapToRecycle = ownedInput

            val image = InputImage.fromBitmap(input, 0)
            getRecognizer().process(image)
                .addOnSuccessListener { visionText ->
                    val elapsedMs = SystemClock.elapsedRealtime() - startedAt
                    if (cancelled.get()) {
                        deliver(null, CancellationException("ML Kit OCR 已取消"))
                        return@addOnSuccessListener
                    }
                    val rawBlocks = visionText.textBlocks.map { block ->
                        MlKitTextMapper.RawBlock(
                            lines = block.lines.map { line ->
                                MlKitTextMapper.RawLine(
                                    text = line.text,
                                    quad = toRawQuad(line.cornerPoints, line.boundingBox),
                                    elements = line.elements.map { el ->
                                        MlKitTextMapper.RawElement(
                                            text = el.text,
                                            quad = toRawQuad(el.cornerPoints, el.boundingBox),
                                            symbols = el.symbols.map { sym ->
                                                MlKitTextMapper.RawSymbol(
                                                    text = sym.text,
                                                    quad = toRawQuad(sym.cornerPoints, sym.boundingBox),
                                                    confidence = sym.confidence,
                                                )
                                            },
                                            confidence = el.confidence,
                                        )
                                    },
                                    confidence = line.confidence,
                                    recognizedLanguage = line.recognizedLanguage,
                                )
                            },
                        )
                    }
                    val langs = visionText.textBlocks
                        .flatMap { it.lines }
                        .map { it.recognizedLanguage }
                        .filter { it.isNotBlank() && it != "und" }
                        .distinct()
                        .joinToString(",")
                    val result = MlKitTextMapper.toAicrOcrResult(
                        fullText = visionText.text,
                        blocks = rawBlocks,
                        scaleX = scaleX,
                        scaleY = scaleY,
                        origW = origW,
                        origH = origH,
                    )
                    PortalLog.i(
                        TAG,
                        "elapsed_ms=$elapsedMs input=${inputW}x${inputH} orig=${origW}x${origH} " +
                            "blocks=${rawBlocks.size} lines=${result.lines.size} langs=[$langs]",
                    )
                    if (result.lines.isEmpty() || result.text.isNullOrBlank()) {
                        deliver(null, IOException("这张图片没有识别到文字"))
                    } else {
                        deliver(result, null)
                    }
                }
                .addOnFailureListener { e ->
                    PortalLog.w(TAG, "ML Kit OCR failed after ${SystemClock.elapsedRealtime() - startedAt}ms", e)
                    deliver(null, IOException("ML Kit OCR 识别失败：${e.message}", e))
                }
                .addOnCompleteListener {
                    if (bitmapToRecycle != null && !bitmapToRecycle.isRecycled) {
                        bitmapToRecycle.recycle()
                    }
                }
        } catch (t: Throwable) {
            if (ownedInput != null && !ownedInput.isRecycled) {
                ownedInput.recycle()
            }
            PortalLog.w(TAG, "ML Kit OCR setup failed", t)
            deliver(null, if (t is IOException) t else IOException("ML Kit OCR 初始化失败：${t.message}", t))
        }

        return request
    }

    private fun toRawQuad(cornerPoints: Array<Point>?, boundingBox: Rect?): MlKitTextMapper.RawQuad? {
        if (cornerPoints != null && cornerPoints.size == 4) {
            return MlKitTextMapper.RawQuad(
                x0 = cornerPoints[0].x.toFloat(),
                y0 = cornerPoints[0].y.toFloat(),
                x1 = cornerPoints[1].x.toFloat(),
                y1 = cornerPoints[1].y.toFloat(),
                x2 = cornerPoints[2].x.toFloat(),
                y2 = cornerPoints[2].y.toFloat(),
                x3 = cornerPoints[3].x.toFloat(),
                y3 = cornerPoints[3].y.toFloat(),
            )
        }
        if (boundingBox != null) {
            return MlKitTextMapper.RawQuad(
                x0 = boundingBox.left.toFloat(),
                y0 = boundingBox.top.toFloat(),
                x1 = boundingBox.right.toFloat(),
                y1 = boundingBox.top.toFloat(),
                x2 = boundingBox.right.toFloat(),
                y2 = boundingBox.bottom.toFloat(),
                x3 = boundingBox.left.toFloat(),
                y3 = boundingBox.bottom.toFloat(),
            )
        }
        return null
    }
}
