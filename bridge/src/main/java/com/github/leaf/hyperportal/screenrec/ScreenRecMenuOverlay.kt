// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.content.Context
import android.content.res.Configuration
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.github.leaf.hyperportal.R
import com.github.leaf.hyperportal.smart.SmartActionMatcher
import com.github.leaf.hyperportal.util.QrCodeScanner

/**
 * ColorOS 17 + Flyme Aicy minimalist overlay controls for full-screen recognition:
 * - Idle TEXT mode: single top-right circular close (×) button + bottom floating pill dock
 *   (circular lasso toggle + [分词文本] [提取文字] [识图] [保存截图] [翻译]).
 * - Active text selection focus mode: hides dock, status pill, and preview bar — keeps ONLY
 *   the top-right circular (×) button + pure-icon floating action capsule (+ smart chip if matched).
 * - Circle-to-select (CROP) mode: hides top-right (×) and bottom dock — keeps ONLY a bottom-left
 *   [× 关闭圈选] pill + pure-icon floating action capsule once a circle/snap box is formed.
 */
class ScreenRecMenuOverlay(context: Context) : FrameLayout(context) {

    interface Callbacks {
        fun onSwitchMode(mode: ScreenRecCanvasView.Mode)
        fun onToggleSelectAll()
        fun onClose()
        fun onDockBigBang()
        fun onDockVisualSearch()
        fun onDockSaveScreenshot()
        fun onDockTranslate()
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

    private data class Palette(
        val isNight: Boolean,
        val surface: Int,
        val closeSurface: Int,
        val statusSurface: Int,
        val stroke: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val accent: Int,
        val accentText: Int,
        val secondaryBtnBg: Int,
    )

    private fun readPalette(): Palette {
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return if (isNight) {
            Palette(
                isNight = true,
                surface = Color.argb(236, 32, 36, 46),
                closeSurface = Color.argb(208, 36, 40, 51),
                statusSurface = Color.argb(214, 28, 32, 42),
                stroke = Color.argb(40, 255, 255, 255),
                textPrimary = Color.WHITE,
                textSecondary = Color.argb(186, 218, 224, 238),
                accent = Color.argb(255, 56, 130, 246),
                accentText = Color.WHITE,
                secondaryBtnBg = Color.argb(42, 255, 255, 255),
            )
        } else {
            Palette(
                isNight = false,
                surface = Color.argb(246, 255, 255, 255),
                closeSurface = Color.argb(242, 255, 255, 255),
                statusSurface = Color.argb(232, 255, 255, 255),
                stroke = Color.argb(26, 0, 0, 0),
                textPrimary = Color.argb(255, 24, 28, 36),
                textSecondary = Color.argb(255, 92, 100, 114),
                accent = Color.argb(255, 41, 121, 255),
                accentText = Color.WHITE,
                secondaryBtnBg = Color.argb(20, 0, 0, 0),
            )
        }
    }

    private var palette = readPalette()
    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()

    private var insetTop = 0
    private var insetBottom = 0

    // Top-right ONLY close button (hidden in circle-to-select mode)
    private val closeIconBtn: ImageView

    // Transient status pill above bottom dock
    private val statusPill: TextView

    // Bottom ColorOS 17 + Flyme floating pill dock
    private val bottomDockScroll: HorizontalScrollView
    private val bottomDockRow: LinearLayout
    private val dockCropBtn: ImageView
    private val dockPills = ArrayList<DockPill>()
    private val dockExtractLabel: TextView

    // Bottom-left "关闭圈选" pill (visible only in Mode.CROP)
    private val closeCirclePill: LinearLayout
    private val closeCircleIcon: ImageView
    private val closeCircleLabel: TextView

    // Floating pure-icon capsule menu group (smart chip + icon row)
    private val floatingGroup: LinearLayout
    private val smartChip: TextView
    private val menuScroll: HorizontalScrollView
    private val menuRow: LinearLayout

    // QR card
    private val qrCard: LinearLayout
    private val qrTitle: TextView
    private val qrContentView: TextView
    private val qrOpenBtn: TextView
    private val qrCopyBtn: TextView
    private val qrShareBtn: TextView
    private val qrCloseBtn: TextView

    private var activeQrHit: QrCodeScanner.QrHit? = null
    private var activeSmartMatch: SmartActionMatcher.MatchResult? = null
    private var isAllSelected: Boolean = false
    private var textSelectionActive: Boolean = false
    private var currentMode: ScreenRecCanvasView.Mode = ScreenRecCanvasView.Mode.TEXT
    private var lastStatusMessage: String? = "识屏中…"

    private data class DockPill(
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView,
    )

    init {
        clipChildren = false
        clipToPadding = false

        // 1. Single top-right circular close button
        closeIconBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_screenrec_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9f), dp(9f), dp(9f), dp(9f))
            elevation = dp(6f).toFloat()
            contentDescription = "关闭"
            tooltipText = "关闭"
            setOnClickListener { callbacks?.onClose() }
        }
        addView(
            closeIconBtn,
            LayoutParams(dp(40f), dp(40f), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(10f)
                rightMargin = dp(16f)
            },
        )

        // 2. Transient status pill right above bottom dock
        statusPill = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            elevation = dp(4f).toFloat()
            text = lastStatusMessage
        }
        addView(
            statusPill,
            LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply {
                bottomMargin = dp(68f)
            },
        )

        // 3. Bottom floating pill dock
        bottomDockRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(14f), dp(4f), dp(14f), dp(4f))
        }

        dockCropBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_screenrec_lasso)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9f), dp(9f), dp(9f), dp(9f))
            elevation = dp(6f).toFloat()
            contentDescription = "圈选"
            tooltipText = "圈选"
            setOnClickListener { callbacks?.onSwitchMode(ScreenRecCanvasView.Mode.CROP) }
        }
        bottomDockRow.addView(
            dockCropBtn,
            LinearLayout.LayoutParams(dp(42f), dp(42f)),
        )

        addDockPill(R.drawable.ic_screenrec_bigbang, "分词文本") { callbacks?.onDockBigBang() }
        dockExtractLabel = addDockPill(R.drawable.ic_screenrec_text, "提取文字") { callbacks?.onToggleSelectAll() }
        addDockPill(R.drawable.ic_screenrec_search_img, "识图") { callbacks?.onDockVisualSearch() }
        addDockPill(R.drawable.ic_screenrec_save, "保存截图") { callbacks?.onDockSaveScreenshot() }
        addDockPill(R.drawable.ic_screenrec_translate, "翻译") { callbacks?.onDockTranslate() }

        bottomDockScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(
                bottomDockRow,
                LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }
        addView(
            bottomDockScroll,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ).apply {
                bottomMargin = dp(10f)
            },
        )

        // 4. Bottom-left "关闭圈选" pill (visible only in Mode.CROP)
        closeCirclePill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), 0, dp(16f), 0)
            elevation = dp(6f).toFloat()
            visibility = GONE
            setOnClickListener { callbacks?.onSwitchMode(ScreenRecCanvasView.Mode.TEXT) }
        }
        closeCircleIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_screenrec_close)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        closeCircleLabel = TextView(context).apply {
            text = "关闭圈选"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        closeCirclePill.addView(closeCircleIcon, LinearLayout.LayoutParams(dp(16f), dp(16f)))
        closeCirclePill.addView(
            closeCircleLabel,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dp(6f) },
        )
        addView(
            closeCirclePill,
            LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(42f),
                Gravity.BOTTOM or Gravity.START,
            ).apply {
                leftMargin = dp(16f)
                bottomMargin = dp(14f)
            },
        )

        // 5. Floating pure-icon capsule menu
        floatingGroup = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = GONE
        }
        smartChip = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
            elevation = dp(8f).toFloat()
            visibility = GONE
            setOnClickListener { activeSmartMatch?.let { callbacks?.onSmartAction(it) } }
        }
        floatingGroup.addView(
            smartChip,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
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
            elevation = dp(10f).toFloat()
            addView(menuRow)
        }
        floatingGroup.addView(
            menuScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            floatingGroup,
            LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START,
            ),
        )

        // 6. QR code popup card
        qrCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            elevation = dp(12f).toFloat()
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            visibility = GONE
        }
        qrTitle = TextView(context).apply {
            text = "已识别二维码"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        qrContentView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4f), 0, dp(10f))
        }
        val qrActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        qrOpenBtn = createActionBtn("打开") { activeQrHit?.let { callbacks?.onQrOpen(it) } }
        qrCopyBtn = createActionBtn("复制") { activeQrHit?.let { callbacks?.onQrCopy(it) } }
        qrShareBtn = createActionBtn("分享") { activeQrHit?.let { callbacks?.onQrShare(it) } }
        qrCloseBtn = createActionBtn("收起") { callbacks?.onDismissQrCard() }
        qrActions.addView(qrOpenBtn)
        qrActions.addView(qrCopyBtn)
        qrActions.addView(qrShareBtn)
        qrActions.addView(qrCloseBtn)
        qrCard.addView(qrTitle)
        qrCard.addView(qrContentView)
        qrCard.addView(qrActions)
        addView(
            qrCard,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ).apply {
                leftMargin = dp(14f)
                rightMargin = dp(14f)
                bottomMargin = dp(14f)
            },
        )

        applyPalette()
        updateModeTabs(ScreenRecCanvasView.Mode.TEXT)
    }

    private fun addDockPill(iconRes: Int, title: String, onClick: () -> Unit): TextView {
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), 0, dp(14f), 0)
            elevation = dp(6f).toFloat()
            setOnClickListener { onClick() }
        }
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val label = TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 1
        }
        pill.addView(icon, LinearLayout.LayoutParams(dp(17f), dp(17f)))
        pill.addView(
            label,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(6f)
            },
        )
        bottomDockRow.addView(
            pill,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42f)).apply {
                leftMargin = dp(8f)
            },
        )
        dockPills.add(DockPill(pill, icon, label))
        return label
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        val next = readPalette()
        if (next != palette) {
            palette = next
            applyPalette()
            updateModeTabs(currentMode)
        }
    }

    private fun applyPalette() {
        val p = palette
        closeIconBtn.background = circleBg(p.closeSurface, p.stroke)
        closeIconBtn.setColorFilter(p.textPrimary)

        statusPill.background = pillBg(p.statusSurface, dp(16f).toFloat(), p.stroke)
        statusPill.setTextColor(p.textSecondary)

        for (pill in dockPills) {
            pill.container.background = pillBg(p.surface, dp(21f).toFloat(), p.stroke)
            pill.icon.setColorFilter(p.textPrimary)
            pill.label.setTextColor(p.textPrimary)
        }
        dockCropBtn.background = circleBg(p.surface, p.stroke)
        dockCropBtn.setColorFilter(p.textPrimary)

        closeCirclePill.background = pillBg(p.surface, dp(21f).toFloat(), p.stroke)
        closeCircleIcon.setColorFilter(p.textPrimary)
        closeCircleLabel.setTextColor(p.textPrimary)

        smartChip.background = pillBg(p.accent, dp(18f).toFloat(), Color.argb(55, 255, 255, 255))
        smartChip.setTextColor(p.accentText)

        menuScroll.background = pillBg(p.surface, dp(24f).toFloat(), p.stroke)

        qrCard.background = pillBg(p.surface, dp(18f).toFloat(), p.stroke)
        qrTitle.setTextColor(p.textSecondary)
        qrContentView.setTextColor(p.textPrimary)
        qrOpenBtn.background = pillBg(p.accent, dp(16f).toFloat(), Color.TRANSPARENT)
        qrOpenBtn.setTextColor(p.accentText)
        for (btn in listOf(qrCopyBtn, qrShareBtn, qrCloseBtn)) {
            btn.background = pillBg(p.secondaryBtnBg, dp(16f).toFloat(), Color.TRANSPARENT)
            btn.setTextColor(p.textPrimary)
        }
    }

    fun applySafeInsets(top: Int, bottom: Int) {
        insetTop = top
        insetBottom = bottom
        (closeIconBtn.layoutParams as LayoutParams).topMargin = top + dp(10f)
        (bottomDockScroll.layoutParams as LayoutParams).bottomMargin = bottom + dp(10f)
        (closeCirclePill.layoutParams as LayoutParams).bottomMargin = bottom + dp(14f)
        (statusPill.layoutParams as LayoutParams).bottomMargin = bottom + dp(68f)
        (qrCard.layoutParams as LayoutParams).bottomMargin = bottom + dp(14f)
        requestLayout()
    }

    fun setStatus(message: String?) {
        lastStatusMessage = message
        updateChromeVisibility()
    }

    fun setTextSelectionActive(active: Boolean) {
        if (textSelectionActive == active) return
        textSelectionActive = active
        updateChromeVisibility()
    }

    fun updateModeTabs(mode: ScreenRecCanvasView.Mode) {
        currentMode = mode
        if (mode == ScreenRecCanvasView.Mode.CROP) {
            textSelectionActive = false
            qrCard.visibility = GONE
            smartChip.visibility = GONE
            floatingGroup.visibility = GONE
        }
        updateChromeVisibility()
    }

    fun showTextMenu(
        selectedText: String,
        anchor: RectF?,
        allSelected: Boolean,
        smartMatch: SmartActionMatcher.MatchResult?,
    ) {
        isAllSelected = allSelected
        dockExtractLabel.text = if (allSelected) "取消全选" else "提取文字"
        if (selectedText.isEmpty() || currentMode != ScreenRecCanvasView.Mode.TEXT) {
            floatingGroup.visibility = GONE
            smartChip.visibility = GONE
            activeSmartMatch = null
            textSelectionActive = false
            updateChromeVisibility()
            return
        }
        textSelectionActive = true
        qrCard.visibility = GONE
        activeSmartMatch = smartMatch
        if (smartMatch != null) {
            smartChip.text = smartMatch.label
            smartChip.visibility = VISIBLE
        } else {
            smartChip.visibility = GONE
        }
        populateIconRow(
            listOf(
                IconMenuItem(R.drawable.ic_screenrec_copy, "复制") { callbacks?.onCopyText() },
                IconMenuItem(R.drawable.ic_screenrec_bigbang, "分词") { callbacks?.onBigBang() },
                IconMenuItem(
                    R.drawable.ic_screenrec_select_all,
                    if (allSelected) "取消全选" else "全选",
                    tintedAccent = allSelected,
                ) { callbacks?.onToggleSelectAll() },
                IconMenuItem(R.drawable.ic_screenrec_translate, "翻译") { callbacks?.onTranslateText() },
                IconMenuItem(R.drawable.ic_screenrec_search_img, "搜索") { callbacks?.onSearchText() },
                IconMenuItem(R.drawable.ic_screenrec_share, "分享") { callbacks?.onShareText() },
            ),
        )
        updateChromeVisibility()
        positionFloatingGroup(anchor, preferBelow = false)
    }

    /** Shows the pure-icon action capsule for either a tapped image or a circled crop box. */
    fun showImageMenu(screenRect: RectF?) {
        if (screenRect == null) {
            floatingGroup.visibility = GONE
            updateChromeVisibility()
            return
        }
        smartChip.visibility = GONE
        qrCard.visibility = GONE
        populateIconRow(
            listOf(
                IconMenuItem(R.drawable.ic_screenrec_save, "保存") { callbacks?.onSaveCrop() },
                IconMenuItem(R.drawable.ic_screenrec_copy, "复制图片") { callbacks?.onCopyCrop() },
                IconMenuItem(R.drawable.ic_screenrec_text, "提取文字") { callbacks?.onOcrCrop() },
                IconMenuItem(R.drawable.ic_screenrec_search_img, "识图") { callbacks?.onVisualSearchCrop() },
                IconMenuItem(R.drawable.ic_screenrec_share, "分享") { callbacks?.onShareCrop() },
            ),
        )
        updateChromeVisibility()
        positionFloatingGroup(screenRect, preferBelow = (currentMode == ScreenRecCanvasView.Mode.CROP))
    }

    fun showCropMenu(screenRect: RectF?) {
        if (currentMode != ScreenRecCanvasView.Mode.CROP) {
            floatingGroup.visibility = GONE
            updateChromeVisibility()
            return
        }
        showImageMenu(screenRect)
    }

    fun showQrCard(hit: QrCodeScanner.QrHit) {
        activeQrHit = hit
        qrContentView.text = hit.text
        qrOpenBtn.text = if (ScreenRecActionExecutor.isLikelyOpenableUri(hit.text)) "打开链接" else "搜索"
        floatingGroup.visibility = GONE
        qrCard.visibility = VISIBLE
        updateChromeVisibility()
    }

    fun hideQrCard() {
        activeQrHit = null
        qrCard.visibility = GONE
        updateChromeVisibility()
    }

    fun hideFloatingMenu() {
        floatingGroup.visibility = GONE
        smartChip.visibility = GONE
        updateChromeVisibility()
    }

    fun hideAllFloating() {
        floatingGroup.visibility = GONE
        smartChip.visibility = GONE
        qrCard.visibility = GONE
        textSelectionActive = false
        updateChromeVisibility()
    }

    private fun updateChromeVisibility() {
        val inCrop = currentMode == ScreenRecCanvasView.Mode.CROP
        closeIconBtn.visibility = if (inCrop) GONE else VISIBLE
        closeCirclePill.visibility = if (inCrop) VISIBLE else GONE

        val hideDock = inCrop || textSelectionActive || qrCard.visibility == VISIBLE
        bottomDockScroll.visibility = if (hideDock) GONE else VISIBLE

        val msg = lastStatusMessage
        if (hideDock || msg.isNullOrBlank()) {
            statusPill.visibility = GONE
        } else {
            statusPill.text = msg
            statusPill.visibility = VISIBLE
        }
    }

    private data class IconMenuItem(
        val iconRes: Int,
        val description: String,
        val tintedAccent: Boolean = false,
        val onClick: () -> Unit,
    )

    private fun populateIconRow(items: List<IconMenuItem>) {
        val p = palette
        menuRow.removeAllViews()
        for (item in items) {
            val btn = ImageView(context).apply {
                setImageResource(item.iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
                setColorFilter(if (item.tintedAccent) p.accent else p.textPrimary)
                contentDescription = item.description
                tooltipText = item.description
                setOnClickListener { item.onClick() }
            }
            menuRow.addView(btn, LinearLayout.LayoutParams(dp(44f), dp(40f)))
        }
    }

    private fun positionFloatingGroup(anchor: RectF?, preferBelow: Boolean) {
        floatingGroup.visibility = VISIBLE
        floatingGroup.post {
            val fw = floatingGroup.measuredWidth.takeIf { it > 0 } ?: dp(264f)
            val fh = floatingGroup.measuredHeight.takeIf { it > 0 } ?: dp(48f)
            val maxW = (width - dp(24f)).coerceAtLeast(1)
            val clampedW = fw.coerceAtMost(maxW)
            val centerX = anchor?.centerX() ?: (width * 0.5f)
            val targetX = (centerX - clampedW * 0.5f)
                .coerceIn(dp(12f).toFloat(), (width - clampedW - dp(12f)).coerceAtLeast(dp(12f)).toFloat())
            val minTop = insetTop + dp(56f)
            val maxBottom = height - insetBottom - dp(68f)
            val targetY = if (anchor != null) {
                val above = anchor.top - fh - dp(12f)
                val below = anchor.bottom + dp(12f)
                if (preferBelow) {
                    when {
                        below + fh <= maxBottom -> below
                        above >= minTop -> above
                        else -> (maxBottom - fh).coerceAtLeast(minTop).toFloat()
                    }
                } else {
                    when {
                        above >= minTop -> above
                        below + fh <= maxBottom -> below
                        else -> (maxBottom - fh).coerceAtLeast(minTop).toFloat()
                    }
                }
            } else {
                (maxBottom - fh).coerceAtLeast(minTop).toFloat()
            }
            floatingGroup.x = targetX
            floatingGroup.y = targetY
        }
    }

    private fun createActionBtn(label: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(13f), dp(7f), dp(13f), dp(7f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dp(8f) }
            setOnClickListener { onClick() }
        }

    private fun circleBg(fill: Int, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            if (stroke != Color.TRANSPARENT) {
                setStroke(dp(1f), stroke)
            }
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
