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

    private var frozenBitmap: Bitmap? = null
    private var ocrRequest: AicrOcrClient.Request? = null
    private var lastAnchor: RectF? = null
    private var activeQrHit: QrCodeScanner.QrHit? = null
    private var ocrFinished = false
    private var qrFinished = false
    private var ocrLineCount = 0
    private var qrCount = 0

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

        val root = FrameLayout(this)
        canvasView = ScreenRecCanvasView(this).apply {
            setScreenshot(bitmap)
            setRecognizing(true)
            listener = object : ScreenRecCanvasView.Listener {
                override fun onSelectionChanged(selectedText: String, screenAnchor: RectF?, allSelected: Boolean) {
                    lastAnchor = screenAnchor
                    val match = resolveSmartMatch(selectedText)
                    menuOverlay.showTextMenu(selectedText, screenAnchor, allSelected, match)
                }

                override fun onQrTapped(hit: QrCodeScanner.QrHit, screenRect: RectF) {
                    activeQrHit = hit
                    menuOverlay.showQrCard(hit)
                }

                override fun onCropChanged(imageRect: RectF?, screenRect: RectF?) {
                    menuOverlay.showCropMenu(screenRect)
                }

                override fun onBlankTap() {
                    menuOverlay.hideQrCard()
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
            menuOverlay.applySafeInsets(bars.top, bars.bottom)
            insets
        }
        setContentView(root)
        root.requestApplyInsets()

        startRecognition(bitmap)
    }

    private fun startRecognition(bitmap: Bitmap) {
        menuOverlay.setStatus("识屏中…")
        // 1. Parallel AICR V2 OCR (downsampled to <= 1920px long edge, coords mapped back 1:1)
        ocrRequest = AicrOcrClient.recognizeForScreenRec(
            applicationContext,
            bitmap,
            ScreenRecognitionContract.OCR_MAX_EDGE_PX,
        ) { result, error ->
            if (isDestroyed || isFinishing) return@recognizeForScreenRec
            ocrFinished = true
            if (result != null && result.lines.isNotEmpty()) {
                bgExecutor.execute {
                    val doc = ScreenRecDocument.buildFromOcr(result) { text ->
                        SmartActionMatcher.match(text, smartRules, packageProbe)
                    }
                    mainHandler.post {
                        if (isDestroyed || isFinishing) return@post
                        ocrLineCount = doc.lines.size
                        canvasView.setDocument(doc)
                        updateRecognitionDoneState()
                    }
                }
            } else {
                if (error != null) {
                    PortalLog.i(TAG, "OCR returned no text or error: ${error.message}")
                }
                ocrLineCount = 0
                updateRecognitionDoneState()
            }
        }

        // 2. Parallel ZXing multi-QR scan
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
        if (ocrFinished && qrFinished) {
            canvasView.setRecognizing(false)
            val status = when {
                ocrLineCount > 0 && qrCount > 0 -> "直接划字 · ${qrCount} 个二维码"
                ocrLineCount > 0 -> "直接划字，可多段拼接"
                qrCount > 0 -> "发现 ${qrCount} 个二维码 · 可切「框图」"
                else -> "未识别到文字，可切「框图」自由裁剪"
            }
            menuOverlay.setStatus(status)
        }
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
            if (mode == ScreenRecCanvasView.Mode.TEXT) {
                menuOverlay.showTextMenu(
                    canvasView.getSelectedText(),
                    lastAnchor,
                    canvasView.isAllSelected(),
                    resolveSmartMatch(canvasView.getSelectedText()),
                )
            }
        }

        override fun onToggleSelectAll() {
            if (canvasView.isAllSelected()) {
                canvasView.clearSelection()
            } else {
                canvasView.selectAll()
            }
        }

        override fun onClose() {
            finish()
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
        val rect = canvasView.getCropImageRect() ?: return null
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
