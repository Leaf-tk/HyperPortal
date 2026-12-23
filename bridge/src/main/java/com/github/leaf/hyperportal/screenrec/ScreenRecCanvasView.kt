// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.Magnifier
import com.github.leaf.hyperportal.util.QrCodeScanner
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen interactive recognition surface fusing:
 * - Breeno outer-region light blur via hardware [RenderNode] + [RenderEffect.createBlurEffect]
 *   + [Canvas.clipOutPath] (keeping text lines, QR codes, or crop box razor sharp).
 * - Scanning AGSL aurora shader (time wrapped modulo 60s per AGENTS.md Rule 5).
 * - Flyme Aicy swipe-to-select engine ([FlymeSelectionEngine]) with multi-block accumulation,
 *   reverse-swipe deselect, blank-space snapping, [Magnifier], and multi-touch zoom/pan.
 * - Free-form image crop mode with draggable corner handles.
 */
class ScreenRecCanvasView(context: Context) : View(context) {

    enum class Mode { TEXT, CROP }

    interface Listener {
        fun onSelectionChanged(selectedText: String, screenAnchor: RectF?, allSelected: Boolean)
        fun onQrTapped(hit: QrCodeScanner.QrHit, screenRect: RectF)
        fun onImageTapped(imageRect: RectF, screenRect: RectF)
        fun onCropChanged(imageRect: RectF?, screenRect: RectF?)
        fun onBlankTap()
    }

    var listener: Listener? = null

    private var screenshot: Bitmap? = null
    private var document: ScreenRecDocument = ScreenRecDocument.empty()
    private var qrHits: List<QrCodeScanner.QrHit> = emptyList()
    private var detectedImages: List<RectF> = emptyList()
    private var selectedImageIndex: Int = -1
    private val selectionEngine = FlymeSelectionEngine()
    private val isNightMode: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private var mode: Mode = Mode.TEXT
    private var isRecognizing: Boolean = true
    private var blurAlpha: Float = 0f
    private var blurAnimator: ValueAnimator? = null

    // Base matrix maps screenshot pixels -> view pixels at 1x zoom; viewMatrix adds pinch/pan.
    private val baseMatrix = Matrix()
    private val userMatrix = Matrix()
    private val totalMatrix = Matrix()
    private val inverseMatrix = Matrix()
    private var currentScale = 1f
    private val minScale = 1f
    private val maxScale = 4f

    // Hardware outer blur (Breeno SuperTextView style)
    private var blurNode: RenderNode? = null
    private val contentPath = Path()
    private var contentPathDirty = true
    private val outerDimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(48, 8, 12, 22)
        style = Paint.Style.FILL
    }

    // Flyme outward-expanding radial wave + peripheral breathing glow (Rule 5: time % 60000 / 1000.0f)
    private var launchWaveProgress = 0f
    private var launchWaveActive = false
    private var launchWaveAnimator: ValueAnimator? = null
    private val revealClipPath = Path()
    private var radialWaveShader: RuntimeShader? = null
    private val radialWavePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var rimGlowShader: RuntimeShader? = null
    private val rimGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Text / entity / QR / crop paints
    private val density = resources.displayMetrics.density
    private val dp: (Float) -> Float = { it * density }

    private val fallbackWavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 56, 189, 248)
        style = Paint.Style.STROKE
        strokeWidth = dp(6f)
    }

    private val lineHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (isNightMode) Color.argb(12, 255, 255, 255) else Color.TRANSPARENT
        style = Paint.Style.FILL
    }
    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (isNightMode) Color.argb(115, 56, 130, 246) else Color.argb(82, 41, 121, 255)
        style = Paint.Style.FILL
    }
    private val imageStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (isNightMode) Color.argb(68, 255, 255, 255) else Color.argb(54, 41, 121, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.0f)
    }
    private val imageSelectedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 41, 121, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(2.6f)
    }
    private val imageSelectedFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(28, 41, 121, 255)
        style = Paint.Style.FILL
    }
    private val entityUnderlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 88, 166, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        strokeCap = Paint.Cap.ROUND
    }
    private val qrFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(2.8f)
        strokeCap = Paint.Cap.ROUND
    }
    private val qrBadgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 28, 120, 255)
        style = Paint.Style.FILL
    }
    private val qrBadgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(11.5f)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val cropStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }
    private val cropCornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dp(4f)
        strokeCap = Paint.Cap.ROUND
    }
    private val tmpRect = RectF()
    private val tmpPts = FloatArray(2)

    // Crop state (in screenshot pixel coordinates)
    private var cropRect: RectF? = null
    private enum class CropDrag { NONE, NEW, MOVE, TL, TR, BL, BR }
    private var cropDragMode = CropDrag.NONE
    private var cropStartX = 0f
    private var cropStartY = 0f
    private var cropInitialRect = RectF()

    // Touch / gesture state
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downViewX = 0f
    private var downViewY = 0f
    private var downTime = 0L
    private var lastPanX = 0f
    private var lastPanY = 0f
    private var isPanning = false
    private var multiTouchActive = false
    private var magnifier: Magnifier? = null
    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                val next = (currentScale * factor).coerceIn(minScale, maxScale)
                val applied = next / currentScale
                currentScale = next
                userMatrix.postScale(applied, applied, detector.focusX, detector.focusY)
                clampPan()
                rebuildTotalMatrix()
                invalidate()
                return true
            }
        },
    )

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        initScanShader()
        try {
            magnifier = Magnifier.Builder(this)
                .setSize(dp(116f).toInt(), dp(54f).toInt())
                .setCornerRadius(dp(27f))
                .setElevation(dp(8f))
                .setInitialZoom(1.65f)
                .build()
        } catch (_: Throwable) {
            magnifier = null
        }
    }

    private fun initScanShader() {
        try {
            val radial = RuntimeShader(RADIAL_WAVE_AGSL)
            radialWaveShader = radial
            radialWavePaint.shader = radial
        } catch (_: Throwable) {
            radialWaveShader = null
        }
        try {
            val rim = RuntimeShader(RIM_GLOW_AGSL)
            rimGlowShader = rim
            rimGlowPaint.shader = rim
        } catch (_: Throwable) {
            rimGlowShader = null
        }
    }

    /** Plays Flyme-style outward-expanding radial wave synchronized with radial blur reveal. */
    fun startLaunchExpandAnimation() {
        launchWaveAnimator?.cancel()
        launchWaveActive = true
        launchWaveProgress = 0f
        launchWaveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 620L
            interpolator = PathInterpolator(0.16f, 0.84f, 0.24f, 1.0f)
            addUpdateListener {
                launchWaveProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        launchWaveActive = false
                        launchWaveProgress = 1f
                        invalidate()
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        launchWaveActive = false
                        launchWaveProgress = 1f
                    }
                },
            )
            start()
        }
    }

    fun setScreenshot(bitmap: Bitmap) {
        screenshot = bitmap
        updateBaseMatrix()
        rebuildBlurNode()
        contentPathDirty = true
        invalidate()
    }

    fun setRecognizing(active: Boolean) {
        isRecognizing = active
        if (active) {
            animateBlurAlpha(0f)
        } else {
            animateBlurAlpha(1f)
        }
        invalidate()
    }

    fun setDocument(doc: ScreenRecDocument) {
        document = doc
        selectionEngine.setLines(doc.lines)
        contentPathDirty = true
        invalidate()
    }

    fun setQrHits(hits: List<QrCodeScanner.QrHit>) {
        qrHits = hits
        contentPathDirty = true
        invalidate()
    }

    fun setDetectedImages(images: List<RectF>) {
        detectedImages = images
        selectedImageIndex = -1
        contentPathDirty = true
        invalidate()
    }

    fun clearSelectedImage() {
        if (selectedImageIndex != -1) {
            selectedImageIndex = -1
            contentPathDirty = true
            invalidate()
        }
    }

    fun setMode(newMode: Mode) {
        if (mode == newMode) return
        mode = newMode
        if (mode == Mode.TEXT) {
            cropRect = null
            listener?.onCropChanged(null, null)
        } else {
            // Default to a centered helpful crop box when switching to Crop mode.
            val bmp = screenshot
            if (bmp != null && cropRect == null) {
                val w = bmp.width.toFloat()
                val h = bmp.height.toFloat()
                cropRect = RectF(w * 0.14f, h * 0.24f, w * 0.86f, h * 0.72f)
                notifyCropChanged()
            }
        }
        contentPathDirty = true
        invalidate()
    }

    fun getMode(): Mode = mode

    fun getSelectedText(): String = selectionEngine.getSelectedText()

    fun getAllRecognizedText(): String {
        val lines = document.lines
        if (lines.isEmpty()) return ""
        val sb = StringBuilder()
        for (i in lines.indices) {
            val line = lines[i]
            val t = line.text.trim()
            if (t.isEmpty()) continue
            if (sb.isNotEmpty()) {
                val prev = lines[i - 1]
                if (prev.paragraphIndex != line.paragraphIndex || prev.isParagraphEnd) {
                    sb.append('\n')
                } else {
                    val lastCh = sb[sb.length - 1]
                    val nextCh = t[0]
                    if (lastCh.code < 128 && nextCh.code < 128 && lastCh != ' ') {
                        sb.append(' ')
                    }
                }
            }
            sb.append(t)
        }
        return sb.toString()
    }

    fun hasSelection(): Boolean = selectionEngine.hasSelection()

    fun isAllSelected(): Boolean = selectionEngine.isAllSelected()

    fun selectAll() {
        selectionEngine.selectAll()
        notifySelectionChanged()
        invalidate()
    }

    fun clearSelection() {
        selectionEngine.clearSelection()
        notifySelectionChanged()
        invalidate()
    }

    fun getCropImageRect(): RectF? = cropRect?.let { RectF(it) }

    fun getMatchingEntityForSelection(): ScreenRecEntityMatch? {
        val selected = selectionEngine.getSelectedText().trim()
        if (selected.isEmpty()) return null
        // Check exact/substring entity match inside selection first.
        for (e in document.entities) {
            if (e.matchResult != null && (selected.contains(e.text) || e.text.contains(selected))) {
                return ScreenRecEntityMatch(e.matchResult)
            }
        }
        return null
    }

    class ScreenRecEntityMatch(val result: com.github.leaf.hyperportal.smart.SmartActionMatcher.MatchResult)

    fun release() {
        launchWaveAnimator?.cancel()
        launchWaveAnimator = null
        blurAnimator?.cancel()
        blurAnimator = null
        try {
            magnifier?.dismiss()
        } catch (_: Throwable) {
        }
        magnifier = null
        try {
            blurNode?.discardDisplayList()
        } catch (_: Throwable) {
        }
        blurNode = null
        screenshot = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateBaseMatrix()
        rebuildBlurNode()
        contentPathDirty = true
    }

    private fun updateBaseMatrix() {
        val bmp = screenshot ?: return
        if (width <= 0 || height <= 0) return
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val sx = width.toFloat() / bw
        val sy = height.toFloat() / bh
        // Full-screen screenshot matches screen aspect 1:1; fit centered if orientation differs.
        val scale = min(sx, sy)
        val dx = (width - bw * scale) * 0.5f
        val dy = (height - bh * scale) * 0.5f
        baseMatrix.reset()
        baseMatrix.postScale(scale, scale)
        baseMatrix.postTranslate(dx, dy)
        rebuildTotalMatrix()
    }

    private fun rebuildTotalMatrix() {
        totalMatrix.set(baseMatrix)
        totalMatrix.postConcat(userMatrix)
        totalMatrix.invert(inverseMatrix)
    }

    private fun clampPan() {
        val bmp = screenshot ?: return
        if (currentScale <= 1.001f) {
            userMatrix.reset()
            currentScale = 1f
            return
        }
        val mapped = RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
        baseMatrix.mapRect(mapped)
        userMatrix.mapRect(mapped)
        var fixX = 0f
        var fixY = 0f
        if (mapped.left > 0f) fixX = -mapped.left
        else if (mapped.right < width) fixX = width - mapped.right
        if (mapped.top > 0f) fixY = -mapped.top
        else if (mapped.bottom < height) fixY = height - mapped.bottom
        if (fixX != 0f || fixY != 0f) {
            userMatrix.postTranslate(fixX, fixY)
        }
    }

    private fun rebuildBlurNode() {
        val bmp = screenshot ?: return
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return
        try {
            val node = RenderNode("ScreenRecOuterBlur")
            node.setPosition(0, 0, bmp.width, bmp.height)
            node.setRenderEffect(
                RenderEffect.createBlurEffect(dp(11f), dp(11f), Shader.TileMode.CLAMP),
            )
            val recCanvas = node.beginRecording(bmp.width, bmp.height)
            recCanvas.drawBitmap(bmp, 0f, 0f, null)
            node.endRecording()
            blurNode?.discardDisplayList()
            blurNode = node
        } catch (_: Throwable) {
            blurNode = null
        }
    }

    private fun animateBlurAlpha(target: Float) {
        blurAnimator?.cancel()
        blurAnimator = ValueAnimator.ofFloat(blurAlpha, target).apply {
            duration = 260L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                blurAlpha = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun rebuildContentPathIfNeeded() {
        if (!contentPathDirty) return
        contentPathDirty = false
        contentPath.reset()
        if (mode == Mode.CROP) {
            val rect = cropRect
            if (rect != null && rect.width() > 4f && rect.height() > 4f) {
                val r = dp(12f)
                contentPath.addRoundRect(rect, r, r, Path.Direction.CW)
            }
            return
        }
        val pad = dp(5f)
        val r = dp(6f)
        for (line in document.lines) {
            tmpRect.set(
                line.bounds.left - pad,
                line.bounds.top - pad * 0.6f,
                line.bounds.right + pad,
                line.bounds.bottom + pad * 0.6f,
            )
            contentPath.addRoundRect(tmpRect, r, r, Path.Direction.CW)
        }
        val qrPad = dp(8f)
        val qrR = dp(10f)
        for (hit in qrHits) {
            tmpRect.set(
                hit.bounds.left - qrPad,
                hit.bounds.top - qrPad,
                hit.bounds.right + qrPad,
                hit.bounds.bottom + qrPad,
            )
            contentPath.addRoundRect(tmpRect, qrR, qrR, Path.Direction.CW)
        }
        val imgPad = dp(4f)
        val imgR = dp(10f)
        detectedImages.forEachIndexed { idx, img ->
            // Text-heavy screenshots stay blurred outside their text lines until explicitly tapped.
            if (idx == selectedImageIndex || !isTextHeavyImage(img)) {
                tmpRect.set(
                    img.left - imgPad,
                    img.top - imgPad,
                    img.right + imgPad,
                    img.bottom + imgPad,
                )
                contentPath.addRoundRect(tmpRect, imgR, imgR, Path.Direction.CW)
            }
        }
    }

    private fun isTextHeavyImage(img: RectF): Boolean {
        val imgArea = (img.width() * img.height()).coerceAtLeast(1f)
        var lineCount = 0
        var textArea = 0f
        for (line in document.lines) {
            if (img.contains(line.bounds.centerX, line.bounds.centerY)) {
                lineCount++
                textArea += line.bounds.width * line.bounds.height
            }
        }
        return lineCount >= 4 && (textArea / imgArea) >= 0.16f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = screenshot ?: return
        if (bmp.isRecycled) return

        // 1. Frozen screenshot
        canvas.save()
        canvas.concat(totalMatrix)
        canvas.drawBitmap(bmp, 0f, 0f, null)

        // 2. Breeno-style outer light blur outside recognized text/QR or crop box
        val shouldShowBlur = (mode == Mode.CROP && cropRect != null) || (blurAlpha > 0.01f && !contentPath.isEmpty)
        rebuildContentPathIfNeeded()
        if (shouldShowBlur && !contentPath.isEmpty) {
            canvas.save()
            // Synchronize outer blur reveal radially behind the Flyme expanding wavefront.
            if (mode == Mode.TEXT && launchWaveActive && launchWaveProgress < 0.999f) {
                val rNorm = 0.05f + 1.43f * launchWaveProgress
                val cx = bmp.width * 0.5f
                val cy = bmp.height * 0.5f
                val rx = bmp.width * 0.55f * rNorm
                val ry = bmp.height * 0.52f * rNorm
                revealClipPath.reset()
                revealClipPath.addOval(cx - rx, cy - ry, cx + rx, cy + ry, Path.Direction.CW)
                canvas.clipPath(revealClipPath)
            }
            canvas.clipOutPath(contentPath)
            val node = blurNode
            val alpha = if (mode == Mode.CROP) 1f else blurAlpha
            if (node != null && canvas.isHardwareAccelerated) {
                node.alpha = alpha
                canvas.drawRenderNode(node)
            }
            outerDimPaint.alpha = if (mode == Mode.CROP) {
                if (isNightMode) 96 else 72
            } else {
                ((if (isNightMode) 48 else 26) * alpha).toInt()
            }
            canvas.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), outerDimPaint)
            canvas.restore()
        } else if (mode == Mode.CROP) {
            outerDimPaint.alpha = if (isNightMode) 92 else 68
            canvas.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), outerDimPaint)
        }

        // 3. Detected images, merged text highlights & entities (TEXT mode)
        if (mode == Mode.TEXT) {
            val imgCorner = dp(10f)
            detectedImages.forEachIndexed { idx, img ->
                if (idx == selectedImageIndex) {
                    canvas.drawRoundRect(img, imgCorner, imgCorner, imageSelectedFillPaint)
                    canvas.drawRoundRect(img, imgCorner, imgCorner, imageSelectedStrokePaint)
                } else if (!isTextHeavyImage(img)) {
                    canvas.drawRoundRect(img, imgCorner, imgCorner, imageStrokePaint)
                }
            }
            val selRadius = dp(5f)
            val lineRadius = dp(5f)
            val drawLineHint = isNightMode
            for (line in document.lines) {
                if (drawLineHint) {
                    tmpRect.set(line.bounds.left, line.bounds.top, line.bounds.right, line.bounds.bottom)
                    canvas.drawRoundRect(tmpRect, lineRadius, lineRadius, lineHintPaint)
                }
                // Merge contiguous selected characters into a single smooth rounded rectangle.
                val chars = line.chars
                var i = 0
                while (i < chars.size) {
                    if (!chars[i].selected) {
                        i++
                        continue
                    }
                    val start = i
                    var minTop = min(line.bounds.top, chars[i].bounds.top)
                    var maxBottom = max(line.bounds.bottom, chars[i].bounds.bottom)
                    while (i + 1 < chars.size && chars[i + 1].selected) {
                        i++
                        if (chars[i].bounds.top < minTop) minTop = chars[i].bounds.top
                        if (chars[i].bounds.bottom > maxBottom) maxBottom = chars[i].bounds.bottom
                    }
                    val end = i
                    tmpRect.set(chars[start].bounds.left, minTop, chars[end].bounds.right, maxBottom)
                    canvas.drawRoundRect(tmpRect, selRadius, selRadius, selectedPaint)
                    i++
                }
            }
            for (entity in document.entities) {
                if (entity.matchResult == null) continue
                val y = entity.bounds.bottom + dp(1.5f)
                canvas.drawLine(entity.bounds.left, y, entity.bounds.right, y, entityUnderlinePaint)
            }
            // 4. QR overlays
            for (hit in qrHits) {
                drawQrCornerFrame(canvas, hit.bounds)
            }
        } else {
            // 5. Crop frame
            cropRect?.let { drawCropFrame(canvas, it) }
        }
        canvas.restore()

        // Screen-space QR pill badges (fixed readable size regardless of zoom)
        if (mode == Mode.TEXT) {
            for (hit in qrHits) {
                val screenRect = mapToScreen(hit.bounds)
                val cx = screenRect.centerX()
                val cy = screenRect.centerY()
                val bw = dp(58f)
                val bh = dp(26f)
                tmpRect.set(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f)
                canvas.drawRoundRect(tmpRect, bh * 0.5f, bh * 0.5f, qrBadgeBgPaint)
                val textY = cy - (qrBadgeTextPaint.descent() + qrBadgeTextPaint.ascent()) * 0.5f
                canvas.drawText("二维码", cx, textY, qrBadgeTextPaint)
            }
        }

        // Flyme outward-expanding radial wave (launch) & subtle rim glow (while OCR pending)
        // Rule 5: time uniform always wraps modulo 60s.
        if (width > 0 && height > 0) {
            val uTime = (SystemClock.uptimeMillis() % 60_000L) / 1000.0f
            val nightFlag = if (isNightMode) 1f else 0f
            if (launchWaveActive) {
                val shader = radialWaveShader
                if (shader != null) {
                    shader.setFloatUniform("iResolution", width.toFloat(), height.toFloat())
                    shader.setFloatUniform("iProgress", launchWaveProgress)
                    shader.setFloatUniform("iTime", uTime)
                    shader.setFloatUniform("iNight", nightFlag)
                    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), radialWavePaint)
                } else {
                    val rNorm = 0.05f + 1.43f * launchWaveProgress
                    val cx = width * 0.5f
                    val cy = height * 0.5f
                    val rx = width * 0.55f * rNorm
                    val ry = height * 0.52f * rNorm
                    val fade = (1f - launchWaveProgress).coerceIn(0f, 1f)
                    fallbackWavePaint.alpha = (180 * fade).toInt()
                    canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, fallbackWavePaint)
                }
            } else if (isRecognizing) {
                val rim = rimGlowShader
                if (rim != null) {
                    rim.setFloatUniform("iResolution", width.toFloat(), height.toFloat())
                    rim.setFloatUniform("iTime", uTime)
                    rim.setFloatUniform("iNight", nightFlag)
                    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), rimGlowPaint)
                    postInvalidateOnAnimation()
                }
            }
        }
    }

    private fun drawQrCornerFrame(canvas: Canvas, r: RectF) {
        val len = min(r.width(), r.height()).coerceAtMost(dp(26f)).coerceAtLeast(dp(14f))
        // TL
        canvas.drawLine(r.left, r.top + len, r.left, r.top, qrFramePaint)
        canvas.drawLine(r.left, r.top, r.left + len, r.top, qrFramePaint)
        // TR
        canvas.drawLine(r.right - len, r.top, r.right, r.top, qrFramePaint)
        canvas.drawLine(r.right, r.top, r.right, r.top + len, qrFramePaint)
        // BL
        canvas.drawLine(r.left, r.bottom - len, r.left, r.bottom, qrFramePaint)
        canvas.drawLine(r.left, r.bottom, r.left + len, r.bottom, qrFramePaint)
        // BR
        canvas.drawLine(r.right - len, r.bottom, r.right, r.bottom, qrFramePaint)
        canvas.drawLine(r.right, r.bottom, r.right, r.bottom - len, qrFramePaint)
    }

    private fun drawCropFrame(canvas: Canvas, r: RectF) {
        val radius = dp(12f)
        canvas.drawRoundRect(r, radius, radius, cropStrokePaint)
        val len = dp(20f).coerceAtMost(min(r.width(), r.height()) * 0.4f)
        // TL
        canvas.drawLine(r.left, r.top + len, r.left, r.top, cropCornerPaint)
        canvas.drawLine(r.left, r.top, r.left + len, r.top, cropCornerPaint)
        // TR
        canvas.drawLine(r.right - len, r.top, r.right, r.top, cropCornerPaint)
        canvas.drawLine(r.right, r.top, r.right, r.top + len, cropCornerPaint)
        // BL
        canvas.drawLine(r.left, r.bottom - len, r.left, r.bottom, cropCornerPaint)
        canvas.drawLine(r.left, r.bottom, r.left + len, r.bottom, cropCornerPaint)
        // BR
        canvas.drawLine(r.right - len, r.bottom, r.right, r.bottom, cropCornerPaint)
        canvas.drawLine(r.right, r.bottom, r.right, r.bottom - len, cropCornerPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)

        if (event.pointerCount >= 2) {
            if (!multiTouchActive) {
                multiTouchActive = true
                if (selectionEngine.isCapturing) {
                    selectionEngine.cancelGesture(restoreSnapshot = true)
                    hideMagnifier()
                    invalidate()
                }
                lastPanX = focusX(event)
                lastPanY = focusY(event)
            } else if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                val fx = focusX(event)
                val fy = focusY(event)
                userMatrix.postTranslate(fx - lastPanX, fy - lastPanY)
                lastPanX = fx
                lastPanY = fy
                clampPan()
                rebuildTotalMatrix()
                invalidate()
            }
            return true
        }

        if (multiTouchActive) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                multiTouchActive = false
            }
            return true
        }

        return if (mode == Mode.TEXT) handleTextTouch(event) else handleCropTouch(event)
    }

    private fun handleTextTouch(event: MotionEvent): Boolean {
        val imgPt = mapToImage(event.x, event.y)
        val ix = imgPt[0]
        val iy = imgPt[1]
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downViewX = event.x
                downViewY = event.y
                lastPanX = event.x
                lastPanY = event.y
                downTime = event.eventTime
                isPanning = false

                // Direct swipe-to-select (no long press)
                if (selectionEngine.onDown(ix, iy)) {
                    if (selectedImageIndex != -1) {
                        selectedImageIndex = -1
                        contentPathDirty = true
                    }
                    showMagnifier(event.x, event.y)
                    invalidate()
                    return true
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (selectionEngine.isCapturing) {
                    if (selectionEngine.onMove(ix, iy)) {
                        notifySelectionChanged()
                        invalidate()
                    }
                    showMagnifier(event.x, event.y)
                    return true
                }
                if (currentScale > 1.01f) {
                    val dist = hypot(event.x - downViewX, event.y - downViewY)
                    if (isPanning || dist > touchSlop) {
                        isPanning = true
                        userMatrix.postTranslate(event.x - lastPanX, event.y - lastPanY)
                        lastPanX = event.x
                        lastPanY = event.y
                        clampPan()
                        rebuildTotalMatrix()
                        invalidate()
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (selectionEngine.isCapturing) {
                    selectionEngine.onUp()
                    hideMagnifier()
                    notifySelectionChanged()
                    invalidate()
                    return true
                }
                hideMagnifier()
                val duration = event.eventTime - downTime
                val moved = hypot(event.x - downViewX, event.y - downViewY)
                if (event.actionMasked == MotionEvent.ACTION_UP && duration < 220L && moved < touchSlop * 1.4f) {
                    // Check QR badge tap first
                    val hit = qrHits.firstOrNull { it.bounds.contains(ix, iy) }
                    if (hit != null) {
                        if (selectedImageIndex != -1) {
                            selectedImageIndex = -1
                            contentPathDirty = true
                        }
                        listener?.onQrTapped(hit, mapToScreen(hit.bounds))
                        invalidate()
                        return true
                    }
                    // Check detected image tap next (pops image menu without switching to Crop mode)
                    val imgIdx = detectedImages.indexOfFirst { it.contains(ix, iy) }
                    if (imgIdx >= 0) {
                        if (selectionEngine.hasSelection()) {
                            selectionEngine.clearSelection()
                            listener?.onSelectionChanged("", null, false)
                        }
                        if (selectedImageIndex != imgIdx) {
                            selectedImageIndex = imgIdx
                            contentPathDirty = true
                        }
                        val imgRect = detectedImages[imgIdx]
                        listener?.onImageTapped(RectF(imgRect), mapToScreen(imgRect))
                        invalidate()
                        return true
                    }
                    // Short tap on blank clears selection (Flyme rule)
                    if (selectedImageIndex >= 0) {
                        selectedImageIndex = -1
                        contentPathDirty = true
                        invalidate()
                        listener?.onBlankTap()
                    } else if (selectionEngine.hasSelection()) {
                        clearSelection()
                    } else {
                        listener?.onBlankTap()
                    }
                }
                return true
            }
        }
        return false
    }

    private fun handleCropTouch(event: MotionEvent): Boolean {
        val bmp = screenshot ?: return false
        val imgPt = mapToImage(event.x, event.y)
        val ix = imgPt[0].coerceIn(0f, bmp.width.toFloat())
        val iy = imgPt[1].coerceIn(0f, bmp.height.toFloat())
        val handleRadius = dp(28f) / max(0.25f, totalMatrixScale())

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cropStartX = ix
                cropStartY = iy
                val r = cropRect
                cropDragMode = if (r != null) {
                    cropInitialRect.set(r)
                    when {
                        hypot(ix - r.left, iy - r.top) <= handleRadius -> CropDrag.TL
                        hypot(ix - r.right, iy - r.top) <= handleRadius -> CropDrag.TR
                        hypot(ix - r.left, iy - r.bottom) <= handleRadius -> CropDrag.BL
                        hypot(ix - r.right, iy - r.bottom) <= handleRadius -> CropDrag.BR
                        r.contains(ix, iy) -> CropDrag.MOVE
                        else -> CropDrag.NEW
                    }
                } else {
                    CropDrag.NEW
                }
                if (cropDragMode == CropDrag.NEW) {
                    cropRect = RectF(ix, iy, ix, iy)
                    contentPathDirty = true
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val r = cropRect ?: RectF().also { cropRect = it }
                val dx = ix - cropStartX
                val dy = iy - cropStartY
                val maxW = bmp.width.toFloat()
                val maxH = bmp.height.toFloat()
                when (cropDragMode) {
                    CropDrag.NEW -> r.set(
                        min(cropStartX, ix),
                        min(cropStartY, iy),
                        max(cropStartX, ix),
                        max(cropStartY, iy),
                    )
                    CropDrag.MOVE -> {
                        val w = cropInitialRect.width()
                        val h = cropInitialRect.height()
                        val nl = (cropInitialRect.left + dx).coerceIn(0f, max(0f, maxW - w))
                        val nt = (cropInitialRect.top + dy).coerceIn(0f, max(0f, maxH - h))
                        r.set(nl, nt, nl + w, nt + h)
                    }
                    CropDrag.TL -> r.set(
                        min(ix, cropInitialRect.right - 24f),
                        min(iy, cropInitialRect.bottom - 24f),
                        cropInitialRect.right,
                        cropInitialRect.bottom,
                    )
                    CropDrag.TR -> r.set(
                        cropInitialRect.left,
                        min(iy, cropInitialRect.bottom - 24f),
                        max(ix, cropInitialRect.left + 24f),
                        cropInitialRect.bottom,
                    )
                    CropDrag.BL -> r.set(
                        min(ix, cropInitialRect.right - 24f),
                        cropInitialRect.top,
                        cropInitialRect.right,
                        max(iy, cropInitialRect.top + 24f),
                    )
                    CropDrag.BR -> r.set(
                        cropInitialRect.left,
                        cropInitialRect.top,
                        max(ix, cropInitialRect.left + 24f),
                        max(iy, cropInitialRect.top + 24f),
                    )
                    CropDrag.NONE -> return false
                }
                contentPathDirty = true
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cropDragMode = CropDrag.NONE
                val r = cropRect
                if (r != null && (r.width() < 24f || r.height() < 24f)) {
                    cropRect = null
                }
                contentPathDirty = true
                notifyCropChanged()
                invalidate()
                return true
            }
        }
        return false
    }

    private fun showMagnifier(viewX: Float, viewY: Float) {
        try {
            magnifier?.show(viewX, viewY, viewX, (viewY - dp(68f)).coerceAtLeast(dp(24f)))
        } catch (_: Throwable) {
        }
    }

    private fun hideMagnifier() {
        try {
            magnifier?.dismiss()
        } catch (_: Throwable) {
        }
    }

    private fun notifySelectionChanged() {
        val text = selectionEngine.getSelectedText()
        val bounds = selectionEngine.getSelectionBounds()?.let {
            mapToScreen(RectF(it.left, it.top, it.right, it.bottom))
        }
        listener?.onSelectionChanged(text, bounds, selectionEngine.isAllSelected())
    }

    private fun notifyCropChanged() {
        val r = cropRect
        if (r == null) {
            listener?.onCropChanged(null, null)
        } else {
            listener?.onCropChanged(RectF(r), mapToScreen(r))
        }
    }

    private fun mapToImage(vx: Float, vy: Float): FloatArray {
        tmpPts[0] = vx
        tmpPts[1] = vy
        inverseMatrix.mapPoints(tmpPts)
        return tmpPts
    }

    private fun mapToScreen(imageRect: RectF): RectF {
        val out = RectF(imageRect)
        totalMatrix.mapRect(out)
        return out
    }

    private fun totalMatrixScale(): Float {
        val vals = FloatArray(9)
        totalMatrix.getValues(vals)
        return abs(vals[Matrix.MSCALE_X]).coerceAtLeast(0.1f)
    }

    private fun focusX(e: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until e.pointerCount) sum += e.getX(i)
        return sum / e.pointerCount
    }

    private fun focusY(e: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until e.pointerCount) sum += e.getY(i)
        return sum / e.pointerCount
    }

    companion object {
        // Time uniform is always wrapped modulo 60s before reaching AGSL (Rule 5).
        private const val RADIAL_WAVE_AGSL = """
            uniform float2 iResolution;
            uniform float iProgress;
            uniform float iTime;
            uniform float iNight;

            half4 main(float2 fragCoord) {
                float2 center = iResolution * 0.5;
                float2 normScale = max(float2(iResolution.x * 0.55, iResolution.y * 0.52), float2(1.0));
                float2 p = (fragCoord - center) / normScale;
                float d = length(p);
                float R = mix(0.05, 1.48, iProgress);

                float ring = exp(-pow((d - R) / 0.075, 2.0));
                float trail = exp(-max(0.0, R - d) / 0.26) * smoothstep(R + 0.03, R - 0.03, d);

                float ang = fract(atan(p.y, p.x) / 6.2831853 + iTime * 0.22 + iProgress * 0.35);
                float s1 = 0.5 + 0.5 * sin(ang * 6.2831853);
                float s2 = 0.5 + 0.5 * cos(ang * 6.2831853);
                float3 cyan = float3(0.22, 0.78, 1.00);
                float3 blue = float3(0.24, 0.52, 1.00);
                float3 violet = float3(0.56, 0.44, 1.00);
                float3 col = mix(cyan, blue, s1);
                col = mix(col, violet, s2 * 0.45);
                col = mix(col, float3(0.95, 0.99, 1.0), ring * ring * 0.55);

                float env = smoothstep(0.0, 0.08, iProgress) * (1.0 - smoothstep(0.72, 1.0, iProgress));
                float maxAlpha = (iNight > 0.5) ? 0.58 : 0.46;
                float alpha = clamp((ring * 0.52 + trail * 0.24) * env, 0.0, maxAlpha);
                return half4(col * alpha, alpha);
            }
        """

        private const val RIM_GLOW_AGSL = """
            uniform float2 iResolution;
            uniform float iTime;
            uniform float iNight;

            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / max(iResolution, float2(1.0));
                float2 p = uv - float2(0.5);
                float ang = fract(atan(p.y, p.x) / 6.2831853 + iTime * 0.25);
                float wave = 0.5 + 0.5 * sin(ang * 6.2831853);
                float breathe = 0.78 + 0.22 * sin(iTime * 3.14159);
                float edge = smoothstep(0.0, 0.045, uv.x) * smoothstep(1.0, 0.955, uv.x)
                           * smoothstep(0.0, 0.032, uv.y) * smoothstep(1.0, 0.968, uv.y);
                float rim = (1.0 - edge) * breathe;
                float3 cyan = float3(0.22, 0.78, 1.00);
                float3 blue = float3(0.24, 0.52, 1.00);
                float3 violet = float3(0.56, 0.44, 1.00);
                float3 col = mix(mix(cyan, blue, wave), violet, (1.0 - wave) * 0.38);
                float maxAlpha = (iNight > 0.5) ? 0.30 : 0.24;
                float alpha = clamp(rim * maxAlpha, 0.0, maxAlpha);
                return half4(col * alpha, alpha);
            }
        """
    }
}
