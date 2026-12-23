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
 * Minimalist ColorOS 17 + Flyme Aicy overlay controls for full-screen recognition:
 * - Top-right ONLY: single circular close (×) icon button.
 * - Bottom floating pill dock: circular crop toggle + [分词文本] [提取文字] [识图] [保存截图] [翻译].
 * - Transient status pill above bottom dock (hidden automatically once recognition finishes).
 * - Context-sensitive swap to Flyme multi-segment text preview bar when text is selected,
 *   or QR result card when a QR badge is tapped.
 * - Floating capsule anchored near selected text / tapped image / crop box.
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
        val divider: Int,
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
                surface = Color.argb(235, 32, 36, 46),
                closeSurface = Color.argb(204, 36, 40, 51),
                statusSurface = Color.argb(214, 28, 32, 42),
                stroke = Color.argb(40, 255, 255, 255),
                textPrimary = Color.WHITE,
                textSecondary = Color.argb(186, 218, 224, 238),
                divider = Color.argb(38, 255, 255, 255),
                accent = Color.argb(255, 56, 130, 246),
                accentText = Color.WHITE,
                secondaryBtnBg = Color.argb(42, 255, 255, 255),
            )
        } else {
            Palette(
                isNight = false,
                surface = Color.argb(245, 255, 255, 255),
                closeSurface = Color.argb(242, 255, 255, 255),
                statusSurface = Color.argb(232, 255, 255, 255),
                stroke = Color.argb(26, 0, 0, 0),
                textPrimary = Color.argb(255, 24, 28, 36),
                textSecondary = Color.argb(255, 92, 100, 114),
                divider = Color.argb(26, 0, 0, 0),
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

    // Top-right ONLY close button
    private val closeIconBtn: ImageView

    // Transient status pill above bottom dock
    private val statusPill: TextView

    // Bottom ColorOS 17 + Flyme floating pill dock
    private val bottomDockScroll: HorizontalScrollView
    private val bottomDockRow: LinearLayout
    private val dockCropBtn: ImageView
    private val dockPills = ArrayList<DockPill>()
    private val dockExtractLabel: TextView

    // Floating menu group (smart chip + capsule)
    private val floatingGroup: LinearLayout
    private val smartChip: TextView
    private val menuScroll: HorizontalScrollView
    private val menuRow: LinearLayout

    // Bottom Flyme-style multi-segment preview bar
    private val previewBar: LinearLayout
    private val previewText: TextView
    private val previewCount: TextView
    private val clearBtn: TextView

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
    private var currentMode: ScreenRecCanvasView.Mode = ScreenRecCanvasView.Mode.TEXT

    private data class DockPill(
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView,
    )

    init {
        clipChildren = false
        clipToPadding = false

        // 1. Single top-right circular close button (ColorOS 17 reference)
        closeIconBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_screenrec_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9f), dp(9f), dp(9f), dp(9f))
            elevation = dp(6f).toFloat()
            contentDescription = "关闭"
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
            text = "识屏中…"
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
            setImageResource(R.drawable.ic_screenrec_crop)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            elevation = dp(6f).toFloat()
            contentDescription = "框图"
            setOnClickListener {
                val target = if (currentMode == ScreenRecCanvasView.Mode.CROP) {
                    ScreenRecCanvasView.Mode.TEXT
                } else {
                    ScreenRecCanvasView.Mode.CROP
                }
                callbacks?.onSwitchMode(target)
            }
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

        // 4. Floating capsule menu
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

        // 5. Bottom multi-segment preview bar (Flyme style)
        previewBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            elevation = dp(10f).toFloat()
            setPadding(dp(14f), dp(10f), dp(10f), dp(10f))
            visibility = GONE
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        previewText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        previewCount = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2f), 0, 0)
        }
        textCol.addView(previewText)
        textCol.addView(previewCount)
        previewBar.addView(
            textCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        clearBtn = TextView(context).apply {
            text = "清空"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(13f), dp(7f), dp(13f), dp(7f))
            setOnClickListener { callbacks?.onClearSelection() }
        }
        previewBar.addView(
            clearBtn,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(8f)
            },
        )
        addView(
            previewBar,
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
        styleCropToggle()

        smartChip.background = pillBg(p.accent, dp(18f).toFloat(), Color.argb(55, 255, 255, 255))
        smartChip.setTextColor(p.accentText)

        menuScroll.background = pillBg(p.surface, dp(22f).toFloat(), p.stroke)

        previewBar.background = pillBg(p.surface, dp(18f).toFloat(), p.stroke)
        previewText.setTextColor(p.textPrimary)
        previewCount.setTextColor(p.textSecondary)
        clearBtn.background = pillBg(p.secondaryBtnBg, dp(16f).toFloat(), Color.TRANSPARENT)
        clearBtn.setTextColor(p.textPrimary)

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

    private fun styleCropToggle() {
        val p = palette
        if (currentMode == ScreenRecCanvasView.Mode.CROP) {
            dockCropBtn.background = circleBg(p.accent, Color.TRANSPARENT)
            dockCropBtn.setColorFilter(p.accentText)
        } else {
            dockCropBtn.background = circleBg(p.surface, p.stroke)
            dockCropBtn.setColorFilter(p.textPrimary)
        }
    }

    fun applySafeInsets(top: Int, bottom: Int) {
        insetTop = top
        insetBottom = bottom
        (closeIconBtn.layoutParams as LayoutParams).topMargin = top + dp(10f)
        (bottomDockScroll.layoutParams as LayoutParams).bottomMargin = bottom + dp(10f)
        (statusPill.layoutParams as LayoutParams).bottomMargin = bottom + dp(68f)
        (previewBar.layoutParams as LayoutParams).bottomMargin = bottom + dp(14f)
        (qrCard.layoutParams as LayoutParams).bottomMargin = bottom + dp(14f)
        requestLayout()
    }

    fun setStatus(message: String?) {
        if (message.isNullOrBlank()) {
            statusPill.visibility = GONE
        } else {
            statusPill.text = message
            statusPill.visibility = VISIBLE
        }
    }

    fun updateModeTabs(mode: ScreenRecCanvasView.Mode) {
        currentMode = mode
        styleCropToggle()
        if (mode == ScreenRecCanvasView.Mode.CROP) {
            previewBar.visibility = GONE
            qrCard.visibility = GONE
            smartChip.visibility = GONE
        }
        updateBottomBarVisibility()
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
            previewBar.visibility = GONE
            smartChip.visibility = GONE
            activeSmartMatch = null
            updateBottomBarVisibility()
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
        updateBottomBarVisibility()
        positionFloatingGroup(anchor, reserveBottomBar = true)
    }

    /** Shows the independent image action capsule for either a tapped detected image or a crop box. */
    fun showImageMenu(screenRect: RectF?) {
        if (screenRect == null) {
            floatingGroup.visibility = GONE
            updateBottomBarVisibility()
            return
        }
        smartChip.visibility = GONE
        previewBar.visibility = GONE
        qrCard.visibility = GONE
        updateBottomBarVisibility()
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

    fun showCropMenu(screenRect: RectF?) {
        if (currentMode != ScreenRecCanvasView.Mode.CROP) {
            floatingGroup.visibility = GONE
            updateBottomBarVisibility()
            return
        }
        showImageMenu(screenRect)
    }

    fun showQrCard(hit: QrCodeScanner.QrHit) {
        activeQrHit = hit
        qrContentView.text = hit.text
        qrOpenBtn.text = if (ScreenRecActionExecutor.isLikelyOpenableUri(hit.text)) "打开链接" else "搜索"
        floatingGroup.visibility = GONE
        previewBar.visibility = GONE
        qrCard.visibility = VISIBLE
        updateBottomBarVisibility()
    }

    fun hideQrCard() {
        activeQrHit = null
        qrCard.visibility = GONE
        updateBottomBarVisibility()
    }

    fun hideFloatingMenu() {
        floatingGroup.visibility = GONE
        smartChip.visibility = GONE
        updateBottomBarVisibility()
    }

    fun hideAllFloating() {
        floatingGroup.visibility = GONE
        previewBar.visibility = GONE
        qrCard.visibility = GONE
        updateBottomBarVisibility()
    }

    private fun updateBottomBarVisibility() {
        when {
            qrCard.visibility == VISIBLE -> {
                bottomDockScroll.visibility = GONE
                previewBar.visibility = GONE
            }
            previewBar.visibility == VISIBLE -> {
                bottomDockScroll.visibility = GONE
            }
            else -> {
                bottomDockScroll.visibility = VISIBLE
            }
        }
    }

    private data class MenuItem(val label: String, val onClick: () -> Unit)

    private fun populateRow(items: List<MenuItem>) {
        val p = palette
        menuRow.removeAllViews()
        items.forEachIndexed { index, item ->
            val tv = TextView(context).apply {
                text = item.label
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                setOnClickListener { item.onClick() }
            }
            menuRow.addView(tv)
            if (index != items.lastIndex) {
                val divider = View(context).apply {
                    setBackgroundColor(p.divider)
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
            val minTop = insetTop + dp(60f)
            val maxBottom = height - insetBottom - (if (reserveBottomBar) dp(92f) else dp(72f))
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
