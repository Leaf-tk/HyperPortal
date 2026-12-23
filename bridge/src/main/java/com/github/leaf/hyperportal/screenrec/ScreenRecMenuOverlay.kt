// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.content.Context
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.github.leaf.hyperportal.smart.SmartActionMatcher
import com.github.leaf.hyperportal.util.QrCodeScanner

/**
 * Independent Flyme-inspired overlay controls for full-screen recognition:
 * - Top safe-area bar: mode switch (划字 / 框图), status hint, select all, close.
 * - Floating capsule menu anchored near selection / crop box (with dynamic smart-entity chip).
 * - Bottom multi-segment text preview bar (live concatenated text + char count + clear).
 * - Compact QR result card when tapping an in-place QR badge.
 *
 * Intentionally decoupled from the existing HyperPortal drag-to-portal shelf.
 */
class ScreenRecMenuOverlay(context: Context) : FrameLayout(context) {

    interface Callbacks {
        fun onSwitchMode(mode: ScreenRecCanvasView.Mode)
        fun onToggleSelectAll()
        fun onClose()
        fun onCopyText()
        fun onBigBang()
        fun onSearchText()
        fun onShareText()
        fun onTranslateText()
        fun onSmartAction(match: SmartActionMatcher.MatchResult)
        fun onClearSelection()
        fun onSaveCrop()
        fun onCopyCrop()
        fun onShareCrop()
        fun onVisualSearchCrop()
        fun onOcrCrop()
        fun onQrOpen(hit: QrCodeScanner.QrHit)
        fun onQrCopy(hit: QrCodeScanner.QrHit)
        fun onQrShare(hit: QrCodeScanner.QrHit)
        fun onDismissQrCard()
    }

    var callbacks: Callbacks? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()

    private var insetTop = 0
    private var insetBottom = 0

    // Top bar
    private val topBar: LinearLayout
    private val tabText: TextView
    private val tabCrop: TextView
    private val statusLabel: TextView
    private val btnTopSelectAll: TextView

    // Floating menu group (smart chip + capsule)
    private val floatingGroup: LinearLayout
    private val smartChip: TextView
    private val menuScroll: HorizontalScrollView
    private val menuRow: LinearLayout

    // Bottom Flyme-style preview bar
    private val previewBar: LinearLayout
    private val previewText: TextView
    private val previewCount: TextView

    // QR card
    private val qrCard: LinearLayout
    private val qrContentView: TextView
    private val qrOpenBtn: TextView
    private var activeQrHit: QrCodeScanner.QrHit? = null
    private var activeSmartMatch: SmartActionMatcher.MatchResult? = null
    private var isAllSelected: Boolean = false
    private var currentMode: ScreenRecCanvasView.Mode = ScreenRecCanvasView.Mode.TEXT

    init {
        clipChildren = false
        clipToPadding = false

        // 1. Top safe-area bar
        topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        }
        val modeSwitch = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = pillBg(Color.argb(215, 22, 24, 32), dp(20f).toFloat(), Color.argb(42, 255, 255, 255))
            setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
        }
        tabText = createModeTab("划字") { callbacks?.onSwitchMode(ScreenRecCanvasView.Mode.TEXT) }
        tabCrop = createModeTab("框图") { callbacks?.onSwitchMode(ScreenRecCanvasView.Mode.CROP) }
        modeSwitch.addView(tabText)
        modeSwitch.addView(tabCrop)
        topBar.addView(modeSwitch)

        statusLabel = TextView(context).apply {
            setTextColor(Color.argb(225, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10f), 0, dp(6f), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = "识屏中…"
        }
        topBar.addView(statusLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        btnTopSelectAll = createTopPill("全选") { callbacks?.onToggleSelectAll() }
        topBar.addView(btnTopSelectAll)

        val closeBtn = createTopPill("关闭") { callbacks?.onClose() }
        val closeLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = dp(6f) }
        topBar.addView(closeBtn, closeLp)

        addView(
            topBar,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP),
        )

        // 2. Floating capsule menu
        floatingGroup = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = GONE
        }
        smartChip = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = pillBg(Color.argb(240, 38, 118, 255), dp(18f).toFloat(), Color.argb(65, 255, 255, 255))
            setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
            elevation = dp(8f).toFloat()
            visibility = GONE
            setOnClickListener { activeSmartMatch?.let { callbacks?.onSmartAction(it) } }
        }
        floatingGroup.addView(
            smartChip,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6f)
            },
        )

        menuRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
        }
        menuScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            background = pillBg(Color.argb(232, 24, 26, 34), dp(22f).toFloat(), Color.argb(46, 255, 255, 255))
            elevation = dp(10f).toFloat()
            addView(menuRow)
        }
        floatingGroup.addView(
            menuScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        addView(
            floatingGroup,
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START),
        )

        // 3. Bottom multi-segment preview bar (Flyme style)
        previewBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg(Color.argb(228, 20, 22, 30), dp(18f).toFloat(), Color.argb(42, 255, 255, 255))
            elevation = dp(10f).toFloat()
            setPadding(dp(14f), dp(10f), dp(10f), dp(10f))
            visibility = GONE
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        previewText = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        previewCount = TextView(context).apply {
            setTextColor(Color.argb(175, 220, 226, 240))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2f), 0, 0)
        }
        textCol.addView(previewText)
        textCol.addView(previewCount)
        previewBar.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val clearBtn = createTopPill("清空") { callbacks?.onClearSelection() }
        previewBar.addView(
            clearBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8f)
            },
        )
        addView(
            previewBar,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                leftMargin = dp(14f)
                rightMargin = dp(14f)
                bottomMargin = dp(14f)
            },
        )

        // 4. QR code popup card
        qrCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg(Color.argb(238, 22, 24, 34), dp(18f).toFloat(), Color.argb(56, 255, 255, 255))
            elevation = dp(12f).toFloat()
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            visibility = GONE
        }
        val qrTitle = TextView(context).apply {
            text = "已识别二维码"
            setTextColor(Color.argb(190, 200, 212, 236))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        qrContentView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4f), 0, dp(10f))
        }
        val qrActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        qrOpenBtn = createActionBtn("打开", true) { activeQrHit?.let { callbacks?.onQrOpen(it) } }
        qrActions.addView(qrOpenBtn)
        qrActions.addView(createActionBtn("复制", false) { activeQrHit?.let { callbacks?.onQrCopy(it) } })
        qrActions.addView(createActionBtn("分享", false) { activeQrHit?.let { callbacks?.onQrShare(it) } })
        qrActions.addView(createActionBtn("收起", false) { callbacks?.onDismissQrCard() })
        qrCard.addView(qrTitle)
        qrCard.addView(qrContentView)
        qrCard.addView(qrActions)
        addView(
            qrCard,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                leftMargin = dp(14f)
                rightMargin = dp(14f)
                bottomMargin = dp(14f)
            },
        )

        updateModeTabs(ScreenRecCanvasView.Mode.TEXT)
    }

    fun applySafeInsets(top: Int, bottom: Int) {
        insetTop = top
        insetBottom = bottom
        topBar.setPadding(dp(12f), top + dp(8f), dp(12f), dp(8f))
        (previewBar.layoutParams as LayoutParams).bottomMargin = bottom + dp(14f)
        (qrCard.layoutParams as LayoutParams).bottomMargin = bottom + dp(14f)
        requestLayout()
    }

    fun setStatus(message: String) {
        statusLabel.text = message
    }

    fun updateModeTabs(mode: ScreenRecCanvasView.Mode) {
        currentMode = mode
        val activeBg = pillBg(Color.argb(245, 56, 130, 246), dp(17f).toFloat(), Color.TRANSPARENT)
        tabText.background = if (mode == ScreenRecCanvasView.Mode.TEXT) activeBg else null
        tabCrop.background = if (mode == ScreenRecCanvasView.Mode.CROP) activeBg else null
        tabText.setTextColor(if (mode == ScreenRecCanvasView.Mode.TEXT) Color.WHITE else Color.argb(190, 255, 255, 255))
        tabCrop.setTextColor(if (mode == ScreenRecCanvasView.Mode.CROP) Color.WHITE else Color.argb(190, 255, 255, 255))
        btnTopSelectAll.visibility = if (mode == ScreenRecCanvasView.Mode.TEXT) VISIBLE else GONE
        if (mode == ScreenRecCanvasView.Mode.CROP) {
            previewBar.visibility = GONE
            qrCard.visibility = GONE
            smartChip.visibility = GONE
        }
    }

    fun showTextMenu(
        selectedText: String,
        anchor: RectF?,
        allSelected: Boolean,
        smartMatch: SmartActionMatcher.MatchResult?,
    ) {
        isAllSelected = allSelected
        btnTopSelectAll.text = if (allSelected) "全不选" else "全选"
        if (selectedText.isEmpty() || currentMode != ScreenRecCanvasView.Mode.TEXT) {
            floatingGroup.visibility = GONE
            previewBar.visibility = GONE
            smartChip.visibility = GONE
            activeSmartMatch = null
            return
        }
        qrCard.visibility = GONE
        activeSmartMatch = smartMatch
        if (smartMatch != null) {
            smartChip.text = smartMatch.label
            smartChip.visibility = VISIBLE
        } else {
            smartChip.visibility = GONE
        }
        populateRow(
            listOf(
                MenuItem("复制") { callbacks?.onCopyText() },
                MenuItem("分词") { callbacks?.onBigBang() },
                MenuItem(if (allSelected) "全不选" else "全选") { callbacks?.onToggleSelectAll() },
                MenuItem("搜索") { callbacks?.onSearchText() },
                MenuItem("分享") { callbacks?.onShareText() },
                MenuItem("翻译") { callbacks?.onTranslateText() },
            ),
        )
        previewText.text = selectedText
        previewCount.text = "已选 ${selectedText.length} 字 · 可继续滑动多段拼接"
        previewBar.visibility = VISIBLE
        positionFloatingGroup(anchor, reserveBottomBar = true)
    }

    fun showCropMenu(screenRect: RectF?) {
        if (screenRect == null || currentMode != ScreenRecCanvasView.Mode.CROP) {
            floatingGroup.visibility = GONE
            return
        }
        smartChip.visibility = GONE
        previewBar.visibility = GONE
        qrCard.visibility = GONE
        populateRow(
            listOf(
                MenuItem("保存") { callbacks?.onSaveCrop() },
                MenuItem("复制图片") { callbacks?.onCopyCrop() },
                MenuItem("分享") { callbacks?.onShareCrop() },
                MenuItem("识图") { callbacks?.onVisualSearchCrop() },
                MenuItem("识字") { callbacks?.onOcrCrop() },
            ),
        )
        positionFloatingGroup(screenRect, reserveBottomBar = false)
    }

    fun showQrCard(hit: QrCodeScanner.QrHit) {
        activeQrHit = hit
        qrContentView.text = hit.text
        qrOpenBtn.text = if (ScreenRecActionExecutor.isLikelyOpenableUri(hit.text)) "打开链接" else "搜索"
        floatingGroup.visibility = GONE
        previewBar.visibility = GONE
        qrCard.visibility = VISIBLE
    }

    fun hideQrCard() {
        activeQrHit = null
        qrCard.visibility = GONE
    }

    fun hideAllFloating() {
        floatingGroup.visibility = GONE
        previewBar.visibility = GONE
        qrCard.visibility = GONE
    }

    private data class MenuItem(val label: String, val onClick: () -> Unit)

    private fun populateRow(items: List<MenuItem>) {
        menuRow.removeAllViews()
        items.forEachIndexed { index, item ->
            val tv = TextView(context).apply {
                text = item.label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                setOnClickListener { item.onClick() }
            }
            menuRow.addView(tv)
            if (index != items.lastIndex) {
                val divider = View(context).apply {
                    setBackgroundColor(Color.argb(38, 255, 255, 255))
                }
                menuRow.addView(
                    divider,
                    LinearLayout.LayoutParams(dp(1f), dp(14f)),
                )
            }
        }
    }

    private fun positionFloatingGroup(anchor: RectF?, reserveBottomBar: Boolean) {
        floatingGroup.visibility = VISIBLE
        floatingGroup.post {
            val fw = floatingGroup.measuredWidth.takeIf { it > 0 } ?: dp(280f)
            val fh = floatingGroup.measuredHeight.takeIf { it > 0 } ?: dp(48f)
            val maxW = (width - dp(24f)).coerceAtLeast(1)
            val clampedW = fw.coerceAtMost(maxW)
            val centerX = anchor?.centerX() ?: (width * 0.5f)
            val targetX = (centerX - clampedW * 0.5f)
                .coerceIn(dp(12f).toFloat(), (width - clampedW - dp(12f)).coerceAtLeast(dp(12f)).toFloat())
            val minTop = insetTop + dp(58f)
            val maxBottom = height - insetBottom - (if (reserveBottomBar) dp(92f) else dp(24f))
            val targetY = if (anchor != null) {
                val above = anchor.top - fh - dp(12f)
                val below = anchor.bottom + dp(12f)
                when {
                    above >= minTop -> above
                    below + fh <= maxBottom -> below
                    else -> (maxBottom - fh).coerceAtLeast(minTop).toFloat()
                }
            } else {
                (maxBottom - fh).coerceAtLeast(minTop).toFloat()
            }
            floatingGroup.x = targetX
            floatingGroup.y = targetY
        }
    }

    private fun createModeTab(label: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(13f), dp(6f), dp(13f), dp(6f))
            setOnClickListener { onClick() }
        }

    private fun createTopPill(label: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = pillBg(Color.argb(215, 22, 24, 32), dp(18f).toFloat(), Color.argb(42, 255, 255, 255))
            setPadding(dp(13f), dp(7f), dp(13f), dp(7f))
            setOnClickListener { onClick() }
        }

    private fun createActionBtn(label: String, primary: Boolean, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = pillBg(
                if (primary) Color.argb(245, 56, 130, 246) else Color.argb(44, 255, 255, 255),
                dp(16f).toFloat(),
                Color.TRANSPARENT,
            )
            setPadding(dp(13f), dp(7f), dp(13f), dp(7f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dp(8f) }
            setOnClickListener { onClick() }
        }

    private fun pillBg(fill: Int, radiusPx: Float, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            if (stroke != Color.TRANSPARENT) {
                setStroke(dp(1f), stroke)
            }
        }
}
