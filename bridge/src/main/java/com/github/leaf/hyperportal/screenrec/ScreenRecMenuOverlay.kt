// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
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
        fun onDockAskAi()
        fun onDockVisualSearch()
        fun onDockSaveScreenshot()
        fun onDockTranslate()
        fun onCopyText()
        fun onBigBang()
        fun onSearchText()
        fun onShareText()
        fun onTranslateText()
        fun onAskAiText()
        fun onSmartAction(match: SmartActionMatcher.MatchResult)
        fun onClearSelection()
        fun onSaveCrop()
        fun onCopyCrop()
        fun onShareCrop()
        fun onVisualSearchCrop()
        fun onAskAiCrop()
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
        val spotShadow: Int,
        val ambientShadow: Int,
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
                // ColorOS 17 `color/material_bg_color` night (#CC424242)
                surface = ColorOsMaterialDrawable.DEFAULT_DARK_FILL,
                closeSurface = ColorOsMaterialDrawable.DEFAULT_DARK_FILL,
                statusSurface = Color.argb(198, 56, 56, 56),
                spotShadow = Color.argb(128, 0, 0, 0),
                ambientShadow = Color.argb(72, 0, 0, 0),
                textPrimary = Color.WHITE,
                textSecondary = Color.argb(200, 224, 228, 236),
                accent = Color.argb(255, 56, 130, 246),
                accentText = Color.WHITE,
                secondaryBtnBg = Color.argb(42, 255, 255, 255),
            )
        } else {
            Palette(
                isNight = false,
                // ColorOS 17 `color/material_bg_color` light (#CCFFFFFF)
                surface = ColorOsMaterialDrawable.DEFAULT_LIGHT_FILL,
                closeSurface = ColorOsMaterialDrawable.DEFAULT_LIGHT_FILL,
                statusSurface = Color.argb(198, 255, 255, 255),
                spotShadow = Color.argb(46, 15, 23, 42),
                ambientShadow = Color.argb(28, 15, 23, 42),
                textPrimary = Color.argb(255, 24, 28, 36),
                textSecondary = Color.argb(255, 92, 100, 114),
                accent = Color.argb(255, 41, 121, 255),
                accentText = Color.WHITE,
                secondaryBtnBg = Color.argb(20, 0, 0, 0),
            )
        }
    }

    private val pressInterpolator = DecelerateInterpolator()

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
    private val hasAskAi = ScreenRecActionExecutor.isAskXiaoAiAvailable(context)
    private val bottomDockScroll: HorizontalScrollView
    private val bottomDockRow: LinearLayout
    private val dockAskAiBtn: ImageView
    private val dockCropBtn: ImageView
    private val dockPills = ArrayList<DockPill>()
    private val dockExtractLabel: TextView

    // Bottom-left "关闭圈选" pill (visible only in Mode.CROP)
    private val closeCirclePill: LinearLayout
    private val closeCircleIcon: ImageView
    private val closeCircleLabel: TextView

    // Floating pure-icon capsule menu group (smart chip + [circular AI btn] + icon row)
    private val floatingGroup: LinearLayout
    private val smartChip: TextView
    private val floatingBarRow: LinearLayout
    private val floatingAskAiBtn: ImageView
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
            elevation = dp(8f).toFloat()
            contentDescription = "关闭"
            tooltipText = "关闭"
            setOnClickListener { callbacks?.onClose() }
            attachPressFeedback(this)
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
            elevation = dp(8f).toFloat()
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
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }

        // Standalone circular "问小爱" button (keep untinted so multi-color swirl renders intact)
        dockAskAiBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_screenrec_ask_ai)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            elevation = dp(8f).toFloat()
            contentDescription = "问小爱"
            tooltipText = "问小爱"
            visibility = if (hasAskAi) VISIBLE else GONE
            setOnClickListener { callbacks?.onDockAskAi() }
            attachPressFeedback(this)
        }
        bottomDockRow.addView(
            dockAskAiBtn,
            LinearLayout.LayoutParams(dp(42f), dp(42f)),
        )

        dockCropBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_screenrec_lasso)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9f), dp(9f), dp(9f), dp(9f))
            elevation = dp(8f).toFloat()
            contentDescription = "圈选"
            tooltipText = "圈选"
            setOnClickListener { callbacks?.onSwitchMode(ScreenRecCanvasView.Mode.CROP) }
            attachPressFeedback(this)
        }
        bottomDockRow.addView(
            dockCropBtn,
            LinearLayout.LayoutParams(dp(42f), dp(42f)).apply {
                if (hasAskAi) leftMargin = dp(8f)
            },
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
                bottomMargin = dp(2f)
            },
        )

        // 4. Bottom-left "关闭圈选" pill (visible only in Mode.CROP)
        closeCirclePill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), 0, dp(16f), 0)
            elevation = dp(8f).toFloat()
            visibility = GONE
            setOnClickListener { callbacks?.onSwitchMode(ScreenRecCanvasView.Mode.TEXT) }
            attachPressFeedback(this)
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

        // 5. Floating pure-icon capsule menu (standalone circular AI button + pill bar)
        floatingGroup = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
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

        floatingBarRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(8f), dp(10f), dp(8f), dp(10f))
        }
        // Standalone circular "问小爱" button (never tinted)
        floatingAskAiBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_screenrec_ask_ai)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            elevation = dp(10f).toFloat()
            contentDescription = "问小爱"
            tooltipText = "问小爱"
            visibility = if (hasAskAi) VISIBLE else GONE
            attachPressFeedback(this)
        }
        floatingBarRow.addView(
            floatingAskAiBtn,
            LinearLayout.LayoutParams(dp(42f), dp(42f)).apply {
                rightMargin = dp(8f)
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
            clipToOutline = true
            addView(menuRow)
        }
        floatingBarRow.addView(
            menuScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        floatingGroup.addView(
            floatingBarRow,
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
            elevation = dp(10f).toFloat()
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
            elevation = dp(8f).toFloat()
            setOnClickListener { onClick() }
            attachPressFeedback(this)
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
        val d = density

        closeIconBtn.background = ColorOsMaterialDrawable.withRipple(
            density = d,
            isNight = p.isNight,
            isOval = true,
            fillColor = p.closeSurface,
        )
        applyShadowColors(closeIconBtn, p)
        closeIconBtn.setColorFilter(p.textPrimary)

        statusPill.background = ColorOsMaterialDrawable(
            density = d,
            isNight = p.isNight,
            cornerRadiusPx = dp(16f).toFloat(),
            fillColor = p.statusSurface,
        )
        applyShadowColors(statusPill, p)
        statusPill.setTextColor(p.textSecondary)

        for (pill in dockPills) {
            pill.container.background = ColorOsMaterialDrawable.withRipple(
                density = d,
                isNight = p.isNight,
                cornerRadiusPx = dp(21f).toFloat(),
                fillColor = p.surface,
            )
            applyShadowColors(pill.container, p)
            pill.icon.setColorFilter(p.textPrimary)
            pill.label.setTextColor(p.textPrimary)
        }
        dockAskAiBtn.background = ColorOsMaterialDrawable.withRipple(
            density = d,
            isNight = p.isNight,
            isOval = true,
            fillColor = p.surface,
        )
        applyShadowColors(dockAskAiBtn, p)

        dockCropBtn.background = ColorOsMaterialDrawable.withRipple(
            density = d,
            isNight = p.isNight,
            isOval = true,
            fillColor = p.surface,
        )
        applyShadowColors(dockCropBtn, p)
        dockCropBtn.setColorFilter(p.textPrimary)

        floatingAskAiBtn.background = ColorOsMaterialDrawable.withRipple(
            density = d,
            isNight = p.isNight,
            isOval = true,
            fillColor = p.surface,
        )
        applyShadowColors(floatingAskAiBtn, p)

        closeCirclePill.background = ColorOsMaterialDrawable.withRipple(
            density = d,
            isNight = p.isNight,
            cornerRadiusPx = dp(21f).toFloat(),
            fillColor = p.surface,
        )
        applyShadowColors(closeCirclePill, p)
        closeCircleIcon.setColorFilter(p.textPrimary)
        closeCircleLabel.setTextColor(p.textPrimary)

        smartChip.background = pillBg(p.accent, dp(18f).toFloat(), Color.argb(55, 255, 255, 255))
        applyShadowColors(smartChip, p)
        smartChip.setTextColor(p.accentText)

        menuScroll.background = ColorOsMaterialDrawable(
            density = d,
            isNight = p.isNight,
            cornerRadiusPx = dp(24f).toFloat(),
            fillColor = p.surface,
        )
        applyShadowColors(menuScroll, p)

        qrCard.background = ColorOsMaterialDrawable(
            density = d,
            isNight = p.isNight,
            cornerRadiusPx = dp(18f).toFloat(),
            fillColor = p.surface,
        )
        applyShadowColors(qrCard, p)
        qrTitle.setTextColor(p.textSecondary)
        qrContentView.setTextColor(p.textPrimary)
        qrOpenBtn.background = pillBg(p.accent, dp(16f).toFloat(), Color.TRANSPARENT)
        qrOpenBtn.setTextColor(p.accentText)
        for (btn in listOf(qrCopyBtn, qrShareBtn, qrCloseBtn)) {
            btn.background = pillBg(p.secondaryBtnBg, dp(16f).toFloat(), Color.TRANSPARENT)
            btn.setTextColor(p.textPrimary)
        }
    }

    private fun applyShadowColors(view: View, p: Palette) {
        view.outlineAmbientShadowColor = p.ambientShadow
        view.outlineSpotShadowColor = p.spotShadow
    }

    /**
     * ColorOS `Lcb3;->p(Z)` + `COUIViewTouchAnimator` tactile feedback:
     * subtle scale down and z-lift on press without consuming the event.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachPressFeedback(view: View) {
        val liftZ = dp(4f).toFloat()
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate()
                        .scaleX(0.94f)
                        .scaleY(0.94f)
                        .translationZ(liftZ)
                        .setDuration(90L)
                        .setInterpolator(pressInterpolator)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationZ(0f)
                        .setDuration(160L)
                        .setInterpolator(pressInterpolator)
                        .start()
                }
            }
            false
        }
    }

    fun applySafeInsets(top: Int, bottom: Int) {
        insetTop = top
        insetBottom = bottom
        (closeIconBtn.layoutParams as LayoutParams).topMargin = top + dp(10f)
        (bottomDockScroll.layoutParams as LayoutParams).bottomMargin = bottom + dp(2f)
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
        floatingAskAiBtn.setOnClickListener { callbacks?.onAskAiText() }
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
        floatingAskAiBtn.setOnClickListener { callbacks?.onAskAiCrop() }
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
                background = ColorOsMaterialDrawable.iconRipple(p.isNight, dp(18f).toFloat())
                setColorFilter(if (item.tintedAccent) p.accent else p.textPrimary)
                contentDescription = item.description
                tooltipText = item.description
                setOnClickListener { item.onClick() }
            }
            menuRow.addView(btn, LinearLayout.LayoutParams(dp(44f), dp(40f)))
        }
    }

    private fun positionFloatingGroup(anchor: RectF?, preferBelow: Boolean) {
        val wasVisible = floatingGroup.visibility == VISIBLE
        if (!wasVisible) {
            floatingGroup.alpha = 0f
            floatingGroup.scaleX = 0.92f
            floatingGroup.scaleY = 0.92f
        }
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
            if (!wasVisible) {
                floatingGroup.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(160L)
                    .setInterpolator(pressInterpolator)
                    .start()
            }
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
