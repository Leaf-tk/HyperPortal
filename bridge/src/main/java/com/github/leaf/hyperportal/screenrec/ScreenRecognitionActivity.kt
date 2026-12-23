// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import com.github.leaf.hyperportal.ocr.AicrOcrClient
import com.github.leaf.hyperportal.smart.AndroidSmartPackageProbe
import com.github.leaf.hyperportal.smart.SmartActionMatcher
import com.github.leaf.hyperportal.smart.SmartRuleStore
import com.github.leaf.hyperportal.util.PortalLog
import com.github.leaf.hyperportal.util.QrCodeScanner
import java.util.concurrent.Executors

/**
 * Isolated full-screen recognition Activity.
 * Renders the frozen screenshot 1:1 edge-to-edge (including display cutout / bars),
 * runs AICR V2 OCR + ZXing multi-QR scanning in parallel off the main thread,
 * and presents Flyme-style swipe selection + Breeno-style outer blur + an
 * independent capsule menu (never touching the existing drag-to-portal shelf).
 */
class ScreenRecognitionActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()

    private lateinit var canvasView: ScreenRecCanvasView
    private lateinit var menuOverlay: ScreenRecMenuOverlay

    private var sessionToken: String? = null
    private var frozenBitmap: Bitmap? = null
    private var ocrRequest: AicrOcrClient.Request? = null
    private var lastAnchor: RectF? = null
    private var activeImageRect: RectF? = null
    private var activeQrHit: QrCodeScanner.QrHit? = null
    private var viewDoc: ScreenRecDocument = ScreenRecDocument.empty()
    private var ocrFinished = false
    private var qrFinished = false
    private var viewSnapReceived = false
    private var ocrLineCount = 0
    private var imgCount = 0
    private var qrCount = 0
    private var safeTopPx = 0
    private var safeBottomPx = 0

    private lateinit var packageProbe: AndroidSmartPackageProbe
    private lateinit var smartRules: SmartRuleStore.Rules

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)

        window.setDecorFitsSystemWindows(false)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)

        val token = intent?.getStringExtra(ScreenRecognitionContract.EXTRA_SESSION_TOKEN)
        sessionToken = token
        val bitmap = ScreenCaptureSessionStore.take(token)
        if (bitmap == null || bitmap.isRecycled) {
            Toast.makeText(this, "未获取到屏幕截图，请重试", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        frozenBitmap = bitmap
        packageProbe = AndroidSmartPackageProbe(applicationContext)
        smartRules = SmartRuleStore.get(applicationContext)

        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))

        val dm = resources.displayMetrics
        safeTopPx = resolveSystemBarHeight("status_bar_height", (dm.density * 36f).toInt())
        safeBottomPx = bitmap.height - resolveSystemBarHeight("navigation_bar_height", (dm.density * 24f).toInt())

        val root = FrameLayout(this)
        canvasView = ScreenRecCanvasView(this).apply {
            setScreenshot(bitmap)
            setRecognizing(true)
            startLaunchExpandAnimation()
            listener = object : ScreenRecCanvasView.Listener {
                override fun onSelectionStarted() {
                    activeImageRect = null
                    menuOverlay.setTextSelectionActive(true)
                }

                override fun onSelectionChanged(selectedText: String, screenAnchor: RectF?, allSelected: Boolean) {
                    activeImageRect = null
                    lastAnchor = screenAnchor
                    menuOverlay.setTextSelectionActive(selectedText.isNotEmpty())
                    val match = resolveSmartMatch(selectedText)
                    menuOverlay.showTextMenu(selectedText, screenAnchor, allSelected, match)
                }

                override fun onQrTapped(hit: QrCodeScanner.QrHit, screenRect: RectF) {
                    activeImageRect = null
                    activeQrHit = hit
                    menuOverlay.setTextSelectionActive(false)
                    menuOverlay.showQrCard(hit)
                }

                override fun onImageTapped(imageRect: RectF, screenRect: RectF) {
                    activeQrHit = null
                    activeImageRect = imageRect
                    menuOverlay.setTextSelectionActive(false)
                    menuOverlay.showImageMenu(screenRect)
                }

                override fun onCropChanged(imageRect: RectF?, screenRect: RectF?) {
                    activeImageRect = null
                    menuOverlay.showCropMenu(screenRect)
                }

                override fun onBlankTap() {
                    activeImageRect = null
                    menuOverlay.setTextSelectionActive(false)
                    menuOverlay.hideQrCard()
                    menuOverlay.hideFloatingMenu()
                }
            }
        }
        menuOverlay = ScreenRecMenuOverlay(this).apply {
            callbacks = createMenuCallbacks()
        }

        root.addView(
            canvasView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        root.addView(
            menuOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        root.setOnApplyWindowInsetsListener { _: View, insets: WindowInsets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            if (bars.top > 0) safeTopPx = bars.top
            frozenBitmap?.let { bmp ->
                safeBottomPx = bmp.height - bars.bottom.coerceAtLeast(0)
            }
            menuOverlay.applySafeInsets(bars.top, bars.bottom)
            canvasView.setMaxLiftOffset(bars.bottom + resources.displayMetrics.density * 78f)
            insets
        }
        setContentView(root)
        root.requestApplyInsets()

        startRecognition(bitmap)
    }

    private fun startRecognition(bitmap: Bitmap) {
        menuOverlay.setStatus("识屏中…")

        // Stage 1 (Flyme-style View-tree fast path): render real View text & strict-filtered image boxes immediately.
        ScreenCaptureSessionStore.observeViewSnapshot(sessionToken) { snapshot ->
            if (isDestroyed || isFinishing) return@observeViewSnapshot
            bgExecutor.execute {
                val filteredLines = snapshot.textLines.filter { line ->
                    line.bounds.centerY > safeTopPx && line.bounds.centerY < safeBottomPx
                }
                val doc = ScreenRecDocument.buildFromViewLines(filteredLines) { text ->
                    SmartActionMatcher.match(text, smartRules, packageProbe)
                }
                val imgs = snapshot.imageRects
                    .filter { it.centerY > safeTopPx && it.centerY < safeBottomPx }
                    .map { RectF(it.left, it.top, it.right, it.bottom) }
                mainHandler.post {
                    if (isDestroyed || isFinishing) return@post
                    viewSnapReceived = true
                    viewDoc = doc
                    if (!ocrFinished && !canvasView.hasSelection() && doc.lines.isNotEmpty()) {
                        ocrLineCount = doc.lines.size
                        canvasView.setDocument(doc)
                    }
                    if (imgs.isNotEmpty()) {
                        imgCount = imgs.size
                        canvasView.setDetectedImages(imgs)
                    }
                    // Dismiss scan aurora immediately once real View content is ready (Flyme instant feel).
                    if (doc.lines.isNotEmpty() || imgs.isNotEmpty()) {
                        canvasView.setRecognizing(false)
                    }
                    updateRecognitionDoneState()
                }
            }
        }

        // Stage 2: Parallel AICR V2 OCR (downsampled to <= 1920px long edge, coords mapped back 1:1)
        ocrRequest = AicrOcrClient.recognizeForScreenRec(
            applicationContext,
            bitmap,
            ScreenRecognitionContract.OCR_MAX_EDGE_PX,
        ) { result, error ->
            if (isDestroyed || isFinishing) return@recognizeForScreenRec
            ocrFinished = true
            bgExecutor.execute {
                val ocrDoc = if (result != null && result.lines.isNotEmpty()) {
                    val fullDoc = ScreenRecDocument.buildFromOcr(result) { text ->
                        SmartActionMatcher.match(text, smartRules, packageProbe)
                    }
                    // Drop accidental status-bar / gesture-bar OCR hits (e.g. top-left clock).
                    val filteredLines = fullDoc.lines.filter { line ->
                        line.bounds.centerY > safeTopPx && line.bounds.centerY < safeBottomPx
                    }.mapIndexed { idx, line ->
                        line.copy(
                            lineIndex = idx,
                            chars = line.chars.mapIndexed { ci, ch -> ch.copy(lineIndex = idx, charIndex = ci) },
                        )
                    }
                    ScreenRecDocument(filteredLines, fullDoc.entities)
                } else {
                    if (error != null) {
                        PortalLog.i(TAG, "OCR returned no text or error: ${error.message}")
                    }
                    ScreenRecDocument.empty()
                }
                val mergedDoc = ScreenRecDocument.mergeViewAndOcr(viewDoc, ocrDoc)
                mainHandler.post {
                    if (isDestroyed || isFinishing) return@post
                    // Never clobber an active Stage-1 user selection mid-swipe.
                    if (!canvasView.hasSelection() && (mergedDoc.lines.isNotEmpty() || !viewSnapReceived)) {
                        ocrLineCount = mergedDoc.lines.size
                        canvasView.setDocument(mergedDoc)
                    } else if (ocrLineCount == 0) {
                        ocrLineCount = mergedDoc.lines.size
                    }
                    updateRecognitionDoneState()
                }
            }
        }

        // Stage 2b: Parallel ZXing multi-QR scan
        bgExecutor.execute {
            val hits = QrCodeScanner.scanWithBounds(bitmap)
            mainHandler.post {
                if (isDestroyed || isFinishing) return@post
                qrFinished = true
                qrCount = hits.size
                if (hits.isNotEmpty()) {
                    canvasView.setQrHits(hits)
                }
                updateRecognitionDoneState()
            }
        }
    }

    private fun updateRecognitionDoneState() {
        val readyNow = (viewSnapReceived && (ocrLineCount > 0 || imgCount > 0)) || (ocrFinished && qrFinished)
        if (ocrFinished && qrFinished) {
            canvasView.setRecognizing(false)
        }
        if (!readyNow) {
            return
        }
        if (canvasView.getMode() == ScreenRecCanvasView.Mode.CROP) {
            return
        }
        if (ocrLineCount == 0 && imgCount == 0 && qrCount == 0 && ocrFinished && qrFinished) {
            menuOverlay.setStatus("未识别到文字，可点左下角框图")
        } else {
            menuOverlay.setStatus(null)
        }
    }

    private fun resolveSystemBarHeight(name: String, fallback: Int): Int {
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else fallback
    }

    private fun resolveSmartMatch(selectedText: String): SmartActionMatcher.MatchResult? {
        val trimmed = selectedText.trim()
        if (trimmed.length < 3) return null
        canvasView.getMatchingEntityForSelection()?.let { return it.result }
        return try {
            SmartActionMatcher.match(trimmed, smartRules, packageProbe)
        } catch (_: Throwable) {
            null
        }
    }

    private fun createMenuCallbacks() = object : ScreenRecMenuOverlay.Callbacks {
        override fun onSwitchMode(mode: ScreenRecCanvasView.Mode) {
            canvasView.setMode(mode)
            menuOverlay.updateModeTabs(mode)
            menuOverlay.setStatus(null)
            if (mode == ScreenRecCanvasView.Mode.TEXT) {
                val sel = canvasView.getSelectedText()
                menuOverlay.setTextSelectionActive(sel.isNotEmpty())
                menuOverlay.showTextMenu(
                    sel,
                    lastAnchor,
                    canvasView.isAllSelected(),
                    resolveSmartMatch(sel),
                )
            }
        }

        override fun onToggleSelectAll() {
            if (canvasView.getMode() == ScreenRecCanvasView.Mode.CROP) {
                canvasView.setMode(ScreenRecCanvasView.Mode.TEXT)
                menuOverlay.updateModeTabs(ScreenRecCanvasView.Mode.TEXT)
                menuOverlay.setStatus(null)
                canvasView.selectAll()
                return
            }
            if (canvasView.isAllSelected()) {
                canvasView.clearSelection()
            } else {
                canvasView.selectAll()
            }
        }

        override fun onClose() {
            finish()
        }

        override fun onDockBigBang() {
            val text = canvasView.getSelectedText().ifBlank { canvasView.getAllRecognizedText() }
            if (text.isBlank()) {
                Toast.makeText(this@ScreenRecognitionActivity, "当前页面未识别到文字", Toast.LENGTH_SHORT).show()
                return
            }
            ScreenRecActionExecutor.openBigBang(
                this@ScreenRecognitionActivity,
                text,
                canvasView.width / 2,
                canvasView.height / 2,
            )
        }

        override fun onDockVisualSearch() {
            val target = cropCurrent()
                ?: frozenBitmap?.takeIf { !it.isRecycled }?.copy(Bitmap.Config.ARGB_8888, false)
                ?: return
            ScreenRecActionExecutor.visualSearchImage(this@ScreenRecognitionActivity, target)
        }

        override fun onDockSaveScreenshot() {
            val target = cropCurrent()
                ?: frozenBitmap?.takeIf { !it.isRecycled }?.copy(Bitmap.Config.ARGB_8888, false)
                ?: return
            ScreenRecActionExecutor.saveImageToGallery(this@ScreenRecognitionActivity, target)
        }

        override fun onDockTranslate() {
            val text = canvasView.getSelectedText().ifBlank { canvasView.getAllRecognizedText() }
            if (text.isBlank()) {
                Toast.makeText(this@ScreenRecognitionActivity, "当前页面未识别到文字", Toast.LENGTH_SHORT).show()
                return
            }
            ScreenRecActionExecutor.translateText(this@ScreenRecognitionActivity, text)
        }

        override fun onCopyText() {
            ScreenRecActionExecutor.copyText(this@ScreenRecognitionActivity, canvasView.getSelectedText())
        }

        override fun onBigBang() {
            val text = canvasView.getSelectedText()
            val ax = lastAnchor?.centerX()?.toInt() ?: (canvasView.width / 2)
            val ay = lastAnchor?.centerY()?.toInt() ?: (canvasView.height / 2)
            ScreenRecActionExecutor.openBigBang(this@ScreenRecognitionActivity, text, ax, ay)
        }

        override fun onSearchText() {
            ScreenRecActionExecutor.searchText(this@ScreenRecognitionActivity, canvasView.getSelectedText())
        }

        override fun onShareText() {
            ScreenRecActionExecutor.shareText(this@ScreenRecognitionActivity, canvasView.getSelectedText())
        }

        override fun onTranslateText() {
            ScreenRecActionExecutor.translateText(this@ScreenRecognitionActivity, canvasView.getSelectedText())
        }

        override fun onSmartAction(match: SmartActionMatcher.MatchResult) {
            ScreenRecActionExecutor.executeSmartMatch(this@ScreenRecognitionActivity, match)
        }

        override fun onClearSelection() {
            canvasView.clearSelection()
        }

        override fun onSaveCrop() {
            cropCurrent()?.let { ScreenRecActionExecutor.saveImageToGallery(this@ScreenRecognitionActivity, it) }
        }

        override fun onCopyCrop() {
            cropCurrent()?.let { ScreenRecActionExecutor.copyImage(this@ScreenRecognitionActivity, it) }
        }

        override fun onShareCrop() {
            cropCurrent()?.let { ScreenRecActionExecutor.shareImage(this@ScreenRecognitionActivity, it) }
        }

        override fun onVisualSearchCrop() {
            cropCurrent()?.let { ScreenRecActionExecutor.visualSearchImage(this@ScreenRecognitionActivity, it) }
        }

        override fun onOcrCrop() {
            val cropped = cropCurrent() ?: return
            menuOverlay.setStatus("正在识别框内文字…")
            ScreenRecActionExecutor.ocrCropRegion(this@ScreenRecognitionActivity, cropped) { text, error ->
                if (isDestroyed || isFinishing) return@ocrCropRegion
                if (!text.isNullOrBlank()) {
                    ScreenRecActionExecutor.copyText(this@ScreenRecognitionActivity, text, "已复制框内文字")
                    menuOverlay.setStatus("已复制框内文字（${text.length} 字）")
                } else {
                    Toast.makeText(
                        this@ScreenRecognitionActivity,
                        error?.message ?: "框内未识别到文字",
                        Toast.LENGTH_SHORT,
                    ).show()
                    menuOverlay.setStatus("框内未识别到文字")
                }
            }
        }

        override fun onQrOpen(hit: QrCodeScanner.QrHit) {
            ScreenRecActionExecutor.openQrContent(this@ScreenRecognitionActivity, hit.text)
        }

        override fun onQrCopy(hit: QrCodeScanner.QrHit) {
            ScreenRecActionExecutor.copyText(this@ScreenRecognitionActivity, hit.text, "已复制二维码内容")
        }

        override fun onQrShare(hit: QrCodeScanner.QrHit) {
            ScreenRecActionExecutor.shareText(this@ScreenRecognitionActivity, hit.text)
        }

        override fun onDismissQrCard() {
            activeQrHit = null
            menuOverlay.hideQrCard()
        }
    }

    private fun cropCurrent(): Bitmap? {
        val bmp = frozenBitmap ?: return null
        val rect = activeImageRect ?: canvasView.getCropImageRect() ?: return null
        return ScreenRecActionExecutor.cropBitmap(bmp, rect)
    }

    override fun finish() {
        super.finish()
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(screenOffReceiver)
        } catch (_: Throwable) {
        }
        ocrRequest?.cancel()
        ocrRequest = null
        ScreenCaptureSessionStore.clearObserver(sessionToken)
        bgExecutor.shutdownNow()
        canvasView.release()
        frozenBitmap?.let {
            if (!it.isRecycled) it.recycle()
        }
        frozenBitmap = null
    }

    companion object {
        private const val TAG = "HyperPortal/ScreenRec"
    }
}
