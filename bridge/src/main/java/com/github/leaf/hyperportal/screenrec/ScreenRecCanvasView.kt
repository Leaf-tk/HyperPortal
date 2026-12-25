// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.BlurMaskFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.SystemClock
import android.view.MotionEvent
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
        fun onSelectionStarted()
        fun onSelectionChanged(selectedText: String, screenAnchor: RectF?, allSelected: Boolean)
        fun onQrTapped(hit: QrCodeScanner.QrHit, screenRect: RectF)
        fun onImageTapped(imageIndex: Int, imageRect: RectF, screenRect: RectF)
        fun onCropChanged(imageRect: RectF?, screenRect: RectF?, matchedImageIndex: Int = -1)
        fun onBlankTap()
    }

    var listener: Listener? = null

    private var screenshot: Bitmap? = null
    private var document: ScreenRecDocument = ScreenRecDocument.empty()
    private var qrHits: List<QrCodeScanner.QrHit> = emptyList()
    private var detectedImages: List<RectF> = emptyList()
    private var imageBadges: Map<Int, Pair<String, Boolean>> = emptyMap()
    private var selectedImageIndex: Int = -1
    private val selectionEngine = FlymeSelectionEngine()
    private val isNightMode: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private var mode: Mode = Mode.TEXT
    private var isRecognizing: Boolean = true
    private var blurAlpha: Float = 0f
    private var blurAnimator: ValueAnimator? = null

    // Base matrix maps screenshot pixels -> view pixels; userMatrix applies vertical lift-up avoidance.
    private val baseMatrix = Matrix()
    private val userMatrix = Matrix()
    private val totalMatrix = Matrix()
    private val inverseMatrix = Matrix()
    private var liftOffsetY = 0f
    private var maxLiftOffsetY = 0f
    private var liftAnimator: ValueAnimator? = null
    private var isLiftingCanvas = false
    private var liftStartOffset = 0f
    private val cardClipPath = Path()
    private var blurredWallpaper: Bitmap? = null
    private var statusBarHeightPx: Int = 0
    private val statusSrcRect = Rect()
    private val statusDstRect = Rect()
    private val wallpaperDstRect = Rect()
    private val wallpaperPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val wallpaperScrimPaint = Paint().apply {
        color = Color.argb(40, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val rotatedHelperPath = Path()
    private val rotatedHelperMatrix = Matrix()

    // Hardware outer blur (Breeno SuperTextView style) vs dim-only (Flyme Aicy #73000000)
    private var outerBlurEnabled: Boolean = true
    private var blurNode: RenderNode? = null
    private val contentPath = Path()
    private var contentPathDirty = true
    private val outerDimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(48, 8, 12, 22)
        style = Paint.Style.FILL
    }
    private val flymeDimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0x73, 0, 0, 0)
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
        color = Color.argb(235, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
    }
    private val imageEdgeShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (isNightMode) Color.argb(90, 0, 0, 0) else Color.argb(38, 0, 0, 0)
        style = Paint.Style.STROKE
        strokeWidth = dp(2.2f)
    }
    private val imageSelectedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(248, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(2.2f)
    }
    private val imageSelectedFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(18, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val entityUnderlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 64, 158, 255)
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
    private val imageBadgeAnimBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 37, 99, 235)
        style = Paint.Style.FILL
    }
    private val imageBadgeStaticBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(145, 20, 24, 34)
        style = Paint.Style.FILL
    }
    private val imageBadgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(10.5f)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val cropStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }
    private val cropGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 120, 175, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(7f)
        maskFilter = BlurMaskFilter(dp(4f), BlurMaskFilter.Blur.NORMAL)
    }
    private val cropHandleDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 32, 36, 46)
        style = Paint.Style.FILL
    }
    private val cropHandleBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
    }
    private val lassoHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 125, 211, 252)
        style = Paint.Style.STROKE
        strokeWidth = dp(12f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        maskFilter = BlurMaskFilter(dp(7f), BlurMaskFilter.Blur.NORMAL)
    }
    private val lassoCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(242, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(4.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val tmpRect = RectF()
    private val tmpPts = FloatArray(2)

    // Circle-to-select (freehand lasso + auto-snap box) state in screenshot coordinates
    private var cropRect: RectF? = null
    private var cropMatchedImageIndex: Int = -1
    private enum class CropDrag { NONE, LASSO, LEFT, RIGHT, TOP, BOTTOM }
    private var cropDragMode = CropDrag.NONE
    private var cropInitialRect = RectF()
    private val lassoPath = Path()
    private val lassoPoints = ArrayList<PointF>()
    private var lastLassoX = 0f
    private var lastLassoY = 0f
    private var isDrawingLasso = false
    private var lassoFadeAlpha = 0f
    private var lassoSnapAnimator: ValueAnimator? = null

    // Touch / gesture state
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downViewX = 0f
    private var downViewY = 0f
    private var downTime = 0L
    private var magnifier: Magnifier? = null

    init {
        maxLiftOffsetY = dp(96f)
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

    fun setOuterBlurEnabled(enabled: Boolean) {
        if (outerBlurEnabled == enabled) return
        outerBlurEnabled = enabled
        if (enabled) {
            rebuildBlurNode()
        } else {
            try {
                blurNode?.discardDisplayList()
            } catch (_: Throwable) {
            }
            blurNode = null
        }
        invalidate()
    }

    fun setScreenshot(bitmap: Bitmap) {
        screenshot = bitmap
        updateBaseMatrix()
        rebuildBlurNode()
        contentPathDirty = true
        invalidate()
    }

    fun setBlurredWallpaper(bitmap: Bitmap?) {
        blurredWallpaper = bitmap?.takeIf { !it.isRecycled }
        invalidate()
    }

    fun setStatusBarHeight(px: Int) {
        val clamped = px.coerceAtLeast(0)
        if (statusBarHeightPx != clamped) {
            statusBarHeightPx = clamped
            rebuildBlurNode()
            invalidate()
        }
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

    /** Updates smart entities without resetting an active user swipe selection. */
    fun updateDocumentEntities(entities: List<RecEntity>) {
        document = ScreenRecDocument(document.lines, entities)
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
        cropMatchedImageIndex = -1
        contentPathDirty = true
        invalidate()
    }

    fun setImageBadges(badges: Map<Int, Pair<String, Boolean>>) {
        imageBadges = badges
        invalidate()
    }

    fun clearSelectedImage() {
        if (selectedImageIndex != -1) {
            selectedImageIndex = -1
            contentPathDirty = true
            invalidate()
        }
    }

    fun setMaxLiftOffset(px: Float) {
        maxLiftOffsetY = px.coerceAtLeast(dp(64f))
        if (liftOffsetY > maxLiftOffsetY) {
            setLiftOffset(maxLiftOffsetY)
        }
    }

    private fun setLiftOffset(value: Float) {
        liftOffsetY = value.coerceIn(0f, maxLiftOffsetY)
        userMatrix.setTranslate(0f, -liftOffsetY)
        rebuildTotalMatrix()
        invalidate()
    }

    private fun hasFocusedImage(): Boolean =
        mode == Mode.TEXT && selectedImageIndex in detectedImages.indices

    private fun hasFocusedText(): Boolean =
        mode == Mode.TEXT && selectedImageIndex < 0 && selectionEngine.hasSelection()

    private fun isLiftAllowed(): Boolean =
        mode == Mode.TEXT && selectedImageIndex < 0 && !selectionEngine.hasSelection()

    private fun animateLiftTo(target: Float) {
        val clamped = target.coerceIn(0f, maxLiftOffsetY)
        liftAnimator?.cancel()
        if (abs(liftOffsetY - clamped) < 0.5f) {
            setLiftOffset(clamped)
            return
        }
        liftAnimator = ValueAnimator.ofFloat(liftOffsetY, clamped).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener { setLiftOffset(it.animatedValue as Float) }
            start()
        }
    }

    fun setMode(newMode: Mode) {
        if (mode == newMode) return
        mode = newMode
        cropRect = null
        cropMatchedImageIndex = -1
        lassoPath.reset()
        lassoPoints.clear()
        isDrawingLasso = false
        lassoFadeAlpha = 0f
        lassoSnapAnimator?.cancel()
        cropDragMode = CropDrag.NONE
        if (mode == Mode.CROP) {
            animateLiftTo(0f)
        }
        listener?.onCropChanged(null, null, -1)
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
        contentPathDirty = true
        if (liftOffsetY > 0.5f) {
            animateLiftTo(0f)
            notifySelectionChanged(useUnlifted = true)
        } else {
            notifySelectionChanged()
        }
        invalidate()
    }

    fun clearSelection() {
        selectionEngine.clearSelection()
        contentPathDirty = true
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
        liftAnimator?.cancel()
        liftAnimator = null
        lassoSnapAnimator?.cancel()
        lassoSnapAnimator = null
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

    private fun drawCleanStatusBarMask(canvas: Canvas, bmp: Bitmap) {
        val barH = statusBarHeightPx
        if (barH <= 0 || barH >= bmp.height - 8) return
        val sampleBottom = (barH + 4).coerceAtMost(bmp.height)
        statusSrcRect.set(0, barH, bmp.width, sampleBottom)
        statusDstRect.set(0, 0, bmp.width, barH)
        canvas.drawBitmap(bmp, statusSrcRect, statusDstRect, null)
    }

    private fun rebuildBlurNode() {
        if (!outerBlurEnabled) {
            try {
                blurNode?.discardDisplayList()
            } catch (_: Throwable) {
            }
            blurNode = null
            return
        }
        val bmp = screenshot ?: return
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return
        try {
            val node = RenderNode("ScreenRecOuterBlur")
            node.setPosition(0, 0, bmp.width, bmp.height)
            node.setRenderEffect(
                RenderEffect.createBlurEffect(dp(5f), dp(5f), Shader.TileMode.CLAMP),
            )
            val recCanvas = node.beginRecording(bmp.width, bmp.height)
            recCanvas.drawBitmap(bmp, 0f, 0f, null)
            // Erase captured status bar icons BEFORE blurring so no fuzzy shadow ring surrounds live icons.
            drawCleanStatusBarMask(recCanvas, bmp)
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
        if (hasFocusedImage()) {
            val img = detectedImages[selectedImageIndex]
            val imgPad = dp(0.5f)
            val imgR = dp(9f)
            tmpRect.set(img.left - imgPad, img.top - imgPad, img.right + imgPad, img.bottom + imgPad)
            contentPath.addRoundRect(tmpRect, imgR, imgR, Path.Direction.CW)
            return
        }
        val padX = dp(2f)
        val padY = dp(1.2f)
        for (line in document.lines) {
            val q = line.quad
            if (q != null && q.isRotated) {
                val lb = q.localBounds()
                val lw = lb[2] - lb[0]
                val lh = lb[3] - lb[1]
                val lineR = (min(lw, lh) / 6f).coerceIn(dp(1.5f), dp(6f))
                rotatedHelperPath.reset()
                rotatedHelperPath.addRoundRect(
                    lb[0] - padX,
                    lb[1] - padY,
                    lb[2] + padX,
                    lb[3] + padY,
                    lineR,
                    lineR,
                    Path.Direction.CW,
                )
                rotatedHelperMatrix.setRotate(q.angleDeg)
                rotatedHelperMatrix.postTranslate(q.x0, q.y0)
                rotatedHelperPath.transform(rotatedHelperMatrix)
                contentPath.addPath(rotatedHelperPath)
            } else {
                val lineR = (min(line.bounds.width, line.bounds.height) / 6f).coerceIn(dp(1.5f), dp(6f))
                tmpRect.set(
                    line.bounds.left - padX,
                    line.bounds.top - padY,
                    line.bounds.right + padX,
                    line.bounds.bottom + padY,
                )
                contentPath.addRoundRect(tmpRect, lineR, lineR, Path.Direction.CW)
            }
        }
        // Xiaobu state 1 (text focused): keep ONLY text sharp while blurring all images/QRs.
        if (hasFocusedText()) {
            return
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
        val imgPad = dp(0.5f)
        val imgR = dp(9f)
        // Xiaobu state 0 (idle): keep all detected images completely clear regardless of text inside.
        for (img in detectedImages) {
            tmpRect.set(
                img.left - imgPad,
                img.top - imgPad,
                img.right + imgPad,
                img.bottom + imgPad,
            )
            contentPath.addRoundRect(tmpRect, imgR, imgR, Path.Direction.CW)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = screenshot ?: return
        if (bmp.isRecycled) return

        // Background wallpaper behind lifted rounded-corner screenshot (matches drag-share tilt).
        if (liftOffsetY > 0.5f) {
            val wp = blurredWallpaper
            wallpaperDstRect.set(0, 0, width, height)
            if (wp != null && !wp.isRecycled) {
                canvas.drawBitmap(wp, null, wallpaperDstRect, wallpaperPaint)
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), wallpaperScrimPaint)
        }

        // Frozen screenshot (clipped with rounded corners while lifted)
        canvas.save()
        canvas.concat(totalMatrix)
        if (liftOffsetY > 0.5f) {
            val cr = dp(22f)
            cardClipPath.reset()
            cardClipPath.addRoundRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), cr, cr, Path.Direction.CW)
            canvas.clipPath(cardClipPath)
        }
        canvas.drawBitmap(bmp, 0f, 0f, null)
        // Erase captured status bar on the base layer as well so no ghost icons appear during blur fade-in.
        drawCleanStatusBarMask(canvas, bmp)

        // 2. Breeno-style outer light blur outside recognized text/QR or circled box
        val focusedImage = hasFocusedImage()
        val focusedText = hasFocusedText()
        val shouldShowBlur = (mode == Mode.CROP && cropRect != null) || (blurAlpha > 0.01f && !contentPath.isEmpty)
        rebuildContentPathIfNeeded()
        if (mode == Mode.CROP) {
            if (cropRect != null && !contentPath.isEmpty) {
                canvas.save()
                canvas.clipOutPath(contentPath)
                if (outerBlurEnabled) {
                    outerDimPaint.alpha = if (isNightMode) 96 else 64
                    canvas.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), outerDimPaint)
                } else {
                    flymeDimPaint.alpha = 0x73
                    canvas.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), flymeDimPaint)
                }
                canvas.restore()
            } else {
                if (outerBlurEnabled) {
                    outerDimPaint.alpha = if (isNightMode) 84 else 52
                    canvas.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), outerDimPaint)
                } else {
                    flymeDimPaint.alpha = 0x73
                    canvas.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), flymeDimPaint)
                }
            }
        } else if (shouldShowBlur && !contentPath.isEmpty) {
            canvas.save()
            // Synchronize outer blur reveal radially behind the Flyme expanding wavefront.
            if (launchWaveActive && launchWaveProgress < 0.999f) {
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
            if (outerBlurEnabled) {
                val node = blurNode
                if (node != null && canvas.isHardwareAccelerated) {
                    node.alpha = blurAlpha
                    canvas.drawRenderNode(node)
                }
                val dimBase = if (focusedImage || focusedText) {
                    if (isNightMode) 72 else 42
                } else {
                    if (isNightMode) 48 else 26
                }
                outerDimPaint.alpha = (dimBase * blurAlpha).toInt()
                canvas.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), outerDimPaint)
            } else {
                flymeDimPaint.alpha = (0x73 * blurAlpha).toInt()
                canvas.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), flymeDimPaint)
            }
            canvas.restore()
        }

        // 3. Detected images, merged text highlights & entities (TEXT mode)
        if (mode == Mode.TEXT) {
            val imgCorner = dp(9f)
            if (focusedImage) {
                val img = detectedImages[selectedImageIndex]
                canvas.drawRoundRect(img, imgCorner, imgCorner, imageEdgeShadowPaint)
                canvas.drawRoundRect(img, imgCorner, imgCorner, imageSelectedFillPaint)
                canvas.drawRoundRect(img, imgCorner, imgCorner, imageSelectedStrokePaint)
            } else {
                if (!focusedText) {
                    detectedImages.forEachIndexed { idx, img ->
                        if (idx == selectedImageIndex) {
                            canvas.drawRoundRect(img, imgCorner, imgCorner, imageEdgeShadowPaint)
                            canvas.drawRoundRect(img, imgCorner, imgCorner, imageSelectedFillPaint)
                            canvas.drawRoundRect(img, imgCorner, imgCorner, imageSelectedStrokePaint)
                        } else {
                            canvas.drawRoundRect(img, imgCorner, imgCorner, imageEdgeShadowPaint)
                            canvas.drawRoundRect(img, imgCorner, imgCorner, imageStrokePaint)
                        }
                    }
                }
                val drawLineHint = isNightMode
                for (line in document.lines) {
                    val lq = line.quad
                    val lineRotated = lq != null && lq.isRotated
                    if (drawLineHint) {
                        if (lineRotated) {
                            val lb = lq.localBounds()
                            val lineR = (min(lb[2] - lb[0], lb[3] - lb[1]) / 6f).coerceIn(dp(1.5f), dp(5f))
                            canvas.save()
                            canvas.translate(lq.x0, lq.y0)
                            canvas.rotate(lq.angleDeg)
                            tmpRect.set(lb[0], lb[1], lb[2], lb[3])
                            canvas.drawRoundRect(tmpRect, lineR, lineR, lineHintPaint)
                            canvas.restore()
                        } else {
                            val lineR = (min(line.bounds.width, line.bounds.height) / 6f).coerceIn(dp(1.5f), dp(5f))
                            tmpRect.set(line.bounds.left, line.bounds.top, line.bounds.right, line.bounds.bottom)
                            canvas.drawRoundRect(tmpRect, lineR, lineR, lineHintPaint)
                        }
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
                        while (i + 1 < chars.size && chars[i + 1].selected) {
                            i++
                        }
                        val end = i
                        if (lineRotated) {
                            val lb = lq.localBounds()
                            var minU = Float.MAX_VALUE
                            var minV = lb[1]
                            var maxU = -Float.MAX_VALUE
                            var maxV = lb[3]
                            for (ci in start..end) {
                                val ch = chars[ci]
                                val span = if (ch.quad != null) lq.projectSpan(ch.quad) else lq.projectRect(ch.bounds)
                                if (span[0] < minU) minU = span[0]
                                if (span[1] < minV) minV = span[1]
                                if (span[2] > maxU) maxU = span[2]
                                if (span[3] > maxV) maxV = span[3]
                            }
                            val selR = (min(maxU - minU, maxV - minV) / 6f).coerceIn(dp(1.5f), dp(5f))
                            canvas.save()
                            canvas.translate(lq.x0, lq.y0)
                            canvas.rotate(lq.angleDeg)
                            tmpRect.set(minU, minV, maxU, maxV)
                            canvas.drawRoundRect(tmpRect, selR, selR, selectedPaint)
                            canvas.restore()
                        } else {
                            var minTop = min(line.bounds.top, chars[start].bounds.top)
                            var maxBottom = max(line.bounds.bottom, chars[start].bounds.bottom)
                            for (ci in start..end) {
                                if (chars[ci].bounds.top < minTop) minTop = chars[ci].bounds.top
                                if (chars[ci].bounds.bottom > maxBottom) maxBottom = chars[ci].bounds.bottom
                            }
                            tmpRect.set(chars[start].bounds.left, minTop, chars[end].bounds.right, maxBottom)
                            val selR = (min(tmpRect.width(), tmpRect.height()) / 6f).coerceIn(dp(1.5f), dp(5f))
                            canvas.drawRoundRect(tmpRect, selR, selR, selectedPaint)
                        }
                        i++
                    }
                }
                for (entity in document.entities) {
                    if (entity.matchResult == null) continue
                    val eq = entity.quad
                    if (eq != null && eq.isRotated) {
                        if (eq.length <= dp(6f)) continue
                        val ux = (eq.x1 - eq.x0) / eq.length.coerceAtLeast(0.001f)
                        val uy = (eq.y1 - eq.y0) / eq.length.coerceAtLeast(0.001f)
                        val off = dp(1.0f)
                        // Offset outward along the perpendicular vector pointing from TL to BL.
                        val vx = -uy
                        val vy = ux
                        val sign = if ((eq.x3 - eq.x0) * vx + (eq.y3 - eq.y0) * vy >= 0f) 1f else -1f
                        val ox = vx * sign * off
                        val oy = vy * sign * off
                        canvas.drawLine(eq.x3 + ox, eq.y3 + oy, eq.x2 + ox, eq.y2 + oy, entityUnderlinePaint)
                    } else {
                        if (entity.bounds.width <= dp(6f)) continue
                        val y = entity.bounds.bottom + dp(1.0f)
                        canvas.drawLine(entity.bounds.left, y, entity.bounds.right, y, entityUnderlinePaint)
                    }
                }
                // 4. QR overlays
                if (!focusedText) {
                    for (hit in qrHits) {
                        drawQrCornerFrame(canvas, hit.bounds)
                    }
                }
            }
        } else {
            // 5. Snapped circle-to-select frame + freehand glowing lasso stroke
            cropRect?.let { drawCropFrame(canvas, it) }
            if ((isDrawingLasso || lassoFadeAlpha > 0.01f) && !lassoPath.isEmpty) {
                val a = if (isDrawingLasso) 1f else lassoFadeAlpha
                lassoHaloPaint.alpha = (110 * a).toInt()
                lassoCorePaint.alpha = (242 * a).toInt()
                canvas.drawPath(lassoPath, lassoHaloPaint)
                canvas.drawPath(lassoPath, lassoCorePaint)
            }
        }
        canvas.restore()

        // Screen-space QR & original/GIF pill badges (fixed readable size regardless of lift)
        if (mode == Mode.TEXT) {
            if (!focusedImage && !focusedText) {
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
            if (!focusedText && imageBadges.isNotEmpty()) {
                val margin = dp(8f)
                val bh = dp(20f)
                val padX = dp(7f)
                for ((idx, badge) in imageBadges) {
                    if (focusedImage && idx != selectedImageIndex) continue
                    val imgRect = detectedImages.getOrNull(idx) ?: continue
                    val screenRect = mapToScreen(imgRect)
                    if (screenRect.width() < dp(64f) || screenRect.height() < dp(44f)) continue
                    val (label, isAnimated) = badge
                    // Breeno-style: keep unselected static thumbnails clean with no floating pill badge.
                    if (!isAnimated && idx != selectedImageIndex) continue
                    val tw = imageBadgeTextPaint.measureText(label)
                    val bw = (tw + padX * 2f).coerceAtLeast(dp(34f))
                    val bl = screenRect.left + margin
                    val bb = screenRect.bottom - margin
                    tmpRect.set(bl, bb - bh, bl + bw, bb)
                    val bgPaint = if (isAnimated) imageBadgeAnimBgPaint else imageBadgeStaticBgPaint
                    canvas.drawRoundRect(tmpRect, bh * 0.5f, bh * 0.5f, bgPaint)
                    val textY = tmpRect.centerY() -
                        (imageBadgeTextPaint.descent() + imageBadgeTextPaint.ascent()) * 0.5f
                    canvas.drawText(label, tmpRect.centerX(), textY, imageBadgeTextPaint)
                }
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
        val radius = dp(14f)
        canvas.drawRoundRect(r, radius, radius, cropGlowPaint)
        canvas.drawRoundRect(r, radius, radius, cropStrokePaint)

        // Subtle ColorOS 17 midpoint pill handles on all 4 edges
        val halfLen = dp(7f)
        val halfThick = dp(2.2f)
        val pillR = halfThick
        val cx = r.centerX()
        val cy = r.centerY()
        // Left & Right
        tmpRect.set(r.left - halfThick, cy - halfLen, r.left + halfThick, cy + halfLen)
        canvas.drawRoundRect(tmpRect, pillR, pillR, cropHandleDotPaint)
        canvas.drawRoundRect(tmpRect, pillR, pillR, cropHandleBorderPaint)
        tmpRect.set(r.right - halfThick, cy - halfLen, r.right + halfThick, cy + halfLen)
        canvas.drawRoundRect(tmpRect, pillR, pillR, cropHandleDotPaint)
        canvas.drawRoundRect(tmpRect, pillR, pillR, cropHandleBorderPaint)
        // Top & Bottom
        tmpRect.set(cx - halfLen, r.top - halfThick, cx + halfLen, r.top + halfThick)
        canvas.drawRoundRect(tmpRect, pillR, pillR, cropHandleDotPaint)
        canvas.drawRoundRect(tmpRect, pillR, pillR, cropHandleBorderPaint)
        tmpRect.set(cx - halfLen, r.bottom - halfThick, cx + halfLen, r.bottom + halfThick)
        canvas.drawRoundRect(tmpRect, pillR, pillR, cropHandleDotPaint)
        canvas.drawRoundRect(tmpRect, pillR, pillR, cropHandleBorderPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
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
                downTime = event.eventTime
                liftStartOffset = liftOffsetY
                isLiftingCanvas = false

                // Direct swipe-to-select (no long press)
                if (selectionEngine.onDown(ix, iy)) {
                    if (selectedImageIndex != -1) {
                        selectedImageIndex = -1
                    }
                    contentPathDirty = true
                    listener?.onSelectionStarted()
                    showMagnifier(event.x, event.y)
                    invalidate()
                    return true
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (selectionEngine.isCapturing) {
                    if (selectionEngine.onMove(ix, iy)) {
                        // Defer notifySelectionChanged() until finger release (ACTION_UP/CANCEL).
                        invalidate()
                    }
                    showMagnifier(event.x, event.y)
                    return true
                }
                val dx = abs(event.x - downViewX)
                val dy = abs(event.y - downViewY)
                if (isLiftAllowed() && (isLiftingCanvas || (dy > touchSlop && dy >= dx * 0.8f))) {
                    isLiftingCanvas = true
                    liftAnimator?.cancel()
                    setLiftOffset(liftStartOffset + (downViewY - event.y))
                    return true
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (selectionEngine.isCapturing) {
                    selectionEngine.onUp()
                    contentPathDirty = true
                    hideMagnifier()
                    val willResetLift = selectionEngine.hasSelection() && liftOffsetY > 0.5f
                    if (willResetLift) {
                        animateLiftTo(0f)
                    }
                    notifySelectionChanged(useUnlifted = willResetLift)
                    invalidate()
                    return true
                }
                hideMagnifier()
                if (isLiftingCanvas) {
                    isLiftingCanvas = false
                    animateLiftTo(if (liftOffsetY >= maxLiftOffsetY * 0.30f) maxLiftOffsetY else 0f)
                    return true
                }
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
                    // Check detected image tap next (pops image menu without switching to Circle mode)
                    val imgIdx = detectedImages.indexOfFirst { it.contains(ix, iy) }
                    if (imgIdx >= 0) {
                        if (selectionEngine.hasSelection()) {
                            selectionEngine.clearSelection()
                            contentPathDirty = true
                            listener?.onSelectionChanged("", null, false)
                        }
                        if (selectedImageIndex != imgIdx) {
                            selectedImageIndex = imgIdx
                            contentPathDirty = true
                        }
                        val imgRect = detectedImages[imgIdx]
                        val willResetLift = liftOffsetY > 0.5f
                        if (willResetLift) {
                            animateLiftTo(0f)
                        }
                        val screenAnchor = if (willResetLift) mapToUnliftedScreen(imgRect) else mapToScreen(imgRect)
                        listener?.onImageTapped(imgIdx, RectF(imgRect), screenAnchor)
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
        val maxW = bmp.width.toFloat()
        val maxH = bmp.height.toFloat()
        val ix = imgPt[0].coerceIn(0f, maxW)
        val iy = imgPt[1].coerceIn(0f, maxH)
        val handleRadius = dp(22f) / max(0.25f, totalMatrixScale())

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lassoSnapAnimator?.cancel()
                val existing = cropRect
                if (existing != null) {
                    cropInitialRect.set(existing)
                    val edgeMode = when {
                        hypot(ix - existing.left, iy - existing.centerY()) <= handleRadius -> CropDrag.LEFT
                        hypot(ix - existing.right, iy - existing.centerY()) <= handleRadius -> CropDrag.RIGHT
                        hypot(ix - existing.centerX(), iy - existing.top) <= handleRadius -> CropDrag.TOP
                        hypot(ix - existing.centerX(), iy - existing.bottom) <= handleRadius -> CropDrag.BOTTOM
                        else -> CropDrag.NONE
                    }
                    if (edgeMode != CropDrag.NONE) {
                        cropDragMode = edgeMode
                        cropMatchedImageIndex = -1
                        return true
                    }
                }
                // Start a fresh freehand circle-to-select lasso
                cropDragMode = CropDrag.LASSO
                isDrawingLasso = true
                cropRect = null
                cropMatchedImageIndex = -1
                lassoPath.reset()
                lassoPath.moveTo(ix, iy)
                lassoPoints.clear()
                lassoPoints.add(PointF(ix, iy))
                lastLassoX = ix
                lastLassoY = iy
                lassoFadeAlpha = 1f
                contentPathDirty = true
                listener?.onCropChanged(null, null, -1)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                when (cropDragMode) {
                    CropDrag.LASSO -> {
                        val midX = (lastLassoX + ix) * 0.5f
                        val midY = (lastLassoY + iy) * 0.5f
                        lassoPath.quadTo(lastLassoX, lastLassoY, midX, midY)
                        lastLassoX = ix
                        lastLassoY = iy
                        lassoPoints.add(PointF(ix, iy))
                        invalidate()
                    }
                    CropDrag.LEFT -> {
                        cropRect?.left = ix.coerceIn(0f, cropInitialRect.right - dp(48f))
                        contentPathDirty = true
                        invalidate()
                    }
                    CropDrag.RIGHT -> {
                        cropRect?.right = ix.coerceIn(cropInitialRect.left + dp(48f), maxW)
                        contentPathDirty = true
                        invalidate()
                    }
                    CropDrag.TOP -> {
                        cropRect?.top = iy.coerceIn(0f, cropInitialRect.bottom - dp(48f))
                        contentPathDirty = true
                        invalidate()
                    }
                    CropDrag.BOTTOM -> {
                        cropRect?.bottom = iy.coerceIn(cropInitialRect.top + dp(48f), maxH)
                        contentPathDirty = true
                        invalidate()
                    }
                    CropDrag.NONE -> return false
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (cropDragMode == CropDrag.LASSO) {
                    isDrawingLasso = false
                    cropDragMode = CropDrag.NONE
                    if (lassoPoints.size <= 1) {
                        lassoFadeAlpha = 0f
                        cropMatchedImageIndex = -1
                        contentPathDirty = true
                        listener?.onCropChanged(null, null, -1)
                        invalidate()
                        return true
                    }
                    var minX = Float.MAX_VALUE
                    var minY = Float.MAX_VALUE
                    var maxX = -Float.MAX_VALUE
                    var maxY = -Float.MAX_VALUE
                    for (pt in lassoPoints) {
                        if (pt.x < minX) minX = pt.x
                        if (pt.y < minY) minY = pt.y
                        if (pt.x > maxX) maxX = pt.x
                        if (pt.y > maxY) maxY = pt.y
                    }
                    val rawBox = RectF(minX, minY, maxX, maxY)
                    var matchedIdx = -1
                    val snapped: RectF? = if (rawBox.width() < dp(20f) && rawBox.height() < dp(20f)) {
                        // Short tap in circle mode: auto-box tapped detected image or text line
                        val hitImgIdx = detectedImages.indexOfFirst { it.contains(ix, iy) }
                        if (hitImgIdx >= 0) {
                            matchedIdx = hitImgIdx
                            RectF(detectedImages[hitImgIdx])
                        } else {
                            val hitLine = document.lines.firstOrNull { it.bounds.contains(ix, iy, dp(8f), dp(8f)) }
                            hitLine?.let {
                                val pad = dp(8f)
                                RectF(
                                    (it.bounds.left - pad).coerceAtLeast(0f),
                                    (it.bounds.top - pad).coerceAtLeast(0f),
                                    (it.bounds.right + pad).coerceAtMost(maxW),
                                    (it.bounds.bottom + pad).coerceAtMost(maxH),
                                )
                            }
                        }
                    } else {
                        val (box, imgIdx) = snapLassoBox(rawBox, maxW, maxH)
                        matchedIdx = imgIdx
                        box
                    }
                    cropRect = snapped
                    cropMatchedImageIndex = matchedIdx
                    contentPathDirty = true
                    if (snapped != null) {
                        lassoSnapAnimator?.cancel()
                        lassoSnapAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
                            duration = 220L
                            interpolator = DecelerateInterpolator()
                            addUpdateListener {
                                lassoFadeAlpha = it.animatedValue as Float
                                invalidate()
                            }
                            start()
                        }
                    } else {
                        lassoFadeAlpha = 0f
                    }
                    notifyCropChanged()
                    invalidate()
                    return true
                }
                if (cropDragMode != CropDrag.NONE) {
                    cropDragMode = CropDrag.NONE
                    contentPathDirty = true
                    notifyCropChanged()
                    invalidate()
                    return true
                }
                return false
            }
        }
        return false
    }

    private fun snapLassoBox(raw: RectF, maxW: Float, maxH: Float): Pair<RectF, Int> {
        val rawArea = (raw.width() * raw.height()).coerceAtLeast(1f)
        // 1. Prefer snapping cleanly to an enclosed detected image.
        var bestImgIdx = -1
        var bestScore = 0f
        for (i in detectedImages.indices) {
            val img = detectedImages[i]
            val l = max(raw.left, img.left)
            val t = max(raw.top, img.top)
            val r = min(raw.right, img.right)
            val b = min(raw.bottom, img.bottom)
            if (r <= l || b <= t) continue
            val interArea = (r - l) * (b - t)
            val imgArea = (img.width() * img.height()).coerceAtLeast(1f)
            val ratio = interArea / min(imgArea, rawArea)
            if (ratio >= 0.55f && imgArea <= rawArea * 2.2f && ratio > bestScore) {
                bestScore = ratio
                bestImgIdx = i
            }
        }
        if (bestImgIdx >= 0) {
            return RectF(detectedImages[bestImgIdx]) to bestImgIdx
        }

        // 2. Otherwise pad slightly and snap to enclosed text lines without ballooning.
        val pad = dp(6f)
        val out = RectF(raw.left - pad, raw.top - pad, raw.right + pad, raw.bottom + pad)
        val maxExpandW = raw.width().coerceAtLeast(dp(44f)) * 1.6f
        val maxExpandH = raw.height().coerceAtLeast(dp(44f)) * 1.6f
        for (line in document.lines) {
            if (out.contains(line.bounds.centerX, line.bounds.centerY)) {
                val candL = min(out.left, line.bounds.left - pad)
                val candT = min(out.top, line.bounds.top - pad)
                val candR = max(out.right, line.bounds.right + pad)
                val candB = max(out.bottom, line.bounds.bottom + pad)
                if ((candR - candL) <= maxExpandW && (candB - candT) <= maxExpandH) {
                    out.set(candL, candT, candR, candB)
                }
            }
        }
        val minSize = dp(44f)
        if (out.width() < minSize) {
            val cx = out.centerX()
            out.left = cx - minSize * 0.5f
            out.right = cx + minSize * 0.5f
        }
        if (out.height() < minSize) {
            val cy = out.centerY()
            out.top = cy - minSize * 0.5f
            out.bottom = cy + minSize * 0.5f
        }
        out.left = out.left.coerceIn(0f, max(0f, maxW - minSize))
        out.top = out.top.coerceIn(0f, max(0f, maxH - minSize))
        out.right = out.right.coerceIn(out.left + minSize, maxW)
        out.bottom = out.bottom.coerceIn(out.top + minSize, maxH)
        return out to -1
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

    private fun notifySelectionChanged(useUnlifted: Boolean = false) {
        val text = selectionEngine.getSelectedText()
        val bounds = selectionEngine.getSelectionBounds()?.let {
            val rect = RectF(it.left, it.top, it.right, it.bottom)
            if (useUnlifted) mapToUnliftedScreen(rect) else mapToScreen(rect)
        }
        listener?.onSelectionChanged(text, bounds, selectionEngine.isAllSelected())
    }

    private fun notifyCropChanged() {
        val r = cropRect
        if (r == null) {
            listener?.onCropChanged(null, null, -1)
        } else {
            listener?.onCropChanged(RectF(r), mapToScreen(r), cropMatchedImageIndex)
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

    private fun mapToUnliftedScreen(imageRect: RectF): RectF {
        val out = RectF(imageRect)
        baseMatrix.mapRect(out)
        return out
    }

    private fun totalMatrixScale(): Float {
        val vals = FloatArray(9)
        totalMatrix.getValues(vals)
        return abs(vals[Matrix.MSCALE_X]).coerceAtLeast(0.1f)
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
