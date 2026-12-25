// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.FrameLayout
import android.widget.Toast
import com.github.leaf.hyperportal.data.HyperPortalPreferences
import com.github.leaf.hyperportal.ocr.AicrNerClient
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

    private var rootView: FrameLayout? = null
    private lateinit var canvasView: ScreenRecCanvasView
    private lateinit var menuOverlay: ScreenRecMenuOverlay
    private var isDismissing = false
    private var backInvokedCallback: OnBackInvokedCallback? = null

    private var sessionToken: String? = null
    private var frozenBitmap: Bitmap? = null
    private var ocrRequest: AicrOcrClient.Request? = null
    private var nerRequest: AicrNerClient.Request? = null
    private var cvlmRequest: CvlmSceneDetector.Request? = null
    private var cvlmSuggestions: List<SmartActionMatcher.MatchResult> = emptyList()
    private var lastNerInputText: String? = null
    private var activeDoc: ScreenRecDocument = ScreenRecDocument.empty()
    private var lastAnchor: RectF? = null
    private var activeImageRect: RectF? = null
    private var activeImageIndex: Int = -1
    private var activeMenuScreenRect: RectF? = null
    private var detectedImageOrigIndices: List<Int> = emptyList()
    private val originalImages = HashMap<Int, ScreenCaptureSessionStore.OriginalImage>()
    private val liveMetas = HashMap<Int, ScreenCaptureSessionStore.LivePhotoMeta>()
    private var autoPrefetchedLive = false
    private var activeQrHit: QrCodeScanner.QrHit? = null
    private var viewDoc: ScreenRecDocument = ScreenRecDocument.empty()
    private var ocrDoc: ScreenRecDocument = ScreenRecDocument.empty()
    private var ocrEnabled = true
    private var ocrSkipDoneRunnable: Runnable? = null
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
        val token = intent?.getStringExtra(ScreenRecognitionContract.EXTRA_SESSION_TOKEN)
        sessionToken = token
        val bitmap = ScreenCaptureSessionStore.take(token)
        if (bitmap == null || bitmap.isRecycled) {
            Toast.makeText(this, "未获取到屏幕截图，请重试", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        frozenBitmap = bitmap
        val blurredWp = ScreenCaptureSessionStore.getBlurredWallpaper()
        if (blurredWp != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        } else {
            // Fallback when system_server has not reloaded PortalSystemModule yet:
            // constant blur radius matching drag-share (never changes during lift).
            window.addFlags(
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER or
                    WindowManager.LayoutParams.FLAG_BLUR_BEHIND,
            )
            window.attributes = window.attributes.apply {
                blurBehindRadius = 90
            }
        }
        packageProbe = AndroidSmartPackageProbe(applicationContext)
        smartRules = SmartRuleStore.get(applicationContext)

        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))

        val dm = resources.displayMetrics
        safeTopPx = resolveSystemBarHeight("status_bar_height", (dm.density * 36f).toInt())
        safeBottomPx = bitmap.height - resolveSystemBarHeight("navigation_bar_height", (dm.density * 24f).toInt())

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }
        rootView = root
        val backCb = OnBackInvokedCallback { dismissWithFadeOut() }
        backInvokedCallback = backCb
        onBackInvokedDispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            backCb,
        )
        canvasView = ScreenRecCanvasView(this).apply {
            setStatusBarHeight(safeTopPx)
            setBlurredWallpaper(blurredWp)
            setOuterBlurEnabled(HyperPortalPreferences.getScreenRecOuterBlurEnabled(this@ScreenRecognitionActivity))
            setScreenshot(bitmap)
            setRecognizing(true)
            startLaunchExpandAnimation()
            listener = object : ScreenRecCanvasView.Listener {
                override fun onSelectionStarted() {
                    activeImageRect = null
                    activeImageIndex = -1
                    activeMenuScreenRect = null
                    menuOverlay.onSelectionGestureStart()
                }

                override fun onSelectionChanged(selectedText: String, screenAnchor: RectF?, allSelected: Boolean) {
                    activeImageRect = null
                    activeImageIndex = -1
                    activeMenuScreenRect = null
                    lastAnchor = screenAnchor
                    menuOverlay.setImageSelectionActive(false)
                    menuOverlay.setTextSelectionActive(selectedText.isNotEmpty())
                    val match = resolveSmartMatch(selectedText)
                    menuOverlay.showTextMenu(selectedText, screenAnchor, allSelected, match)
                }

                override fun onQrTapped(hit: QrCodeScanner.QrHit, screenRect: RectF) {
                    activeImageRect = null
                    activeImageIndex = -1
                    activeMenuScreenRect = null
                    activeQrHit = hit
                    menuOverlay.setImageSelectionActive(false)
                    menuOverlay.setTextSelectionActive(false)
                    menuOverlay.showQrCard(hit)
                }

                override fun onImageTapped(imageIndex: Int, imageRect: RectF, screenRect: RectF) {
                    activeQrHit = null
                    activeImageIndex = imageIndex
                    activeImageRect = imageRect
                    activeMenuScreenRect = screenRect
                    val origIdx = detectedImageOrigIndices.getOrNull(imageIndex)
                    val token = sessionToken
                    if (origIdx != null && !token.isNullOrEmpty()) {
                        val meta = liveMetas[origIdx]
                        if (meta != null && meta.status == ScreenCaptureSessionStore.LiveStatus.PENDING &&
                            originalImages[origIdx]?.isLivePhoto != true && meta.mp4Urls.isNotEmpty()
                        ) {
                            LivePhotoDownloadManager.enqueue(applicationContext, token, meta, highPriority = true)
                        }
                    }
                    menuOverlay.setTextSelectionActive(false)
                    menuOverlay.setImageSelectionActive(true)
                    menuOverlay.showImageMenu(screenRect)
                }

                override fun onCropChanged(imageRect: RectF?, screenRect: RectF?, matchedImageIndex: Int) {
                    activeImageRect = null
                    activeImageIndex = matchedImageIndex
                    activeMenuScreenRect = screenRect
                    menuOverlay.showCropMenu(screenRect)
                }

                override fun onBlankTap() {
                    activeImageRect = null
                    activeImageIndex = -1
                    activeMenuScreenRect = null
                    menuOverlay.setImageSelectionActive(false)
                    menuOverlay.setTextSelectionActive(false)
                    menuOverlay.hideAllFloating()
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
            if (bars.top > 0) {
                safeTopPx = bars.top
                canvasView.setStatusBarHeight(bars.top)
            }
            frozenBitmap?.let { bmp ->
                safeBottomPx = bmp.height - bars.bottom.coerceAtLeast(0)
            }
            menuOverlay.applySafeInsets(bars.top, bars.bottom)
            canvasView.setMaxLiftOffset(bars.bottom + resources.displayMetrics.density * 78f)
            insets
        }
        setContentView(root)
        root.requestApplyInsets()
        root.post {
            applyStatusBarAppearance(bitmap)
            if (HyperPortalPreferences.getScreenRecTriggerHaptic(this)) {
                root.performHapticFeedback(
                    HapticFeedbackConstants.CONFIRM,
                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING,
                )
            }
        }
        menuOverlay.playDockEnterAnimation()

        startRecognition(bitmap)
    }

    private fun startRecognition(bitmap: Bitmap) {
        ocrEnabled = HyperPortalPreferences.getScreenRecOcrEnabled(this)
        menuOverlay.setStatus(if (ocrEnabled) "识屏中…" else "提取中…")

        // Stage 1b: Observe instant zero-network Live Photo metadata (lights up "实况" immediately).
        ScreenCaptureSessionStore.observeLivePhotoMeta(sessionToken) { meta ->
            if (isDestroyed || isFinishing) return@observeLivePhotoMeta
            liveMetas[meta.index] = meta
            refreshImageBadges()
            val token = sessionToken
            if (!autoPrefetchedLive && !token.isNullOrEmpty() && !meta.hasLocalMp4 &&
                meta.status == ScreenCaptureSessionStore.LiveStatus.PENDING && meta.mp4Urls.isNotEmpty()
            ) {
                autoPrefetchedLive = true
                LivePhotoDownloadManager.enqueue(applicationContext, token, meta, highPriority = false)
            }
        }

        // Stage 1c: Observe background-resolved original images & animated GIFs/WebPs.
        ScreenCaptureSessionStore.observeOriginalImages(sessionToken) { orig ->
            if (isDestroyed || isFinishing) return@observeOriginalImages
            if (shouldKeepExistingOriginal(originalImages[orig.index], orig)) return@observeOriginalImages
            originalImages[orig.index] = orig
            refreshImageBadges()
        }

        // Stage 1 (Flyme-style View-tree fast path): render real View text & strict-filtered image boxes immediately.
        ScreenCaptureSessionStore.observeViewSnapshot(sessionToken) { snapshot ->
            if (isDestroyed || isFinishing) return@observeViewSnapshot
            bgExecutor.execute {
                val filteredLines = snapshot.textLines.filter { line ->
                    line.bounds.centerY > safeTopPx && line.bounds.centerY < safeBottomPx &&
                        hasVisibleTextContrast(bitmap, line.bounds)
                }
                val doc = ScreenRecDocument.buildFromViewLines(filteredLines) { text ->
                    SmartActionMatcher.matchLinksAndRulesOnly(text, smartRules, packageProbe)
                }
                val filteredPairs = snapshot.imageRects.mapIndexedNotNull { idx, r ->
                    if (r.centerY > safeTopPx && r.centerY < safeBottomPx) {
                        idx to RectF(r.left, r.top, r.right, r.bottom)
                    } else {
                        null
                    }
                }
                val imgs = filteredPairs.map { it.second }
                val origIndices = filteredPairs.map { it.first }
                mainHandler.post {
                    if (isDestroyed || isFinishing) return@post
                    viewSnapReceived = true
                    viewDoc = doc
                    val merged = if (ocrFinished) {
                        ScreenRecDocument.mergeViewAndOcr(viewDoc, ocrDoc)
                    } else {
                        doc
                    }
                    PortalLog.i(
                        TAG,
                        "stage1 view=${doc.lines.size} imgs=${imgs.size} ocrDone=$ocrFinished merged=${merged.lines.size}",
                    )
                    if (!canvasView.hasSelection() && merged.lines.isNotEmpty()) {
                        ocrLineCount = merged.lines.size
                        activeDoc = merged
                        canvasView.setDocument(merged)
                        menuOverlay.setScreenSmartSuggestions(extractScreenSmartSuggestions(merged))
                        triggerNerEnrichment(merged)
                    } else if (ocrLineCount == 0 && merged.lines.isNotEmpty()) {
                        ocrLineCount = merged.lines.size
                        activeDoc = merged
                        menuOverlay.setScreenSmartSuggestions(extractScreenSmartSuggestions(merged))
                        triggerNerEnrichment(merged)
                    }
                    if (imgs.isNotEmpty()) {
                        imgCount = imgs.size
                        detectedImageOrigIndices = origIndices
                        canvasView.setDetectedImages(imgs)
                        refreshImageBadges()
                    }
                    // Dismiss scan aurora immediately once real View content is ready (Flyme instant feel).
                    if (doc.lines.isNotEmpty() || imgs.isNotEmpty()) {
                        canvasView.setRecognizing(false)
                    }
                    if (!ocrEnabled && !ocrFinished) {
                        ocrSkipDoneRunnable?.let { mainHandler.removeCallbacks(it) }
                        ocrSkipDoneRunnable = null
                        ocrFinished = true
                    }
                    updateRecognitionDoneState()
                }
            }
        }

        // Stage 2: Parallel AICR V2 OCR (downsampled to <= 1920px long edge, coords mapped back 1:1)
        if (!ocrEnabled) {
            PortalLog.i(TAG, "stage2 OCR disabled; View-only mode")
            val doneTask = Runnable {
                ocrSkipDoneRunnable = null
                if (isDestroyed || isFinishing || ocrFinished) return@Runnable
                ocrFinished = true
                updateRecognitionDoneState()
            }
            ocrSkipDoneRunnable = doneTask
            mainHandler.postDelayed(doneTask, 350L)
        } else {
            ocrRequest = AicrOcrClient.recognizeForScreenRec(
                applicationContext,
                bitmap,
                ScreenRecognitionContract.OCR_MAX_EDGE_PX,
            ) { result, error ->
                if (isDestroyed || isFinishing) return@recognizeForScreenRec
                ocrFinished = true
                bgExecutor.execute {
                    val builtOcrDoc = if (result != null && result.lines.isNotEmpty()) {
                        val fullDoc = ScreenRecDocument.buildFromOcr(result) { text ->
                            SmartActionMatcher.matchLinksAndRulesOnly(text, smartRules, packageProbe)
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
                        val filteredEntities = fullDoc.entities.filter { entity ->
                            entity.bounds.centerY > safeTopPx && entity.bounds.centerY < safeBottomPx
                        }
                        ScreenRecDocument(filteredLines, filteredEntities)
                    } else {
                        if (error != null) {
                            PortalLog.i(TAG, "OCR returned no text or error: ${error.message}")
                        }
                        ScreenRecDocument.empty()
                    }
                    mainHandler.post {
                        if (isDestroyed || isFinishing) return@post
                        ocrDoc = builtOcrDoc
                        val mergedDoc = ScreenRecDocument.mergeViewAndOcr(viewDoc, ocrDoc)
                        PortalLog.i(
                            TAG,
                            "stage2 view=${viewDoc.lines.size} ocr=${ocrDoc.lines.size} merged=${mergedDoc.lines.size}",
                        )
                        // Never clobber an active Stage-1 user selection mid-swipe.
                        if (!canvasView.hasSelection() && (mergedDoc.lines.isNotEmpty() || !viewSnapReceived)) {
                            ocrLineCount = mergedDoc.lines.size
                            activeDoc = mergedDoc
                            canvasView.setDocument(mergedDoc)
                            menuOverlay.setScreenSmartSuggestions(extractScreenSmartSuggestions(mergedDoc))
                            triggerNerEnrichment(mergedDoc)
                        } else if (ocrLineCount == 0) {
                            ocrLineCount = mergedDoc.lines.size
                            activeDoc = mergedDoc
                            menuOverlay.setScreenSmartSuggestions(extractScreenSmartSuggestions(mergedDoc))
                            triggerNerEnrichment(mergedDoc)
                        }
                        updateRecognitionDoneState()
                    }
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

        // Stage 2c: Parallel on-device CVLM-DLA.mnn visual scene detection (zero APK bloat)
        cvlmRequest?.cancel()
        cvlmRequest = CvlmSceneDetector.detect(applicationContext, bitmap) { detections ->
            if (isDestroyed || isFinishing) return@detect
            val mapped = CvlmSceneDetector.toSmartSuggestions(detections)
            if (mapped != cvlmSuggestions) {
                cvlmSuggestions = mapped
                menuOverlay.setScreenSmartSuggestions(extractScreenSmartSuggestions(activeDoc))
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
            menuOverlay.setStatus(
                if (ocrEnabled) "未识别到文字，可点左下角框图" else "未识别到文字（OCR 已关闭），可点左下角框图",
            )
        } else {
            menuOverlay.setStatus(null)
        }
    }

    private fun resolveSystemBarHeight(name: String, fallback: Int): Int {
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else fallback
    }

    private fun triggerNerEnrichment(doc: ScreenRecDocument) {
        val inputText = ScreenRecDocument.buildNerInputText(doc.lines)
        if (inputText.isBlank() || inputText == lastNerInputText) {
            return
        }
        lastNerInputText = inputText
        nerRequest?.cancel()
        nerRequest = AicrNerClient.extractForScreenRecognition(
            applicationContext,
            inputText,
        ) { entities, error ->
            if (isDestroyed || isFinishing) return@extractForScreenRecognition
            if (error != null) {
                PortalLog.i(TAG, "NER unavailable/failed: ${error.message}")
                return@extractForScreenRecognition
            }
            bgExecutor.execute {
                val enriched = doc.withNerEntities(
                    entities ?: emptyList(),
                    nerSucceeded = true,
                ) { ner ->
                    SmartActionMatcher.matchNerEntity(ner.type, ner.text, smartRules, packageProbe)
                }
                if (enriched.entities == doc.entities) return@execute
                mainHandler.post {
                    if (isDestroyed || isFinishing || activeDoc !== doc) return@post
                    activeDoc = enriched
                    canvasView.updateDocumentEntities(enriched.entities)
                    menuOverlay.setScreenSmartSuggestions(extractScreenSmartSuggestions(enriched))
                }
            }
        }
    }

    private fun extractScreenSmartSuggestions(doc: ScreenRecDocument): List<SmartActionMatcher.MatchResult> {
        val out = ArrayList<SmartActionMatcher.MatchResult>()
        val seenUris = HashSet<String>()
        val seenLabels = HashSet<String>()
        for (visual in cvlmSuggestions) {
            val uriKey = "${visual.type}:${visual.targetUri ?: visual.label}"
            val labelKey = "${visual.type}:${visual.label}"
            if (seenUris.add(uriKey) && seenLabels.add(labelKey)) {
                out.add(visual)
                if (out.size >= 4) return out
            }
        }
        val candidates = doc.entities
            .filter { e -> e.matchResult != null && e.bounds.centerY > safeTopPx && e.bounds.centerY < safeBottomPx }
            .sortedBy { e ->
                when (e.matchResult?.scenario) {
                    "question" -> -1
                    "schedule" -> 0
                    "app_link" -> 1
                    "url" -> 2
                    "express" -> 3
                    "train" -> 4
                    "flight" -> 5
                    "phone" -> 6
                    "email" -> 7
                    "address" -> 8
                    else -> 9
                }
            }
        for (e in candidates) {
            val m = e.matchResult ?: continue
            val uriKey = "${m.type}:${m.targetUri ?: m.label}"
            val labelKey = "${m.type}:${m.label}"
            if (seenUris.add(uriKey) && seenLabels.add(labelKey)) {
                out.add(m)
                if (out.size >= 4) break
            }
        }
        return out
    }

    private fun resolveSmartMatch(selectedText: String): SmartActionMatcher.MatchResult? {
        val trimmed = selectedText.trim()
        if (trimmed.length < 3) return null
        canvasView.getMatchingEntityForSelection()?.let { return it.result }
        return try {
            SmartActionMatcher.matchLinksAndRulesOnly(trimmed, smartRules, packageProbe)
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
            dismissWithFadeOut()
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

        override fun onDockAskAi() {
            val target = frozenBitmap?.takeIf { !it.isRecycled }?.copy(Bitmap.Config.ARGB_8888, false)
                ?: return
            ScreenRecActionExecutor.askXiaoAiImage(this@ScreenRecognitionActivity, target)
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
            val appCtx = applicationContext
            val fallbackText = canvasView.getSelectedText().ifBlank { canvasView.getAllRecognizedText() }
            finish()
            Handler(Looper.getMainLooper()).postDelayed({
                ScreenRecActionExecutor.launchFullScreenTranslate(appCtx) {
                    if (fallbackText.isNotBlank()) {
                        ScreenRecActionExecutor.translateText(appCtx, fallbackText)
                    } else {
                        Toast.makeText(appCtx, "未找到全屏翻译入口", Toast.LENGTH_SHORT).show()
                    }
                }
            }, 180L)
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
            ScreenRecActionExecutor.translateText(
                this@ScreenRecognitionActivity,
                canvasView.getSelectedText(),
                anchorX = lastAnchor?.centerX()?.toInt() ?: -1,
                anchorY = lastAnchor?.centerY()?.toInt() ?: -1,
            )
        }

        override fun onAskAiText() {
            val text = canvasView.getSelectedText()
            if (text.isNotBlank()) {
                ScreenRecActionExecutor.askXiaoAiText(this@ScreenRecognitionActivity, text)
            }
        }

        override fun onSmartAction(match: SmartActionMatcher.MatchResult) {
            when (match.targetUri) {
                "screenrec://visual/question" -> {
                    val allText = canvasView.getAllRecognizedText().trim()
                    if (allText.isNotBlank() && ScreenRecActionExecutor.isAskXiaoAiAvailable(this@ScreenRecognitionActivity)) {
                        ScreenRecActionExecutor.askXiaoAiText(
                            this@ScreenRecognitionActivity,
                            "请解答以下题目：\n" + allText.take(1200),
                        )
                    } else {
                        onDockAskAi()
                    }
                }
                "screenrec://visual/translate" -> onDockTranslate()
                "screenrec://visual/scheduler",
                "screenrec://visual/receipt",
                -> onDockAskAi()
                "screenrec://visual/search" -> onDockVisualSearch()
                else -> ScreenRecActionExecutor.executeSmartMatch(this@ScreenRecognitionActivity, match)
            }
        }

        override fun onClearSelection() {
            canvasView.clearSelection()
        }

        override fun onSaveCrop() {
            withActiveImageReady { orig ->
                if (orig != null) {
                    ScreenRecActionExecutor.saveImageFileToGallery(
                        this@ScreenRecognitionActivity, orig.file, orig.mimeType, orig.isAnimated, orig.isLivePhoto)
                } else {
                    cropCurrent()?.let { ScreenRecActionExecutor.saveImageToGallery(this@ScreenRecognitionActivity, it) }
                }
            }
        }

        override fun onCopyCrop() {
            withActiveImageReady { orig ->
                if (orig != null) {
                    ScreenRecActionExecutor.copyImageFile(
                        this@ScreenRecognitionActivity, orig.file, orig.mimeType, orig.isAnimated, orig.isLivePhoto)
                } else {
                    cropCurrent()?.let { ScreenRecActionExecutor.copyImage(this@ScreenRecognitionActivity, it) }
                }
            }
        }

        override fun onShareCrop() {
            withActiveImageReady { orig ->
                if (orig != null) {
                    ScreenRecActionExecutor.shareImageFile(
                        this@ScreenRecognitionActivity, orig.file, orig.mimeType, orig.isLivePhoto)
                } else {
                    cropCurrent()?.let { ScreenRecActionExecutor.shareImage(this@ScreenRecognitionActivity, it) }
                }
            }
        }

        override fun onVisualSearchCrop() {
            val orig = resolveActiveOriginalImage()
            if (orig != null && !orig.isAnimated) {
                ScreenRecActionExecutor.visualSearchImageFile(
                    this@ScreenRecognitionActivity, orig.file, orig.mimeType)
            } else {
                cropCurrent()?.let { ScreenRecActionExecutor.visualSearchImage(this@ScreenRecognitionActivity, it) }
            }
        }

        override fun onAskAiCrop() {
            val orig = resolveActiveOriginalImage()
            if (orig != null && !orig.isAnimated) {
                ScreenRecActionExecutor.askXiaoAiImageFile(
                    this@ScreenRecognitionActivity, orig.file, orig.mimeType)
            } else {
                cropCurrent()?.let { ScreenRecActionExecutor.askXiaoAiImage(this@ScreenRecognitionActivity, it) }
            }
        }

        override fun onOcrCrop() {
            val targetBmp = decodeActiveOriginalForOcr() ?: cropCurrent() ?: return
            val anchorX = activeMenuScreenRect?.centerX()?.toInt() ?: (canvasView.width / 2)
            val anchorY = activeMenuScreenRect?.centerY()?.toInt() ?: (canvasView.height / 2)
            menuOverlay.setStatus("正在识别框内文字…")
            ScreenRecActionExecutor.ocrCropRegion(this@ScreenRecognitionActivity, targetBmp) { text, error ->
                if (isDestroyed || isFinishing) return@ocrCropRegion
                if (!text.isNullOrBlank()) {
                    menuOverlay.setStatus(null)
                    ScreenRecActionExecutor.openBigBang(
                        this@ScreenRecognitionActivity,
                        text,
                        anchorX,
                        anchorY,
                    )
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

    private fun withActiveImageReady(onReady: (ScreenCaptureSessionStore.OriginalImage?) -> Unit) {
        val existing = resolveActiveOriginalImage()
        if (existing?.isLivePhoto == true) {
            onReady(existing)
            return
        }
        val origIdx = detectedImageOrigIndices.getOrNull(activeImageIndex)
        val token = sessionToken
        val meta = origIdx?.let { liveMetas[it] }
        if (origIdx != null && !token.isNullOrEmpty() && meta != null &&
            meta.status == ScreenCaptureSessionStore.LiveStatus.PENDING && meta.mp4Urls.isNotEmpty()
        ) {
            Toast.makeText(this, "正在准备实况照片…", Toast.LENGTH_SHORT).show()
            LivePhotoDownloadManager.awaitOrDownload(applicationContext, token, origIdx) { resolved ->
                if (!isDestroyed && !isFinishing) {
                    onReady(resolved ?: resolveActiveOriginalImage())
                }
            }
            return
        }
        onReady(existing)
    }

    private fun refreshImageBadges() {
        if (detectedImageOrigIndices.isEmpty() || (originalImages.isEmpty() && liveMetas.isEmpty())) return
        val badges = HashMap<Int, Pair<String, Boolean>>()
        detectedImageOrigIndices.forEachIndexed { canvasIdx, origIdx ->
            val orig = originalImages[origIdx]
            val meta = liveMetas[origIdx]
            when {
                orig?.isLivePhoto == true -> badges[canvasIdx] = "实况" to true
                meta != null && meta.status != ScreenCaptureSessionStore.LiveStatus.DEMOTED -> badges[canvasIdx] = "实况" to true
                orig?.isAnimated == true -> {
                    val label = if (orig.mimeType.equals("image/gif", ignoreCase = true)) "GIF" else "动图"
                    badges[canvasIdx] = label to true
                }
                orig != null -> badges[canvasIdx] = "原图" to false
            }
        }
        canvasView.setImageBadges(badges)
    }

    private fun resolveActiveOriginalImage(): ScreenCaptureSessionStore.OriginalImage? {
        val origIdx = detectedImageOrigIndices.getOrNull(activeImageIndex) ?: return null
        return originalImages[origIdx]?.takeIf { it.file.isFile && it.file.length() > 0L }
    }

    private fun decodeActiveOriginalForOcr(): Bitmap? {
        val orig = resolveActiveOriginalImage() ?: return null
        if (orig.isAnimated || orig.width !in 1..4096 || orig.height !in 1..4096) return null
        return try {
            val maxEdge = maxOf(orig.width, orig.height)
            var sampleSize = 1
            while (maxEdge / sampleSize > 2048) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(orig.file.absolutePath, opts)?.takeIf { !it.isRecycled }
        } catch (_: Throwable) {
            null
        }
    }

    private fun cropCurrent(): Bitmap? {
        val bmp = frozenBitmap ?: return null
        val rect = activeImageRect ?: canvasView.getCropImageRect() ?: return null
        return ScreenRecActionExecutor.cropBitmap(bmp, rect)
    }

    /** Rejects Stage-1 View text boxes occluded behind flat opaque top/bottom bars. */
    private fun hasVisibleTextContrast(bitmap: Bitmap, r: FRect): Boolean {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return true
        val l = r.left.toInt().coerceIn(0, bitmap.width - 1)
        val t = r.top.toInt().coerceIn(0, bitmap.height - 1)
        val rr = r.right.toInt().coerceIn(l, bitmap.width - 1)
        val b = r.bottom.toInt().coerceIn(t, bitmap.height - 1)
        val w = rr - l + 1
        val h = b - t + 1
        if (w <= 0 || h <= 0) return false
        val stepX = if (w <= 32) 1 else (w / 32).coerceAtLeast(1)
        val ys = intArrayOf(
            (t + (h * 0.30f).toInt()).coerceIn(t, b),
            (t + (h * 0.50f).toInt()).coerceIn(t, b),
            (t + (h * 0.70f).toInt()).coerceIn(t, b),
        )
        var minLum = 255
        var maxLum = 0
        for (y in ys) {
            var x = l
            while (x <= rr) {
                val c = bitmap.getPixel(x, y)
                val lum = (299 * Color.red(c) + 587 * Color.green(c) + 114 * Color.blue(c)) / 1000
                if (lum < minLum) minLum = lum
                if (lum > maxLum) maxLum = lum
                if (maxLum - minLum >= 12) return true
                x += stepX
            }
        }
        return false
    }

    private fun applyStatusBarAppearance(bitmap: Bitmap) {
        if (isDestroyed || isFinishing || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return
        try {
            val sampleY = (safeTopPx + 4).coerceIn(0, bitmap.height - 1)
            val samples = 12
            var sumLum = 0.0
            for (i in 0 until samples) {
                val x = ((i + 0.5f) * bitmap.width / samples).toInt().coerceIn(0, bitmap.width - 1)
                val c = bitmap.getPixel(x, sampleY)
                sumLum += 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
            }
            val isLightBg = (sumLum / samples) >= 150.0
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            window.insetsController?.setSystemBarsAppearance(if (isLightBg) mask else 0, mask)
        } catch (_: Throwable) {
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (isDismissing) return true
        return super.dispatchTouchEvent(ev)
    }

    private fun dismissWithFadeOut() {
        if (isDismissing || isFinishing || isDestroyed) return
        isDismissing = true
        ocrSkipDoneRunnable?.let { mainHandler.removeCallbacks(it) }
        ocrSkipDoneRunnable = null
        ocrRequest?.cancel()
        ocrRequest = null
        nerRequest?.cancel()
        nerRequest = null
        cvlmRequest?.cancel()
        cvlmRequest = null
        LivePhotoDownloadManager.cancelSession(sessionToken)
        // Clear fallback flags so fade-out reveals the live underlying app directly.
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER or
                WindowManager.LayoutParams.FLAG_BLUR_BEHIND,
        )
        val root = rootView
        if (root == null) {
            finish()
            return
        }
        root.animate().cancel()
        root.animate()
            .alpha(0f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator())
            .withLayer()
            .withEndAction {
                if (!isFinishing && !isDestroyed) {
                    finish()
                }
            }
            .start()
    }

    override fun finish() {
        super.finish()
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }

    override fun onDestroy() {
        super.onDestroy()
        rootView?.animate()?.cancel()
        backInvokedCallback?.let { cb ->
            try {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb)
            } catch (_: Throwable) {
            }
        }
        backInvokedCallback = null
        try {
            unregisterReceiver(screenOffReceiver)
        } catch (_: Throwable) {
        }
        ocrSkipDoneRunnable?.let { mainHandler.removeCallbacks(it) }
        ocrSkipDoneRunnable = null
        ocrRequest?.cancel()
        ocrRequest = null
        nerRequest?.cancel()
        nerRequest = null
        cvlmRequest?.cancel()
        cvlmRequest = null
        LivePhotoDownloadManager.cancelSession(sessionToken)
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
