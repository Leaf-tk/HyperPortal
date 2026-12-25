// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.github.leaf.hyperportal.R
import com.github.leaf.hyperportal.smart.SmartActionMatcher
import com.github.leaf.hyperportal.util.QrCodeScanner
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AiScan
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Email
import top.yukonga.miuix.kmp.icon.symbol.OpenWithOtherApp
import top.yukonga.miuix.kmp.icon.symbol.Schedule
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.SelectAll
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.icon.symbol.SuperXiaoai
import top.yukonga.miuix.kmp.icon.symbol.Translate
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.VariableSymbol

/**
 * ColorOS 17 + Flyme Aicy minimalist overlay controls for full-screen recognition:
 * - Compact ColorOS 17 sizing (`38dp` dock pills, `19dp` radius, `13.5dp` fixed-size medium label,
 *   `17dp` icon, `38dp` close button) immune to system font scale inflation.
 * - Frosted liquid-glass surfaces via [ColorOsMaterialDrawable] (no grey stroke, no ripples).
 * - Official Miuix `VariableSymbol` icons wherever semantics match 100%, keeping purpose-built
 *   drawables only for `圈选` (`ic_screenrec_lasso`), `分词文本` (`ic_screenrec_bigbang`),
 *   and image OCR `提取文字` (`ic_screenrec_text`).
 * - Bottom dock `翻译` triggers Xiaomi native full-screen overlay translation; floating text
 *   menu `翻译` triggers the dictionary floating card.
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
                surface = ColorOsMaterialDrawable.DEFAULT_DARK_FILL,
                closeSurface = ColorOsMaterialDrawable.DEFAULT_DARK_FILL,
                statusSurface = Color.argb(214, 48, 52, 62),
                spotShadow = Color.argb(255, 0, 0, 0),
                ambientShadow = Color.argb(220, 0, 0, 0),
                textPrimary = Color.WHITE,
                textSecondary = Color.argb(205, 224, 228, 236),
                accent = Color.argb(255, 56, 130, 246),
                accentText = Color.WHITE,
                secondaryBtnBg = Color.argb(42, 255, 255, 255),
            )
        } else {
            Palette(
                isNight = false,
                surface = ColorOsMaterialDrawable.DEFAULT_LIGHT_FILL,
                closeSurface = ColorOsMaterialDrawable.DEFAULT_LIGHT_FILL,
                statusSurface = Color.argb(226, 242, 245, 250),
                spotShadow = Color.argb(230, 15, 23, 42),
                ambientShadow = Color.argb(180, 15, 23, 42),
                textPrimary = Color.argb(255, 22, 25, 34),
                textSecondary = Color.argb(255, 92, 100, 114),
                accent = Color.argb(255, 41, 121, 255),
                accentText = Color.WHITE,
                secondaryBtnBg = Color.argb(20, 0, 0, 0),
            )
        }
    }

    private val mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    // ColorOS `Li0` ease curve for press & exit transitions.
    private val colorOsEase = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val dockInInterpolator = PathInterpolator(0.18f, 0.88f, 0.24f, 1.0f)
    private val dockEnterInterpolator = OvershootInterpolator(0.72f)
    private val popupInterpolator = OvershootInterpolator(0.75f)
    private val floatingInterpolator = OvershootInterpolator(0.70f)
    private val followInterpolator = OvershootInterpolator(0.65f)

    private var palette = readPalette()
    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()
    private fun dpf(v: Float): Float = v * density

    private var insetTop = 0
    private var insetBottom = 0

    // Top-right ONLY close button (ColorOS 38dp)
    private val closeIconBtn: ImageView

    // Transient status pill above bottom dock
    private val statusPill: TextView

    // Smart AI popup stack rising above bottom-left AI button
    private val aiPopupStack: LinearLayout
    private var screenSmartSuggestions: List<SmartActionMatcher.MatchResult> = emptyList()
    private var aiPopupExpanded: Boolean = false

    // Bottom ColorOS 17 floating pill dock
    private val hasAskAi = ScreenRecActionExecutor.isAskXiaoAiAvailable(context)
    private val bottomDockScroll: HorizontalScrollView
    private val bottomDockRow: LinearLayout
    private val dockAskAiBtn: ImageView
    private val dockCropBtn: ImageView
    private val dockPills = ArrayList<DockPill>()
    private var dockHidden: Boolean = false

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
    private var textSelectionActive: Boolean = false
    private var imageSelectionActive: Boolean = false
    private var currentMode: ScreenRecCanvasView.Mode = ScreenRecCanvasView.Mode.TEXT
    private var lastStatusMessage: String? = "识屏中…"

    private data class DockPill(
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView,
    )

    private sealed class IconSource {
        data class Symbol(val symbol: VariableSymbol) : IconSource()
        data class Res(val resId: Int) : IconSource()
    }

    init {
        clipChildren = false
        clipToPadding = false

        // 1. Single top-right circular close button (ColorOS 38dp)
        closeIconBtn = ImageView(context).apply {
            setImageDrawable(symbolDrawable(MiuixIcons.Symbol.Close1, palette.textPrimary))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            elevation = dp(12f).toFloat()
            contentDescription = "关闭"
            tooltipText = "关闭"
            setOnClickListener { callbacks?.onClose() }
            attachPressFeedback(this)
        }
        addView(
            closeIconBtn,
            LayoutParams(dp(38f), dp(38f), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(12f)
                rightMargin = dp(16f)
            },
        )

        // 2. Transient status pill right above bottom dock
        statusPill = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            elevation = dp(12f).toFloat()
            text = lastStatusMessage
        }
        addView(
            statusPill,
            LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply {
                bottomMargin = dp(64f)
            },
        )

        // 3. Smart AI suggestion stack above bottom-left AI button
        aiPopupStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            clipChildren = false
            clipToPadding = false
            visibility = GONE
        }
        addView(
            aiPopupStack,
            LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START,
            ).apply {
                leftMargin = dp(14f)
                bottomMargin = dp(62f)
            },
        )

        // 4. Bottom floating pill dock (ColorOS 38dp height, generous shadow padding)
        bottomDockRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }

        // Standalone circular "问小爱" button using official Miuix SuperXiaoai gradient symbol
        dockAskAiBtn = ImageView(context).apply {
            setImageDrawable(superXiaoaiDrawable())
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            elevation = dp(12f).toFloat()
            contentDescription = "问小爱"
            tooltipText = "问小爱"
            visibility = if (hasAskAi || screenSmartSuggestions.isNotEmpty()) VISIBLE else GONE
            setOnClickListener {
                if (screenSmartSuggestions.isEmpty()) {
                    callbacks?.onDockAskAi()
                } else {
                    if (aiPopupExpanded) hideAiPopupStack() else showAiPopupStack()
                }
            }
            attachPressFeedback(this)
        }
        bottomDockRow.addView(
            dockAskAiBtn,
            LinearLayout.LayoutParams(dp(38f), dp(38f)),
        )

        dockCropBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_screenrec_lasso)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            elevation = dp(12f).toFloat()
            contentDescription = "圈选"
            tooltipText = "圈选"
            setOnClickListener {
                hideAiPopupStack(animated = false)
                callbacks?.onSwitchMode(ScreenRecCanvasView.Mode.CROP)
            }
            attachPressFeedback(this)
        }
        bottomDockRow.addView(
            dockCropBtn,
            LinearLayout.LayoutParams(dp(38f), dp(38f)).apply {
                leftMargin = dp(7f)
            },
        )

        // ColorOS 17 order without redundant "提取文字" pill
        addDockPill(IconSource.Res(R.drawable.ic_screenrec_bigbang), "分词文本") {
            hideAiPopupStack(animated = false)
            callbacks?.onDockBigBang()
        }
        addDockPill(IconSource.Symbol(MiuixIcons.Symbol.Translate), "翻译") {
            hideAiPopupStack(animated = false)
            callbacks?.onDockTranslate()
        }
        addDockPill(IconSource.Symbol(MiuixIcons.Symbol.AiScan), "识图") {
            hideAiPopupStack(animated = false)
            callbacks?.onDockVisualSearch()
        }
        addDockPill(IconSource.Symbol(MiuixIcons.Symbol.Download), "保存截图") {
            hideAiPopupStack(animated = false)
            callbacks?.onDockSaveScreenshot()
        }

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

        // 5. Bottom-left "关闭圈选" pill (visible only in Mode.CROP)
        closeCirclePill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), 0, dp(14f), 0)
            elevation = dp(12f).toFloat()
            visibility = GONE
            setOnClickListener { callbacks?.onSwitchMode(ScreenRecCanvasView.Mode.TEXT) }
            attachPressFeedback(this)
        }
        closeCircleIcon = ImageView(context).apply {
            setImageDrawable(symbolDrawable(MiuixIcons.Symbol.Close1, palette.textPrimary))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        closeCircleLabel = TextView(context).apply {
            text = "关闭圈选"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
            typeface = mediumTypeface
        }
        closeCirclePill.addView(closeCircleIcon, LinearLayout.LayoutParams(dp(16f), dp(16f)))
        closeCirclePill.addView(
            closeCircleLabel,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dp(5f) },
        )
        addView(
            closeCirclePill,
            LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(38f),
                Gravity.BOTTOM or Gravity.START,
            ).apply {
                leftMargin = dp(14f)
                bottomMargin = dp(14f)
            },
        )

        // 6. Floating pure-icon capsule menu (standalone circular AI button + pill bar)
        floatingGroup = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            visibility = GONE
        }
        smartChip = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
            typeface = mediumTypeface
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            elevation = dp(12f).toFloat()
            visibility = GONE
            setOnClickListener { activeSmartMatch?.let { callbacks?.onSmartAction(it) } }
            attachPressFeedback(this)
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
            setPadding(dp(10f), dp(12f), dp(10f), dp(12f))
        }
        // Standalone circular "问小爱" button (untinted multi-color SuperXiaoai symbol)
        floatingAskAiBtn = ImageView(context).apply {
            setImageDrawable(superXiaoaiDrawable())
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            elevation = dp(14f).toFloat()
            contentDescription = "问小爱"
            tooltipText = "问小爱"
            visibility = if (hasAskAi) VISIBLE else GONE
            attachPressFeedback(this)
        }
        floatingBarRow.addView(
            floatingAskAiBtn,
            LinearLayout.LayoutParams(dp(38f), dp(38f)).apply {
                rightMargin = dp(7f)
            },
        )

        menuRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(1f), dp(6f), dp(1f))
        }
        menuScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            elevation = dp(14f).toFloat()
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

        // 7. QR code popup card
        qrCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            elevation = dp(14f).toFloat()
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            visibility = GONE
        }
        qrTitle = TextView(context).apply {
            text = "已识别二维码"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            typeface = mediumTypeface
        }
        qrContentView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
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

    private fun symbolDrawable(symbol: VariableSymbol, color: Int): Drawable =
        MiuixSymbolDrawable(symbol = symbol, weight = SymbolWeights.Medium, initialColor = color)

    private fun superXiaoaiDrawable(): Drawable =
        MiuixSymbolDrawable(
            symbol = MiuixIcons.Symbol.SuperXiaoai,
            weight = SymbolWeights.Medium,
            gradientColors = MiuixSymbolDrawable.SUPER_XIAOAI_GRADIENT,
        )

    private fun addDockPill(iconSource: IconSource, title: String, onClick: () -> Unit) {
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), 0, dp(12f), 0)
            elevation = dp(12f).toFloat()
            setOnClickListener { onClick() }
            attachPressFeedback(this)
        }
        val icon = ImageView(context).apply {
            when (iconSource) {
                is IconSource.Symbol -> setImageDrawable(symbolDrawable(iconSource.symbol, palette.textPrimary))
                is IconSource.Res -> setImageResource(iconSource.resId)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val label = TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
            typeface = mediumTypeface
            maxLines = 1
        }
        pill.addView(icon, LinearLayout.LayoutParams(dp(17f), dp(17f)))
        pill.addView(
            label,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(5f)
            },
        )
        bottomDockRow.addView(
            pill,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38f)).apply {
                leftMargin = dp(7f)
            },
        )
        dockPills.add(DockPill(pill, icon, label))
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        val next = readPalette()
        if (next != palette) {
            palette = next
            applyPalette()
            if (aiPopupExpanded) showAiPopupStack()
            updateModeTabs(currentMode)
        }
    }

    private fun applyPalette() {
        val p = palette
        val d = density

        closeIconBtn.background = ColorOsMaterialDrawable(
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
            pill.container.background = ColorOsMaterialDrawable(
                density = d,
                isNight = p.isNight,
                cornerRadiusPx = dp(19f).toFloat(),
                fillColor = p.surface,
            )
            applyShadowColors(pill.container, p)
            pill.icon.setColorFilter(p.textPrimary)
            pill.label.setTextColor(p.textPrimary)
        }
        dockAskAiBtn.background = ColorOsMaterialDrawable(
            density = d,
            isNight = p.isNight,
            isOval = true,
            fillColor = p.surface,
        )
        applyShadowColors(dockAskAiBtn, p)

        dockCropBtn.background = ColorOsMaterialDrawable(
            density = d,
            isNight = p.isNight,
            isOval = true,
            fillColor = p.surface,
        )
        applyShadowColors(dockCropBtn, p)
        dockCropBtn.setColorFilter(p.textPrimary)

        floatingAskAiBtn.background = ColorOsMaterialDrawable(
            density = d,
            isNight = p.isNight,
            isOval = true,
            fillColor = p.surface,
        )
        applyShadowColors(floatingAskAiBtn, p)

        closeCirclePill.background = ColorOsMaterialDrawable(
            density = d,
            isNight = p.isNight,
            cornerRadiusPx = dp(19f).toFloat(),
            fillColor = p.surface,
        )
        applyShadowColors(closeCirclePill, p)
        closeCircleIcon.setColorFilter(p.textPrimary)
        closeCircleLabel.setTextColor(p.textPrimary)

        smartChip.background = pillBg(p.accent, dp(16f).toFloat(), Color.argb(55, 255, 255, 255))
        applyShadowColors(smartChip, p)
        smartChip.setTextColor(p.accentText)

        menuScroll.background = ColorOsMaterialDrawable(
            density = d,
            isNight = p.isNight,
            cornerRadiusPx = dp(19f).toFloat(),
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
     * ColorOS `Li0` + `Lcb3.p(Z)` tactile press feedback without ripples.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachPressFeedback(view: View, withZLift: Boolean = true) {
        val liftZ = if (withZLift) dp(4f).toFloat() else 0f
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val anim = v.animate()
                        .scaleX(0.92f)
                        .scaleY(0.92f)
                        .setDuration(110L)
                        .setInterpolator(colorOsEase)
                    if (withZLift) anim.translationZ(liftZ)
                    anim.start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val anim = v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180L)
                        .setInterpolator(colorOsEase)
                    if (withZLift) anim.translationZ(0f)
                    anim.start()
                }
            }
            false
        }
    }

    fun applySafeInsets(top: Int, bottom: Int) {
        insetTop = top
        insetBottom = bottom
        (closeIconBtn.layoutParams as LayoutParams).topMargin = top + dp(12f)
        (bottomDockScroll.layoutParams as LayoutParams).bottomMargin = bottom + dp(2f)
        (aiPopupStack.layoutParams as LayoutParams).bottomMargin = bottom + dp(62f)
        (closeCirclePill.layoutParams as LayoutParams).bottomMargin = bottom + dp(14f)
        (statusPill.layoutParams as LayoutParams).bottomMargin = bottom + dp(64f)
        (qrCard.layoutParams as LayoutParams).bottomMargin = bottom + dp(14f)
        requestLayout()
    }

    /** Staggered per-button right-expand entrance animation matching ColorOS 17. */
    fun playDockEnterAnimation() {
        bottomDockRow.post {
            if (dockHidden || bottomDockScroll.visibility != VISIBLE) return@post
            val visibleChildren = ArrayList<View>()
            for (i in 0 until bottomDockRow.childCount) {
                val child = bottomDockRow.getChildAt(i)
                if (child.visibility == VISIBLE) {
                    visibleChildren.add(child)
                }
            }
            visibleChildren.forEachIndexed { idx, child ->
                child.animate().cancel()
                child.alpha = 0f
                child.scaleX = 0.76f
                child.scaleY = 0.76f
                child.translationX = -dpf(26f + idx * 16f)
                child.animate()
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setStartDelay(idx * 34L)
                    .setDuration(320L)
                    .setInterpolator(dockEnterInterpolator)
                    .start()
            }
        }
    }

    fun setScreenSmartSuggestions(items: List<SmartActionMatcher.MatchResult>) {
        screenSmartSuggestions = items
        dockAskAiBtn.visibility = if (hasAskAi || items.isNotEmpty()) VISIBLE else GONE
        if (aiPopupExpanded) {
            if (items.isEmpty()) {
                hideAiPopupStack()
            } else {
                showAiPopupStack()
            }
        }
    }

    private fun showAiPopupStack() {
        val p = palette
        aiPopupExpanded = true
        aiPopupStack.removeAllViews()

        val rows = ArrayList<View>()
        for (match in screenSmartSuggestions) {
            val symbol = when (match.scenario) {
                "question", "visual_receipt", "visual_search" -> MiuixIcons.Symbol.AiScan
                "visual_translate" -> MiuixIcons.Symbol.Translate
                "schedule" -> MiuixIcons.Symbol.Schedule
                "email" -> MiuixIcons.Symbol.Email
                "app_link", "url" -> MiuixIcons.Symbol.OpenWithOtherApp
                else -> MiuixIcons.Symbol.Search
            }
            val pill = buildPopupPill(
                drawable = symbolDrawable(symbol, p.textPrimary),
                tintColor = p.textPrimary,
                title = match.label,
                p = p,
            ) {
                hideAiPopupStack(animated = true)
                callbacks?.onSmartAction(match)
            }
            aiPopupStack.addView(pill, popupItemParams(bottomMarginPx = dp(7f)))
            rows.add(pill)
        }

        if (hasAskAi) {
            val askPill = buildPopupPill(
                drawable = superXiaoaiDrawable(),
                tintColor = null,
                title = "问小爱",
                p = p,
            ) {
                hideAiPopupStack(animated = true)
                callbacks?.onDockAskAi()
            }
            aiPopupStack.addView(askPill, popupItemParams(bottomMarginPx = 0))
            rows.add(askPill)
        }

        if (rows.isEmpty()) {
            aiPopupExpanded = false
            aiPopupStack.visibility = GONE
            return
        }

        aiPopupStack.visibility = VISIBLE
        aiPopupStack.alpha = 1f
        val lastIdx = rows.lastIndex
        rows.forEachIndexed { i, view ->
            val orderFromBottom = lastIdx - i
            view.animate().cancel()
            view.alpha = 0f
            view.scaleX = 0.84f
            view.scaleY = 0.84f
            view.translationY = dpf(18f)
            view.animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setStartDelay(orderFromBottom * 35L)
                .setDuration(240L)
                .setInterpolator(popupInterpolator)
                .start()
        }
    }

    private fun hideAiPopupStack(animated: Boolean = true) {
        if (!aiPopupExpanded && aiPopupStack.visibility != VISIBLE) return
        aiPopupExpanded = false
        if (!animated) {
            aiPopupStack.animate().cancel()
            aiPopupStack.visibility = GONE
            aiPopupStack.alpha = 1f
            aiPopupStack.translationY = 0f
            return
        }
        aiPopupStack.animate().cancel()
        aiPopupStack.animate()
            .translationY(dpf(12f))
            .alpha(0f)
            .setDuration(140L)
            .setInterpolator(colorOsEase)
            .withEndAction {
                if (!aiPopupExpanded) {
                    aiPopupStack.visibility = GONE
                    aiPopupStack.translationY = 0f
                    aiPopupStack.alpha = 1f
                }
            }
            .start()
    }

    private fun buildPopupPill(
        drawable: Drawable,
        tintColor: Int?,
        title: String,
        p: Palette,
        onClick: () -> Unit,
    ): LinearLayout {
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), 0, dp(14f), 0)
            elevation = dp(14f).toFloat()
            background = ColorOsMaterialDrawable(
                density = density,
                isNight = p.isNight,
                cornerRadiusPx = dp(19f).toFloat(),
                fillColor = p.surface,
            )
            setOnClickListener { onClick() }
            attachPressFeedback(this)
        }
        applyShadowColors(pill, p)
        val icon = ImageView(context).apply {
            setImageDrawable(drawable)
            scaleType = ImageView.ScaleType.FIT_CENTER
            if (tintColor != null) setColorFilter(tintColor)
        }
        val label = TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
            typeface = mediumTypeface
            setTextColor(p.textPrimary)
            maxLines = 1
        }
        pill.addView(icon, LinearLayout.LayoutParams(dp(17f), dp(17f)))
        pill.addView(
            label,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(5f)
            },
        )
        return pill
    }

    private fun popupItemParams(bottomMarginPx: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38f)).apply {
            bottomMargin = bottomMarginPx
        }

    fun setStatus(message: String?) {
        lastStatusMessage = message
        updateChromeVisibility()
    }

    /** Called immediately on finger-down text swipe so the menu stays hidden until release. */
    fun onSelectionGestureStart() {
        hideAiPopupStack(animated = false)
        floatingGroup.animate().cancel()
        floatingGroup.visibility = GONE
        smartChip.visibility = GONE
        textSelectionActive = true
        updateChromeVisibility()
    }

    fun setTextSelectionActive(active: Boolean) {
        if (textSelectionActive == active) return
        textSelectionActive = active
        if (active) hideAiPopupStack(animated = false)
        updateChromeVisibility()
    }

    fun setImageSelectionActive(active: Boolean) {
        if (imageSelectionActive == active) return
        imageSelectionActive = active
        if (active) hideAiPopupStack(animated = false)
        updateChromeVisibility()
    }

    fun updateModeTabs(mode: ScreenRecCanvasView.Mode) {
        currentMode = mode
        if (mode == ScreenRecCanvasView.Mode.CROP) {
            textSelectionActive = false
            imageSelectionActive = false
            qrCard.visibility = GONE
            smartChip.visibility = GONE
            floatingGroup.visibility = GONE
            hideAiPopupStack(animated = false)
        }
        updateChromeVisibility()
    }

    fun showTextMenu(
        selectedText: String,
        anchor: RectF?,
        allSelected: Boolean,
        smartMatch: SmartActionMatcher.MatchResult?,
    ) {
        if (selectedText.isEmpty() || currentMode != ScreenRecCanvasView.Mode.TEXT) {
            floatingGroup.visibility = GONE
            smartChip.visibility = GONE
            activeSmartMatch = null
            textSelectionActive = false
            updateChromeVisibility()
            return
        }
        hideAiPopupStack(animated = false)
        textSelectionActive = true
        imageSelectionActive = false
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
                IconMenuItem(IconSource.Symbol(MiuixIcons.Symbol.Copy), "复制") { callbacks?.onCopyText() },
                IconMenuItem(IconSource.Res(R.drawable.ic_screenrec_bigbang), "分词") { callbacks?.onBigBang() },
                IconMenuItem(
                    IconSource.Symbol(MiuixIcons.Symbol.SelectAll),
                    if (allSelected) "取消全选" else "全选",
                    tintedAccent = allSelected,
                ) { callbacks?.onToggleSelectAll() },
                IconMenuItem(IconSource.Symbol(MiuixIcons.Symbol.Translate), "翻译") { callbacks?.onTranslateText() },
                IconMenuItem(IconSource.Symbol(MiuixIcons.Symbol.Search), "搜索") { callbacks?.onSearchText() },
                IconMenuItem(IconSource.Symbol(MiuixIcons.Symbol.Share), "分享") { callbacks?.onShareText() },
            ),
        )
        updateChromeVisibility()
        positionFloatingGroup(anchor, preferBelow = false)
    }

    /** Shows the pure-icon action capsule for either a tapped image or a circled crop box. */
    fun showImageMenu(screenRect: RectF?) {
        if (screenRect == null) {
            floatingGroup.visibility = GONE
            imageSelectionActive = false
            updateChromeVisibility()
            return
        }
        hideAiPopupStack(animated = false)
        smartChip.visibility = GONE
        qrCard.visibility = GONE
        if (currentMode == ScreenRecCanvasView.Mode.TEXT) {
            imageSelectionActive = true
        }
        floatingAskAiBtn.setOnClickListener { callbacks?.onAskAiCrop() }
        populateIconRow(
            listOf(
                IconMenuItem(IconSource.Symbol(MiuixIcons.Symbol.Download), "保存") { callbacks?.onSaveCrop() },
                IconMenuItem(IconSource.Symbol(MiuixIcons.Symbol.Copy), "复制图片") { callbacks?.onCopyCrop() },
                IconMenuItem(IconSource.Res(R.drawable.ic_screenrec_text), "提取文字") { callbacks?.onOcrCrop() },
                IconMenuItem(IconSource.Symbol(MiuixIcons.Symbol.AiScan), "识图") { callbacks?.onVisualSearchCrop() },
                IconMenuItem(IconSource.Symbol(MiuixIcons.Symbol.Share), "分享") { callbacks?.onShareCrop() },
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
        hideAiPopupStack(animated = false)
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
        hideAiPopupStack(animated = true)
        floatingGroup.visibility = GONE
        smartChip.visibility = GONE
        qrCard.visibility = GONE
        textSelectionActive = false
        imageSelectionActive = false
        updateChromeVisibility()
    }

    private fun updateChromeVisibility() {
        val inCrop = currentMode == ScreenRecCanvasView.Mode.CROP
        closeIconBtn.visibility = if (inCrop) GONE else VISIBLE
        closeCirclePill.visibility = if (inCrop) VISIBLE else GONE

        val hideDock = inCrop || textSelectionActive || imageSelectionActive || qrCard.visibility == VISIBLE
        setDockHidden(hideDock)

        val msg = lastStatusMessage
        if (hideDock || msg.isNullOrBlank()) {
            statusPill.visibility = GONE
        } else {
            statusPill.text = msg
            statusPill.visibility = VISIBLE
        }
    }

    /** Slides the bottom dock out to the left on selection and smoothly back in on clear. */
    private fun setDockHidden(hidden: Boolean) {
        if (dockHidden == hidden) return
        dockHidden = hidden
        bottomDockScroll.animate().cancel()
        if (hidden) {
            hideAiPopupStack(animated = false)
            if (bottomDockScroll.visibility != VISIBLE) return
            bottomDockScroll.animate()
                .translationX(-dpf(130f))
                .alpha(0f)
                .setDuration(200L)
                .setInterpolator(colorOsEase)
                .withEndAction {
                    if (dockHidden) {
                        bottomDockScroll.visibility = GONE
                    }
                }
                .start()
        } else {
            if (bottomDockScroll.visibility != VISIBLE) {
                bottomDockScroll.translationX = -dpf(68f)
                bottomDockScroll.alpha = 0f
                bottomDockScroll.visibility = VISIBLE
            }
            bottomDockScroll.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(260L)
                .setInterpolator(dockInInterpolator)
                .start()
        }
    }

    private data class IconMenuItem(
        val iconSource: IconSource,
        val description: String,
        val tintedAccent: Boolean = false,
        val onClick: () -> Unit,
    )

    private fun populateIconRow(items: List<IconMenuItem>) {
        val p = palette
        menuRow.removeAllViews()
        for (item in items) {
            val iconColor = if (item.tintedAccent) p.accent else p.textPrimary
            val btn = ImageView(context).apply {
                when (val src = item.iconSource) {
                    is IconSource.Symbol -> setImageDrawable(symbolDrawable(src.symbol, iconColor))
                    is IconSource.Res -> setImageResource(src.resId)
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(9f), dp(9f), dp(9f), dp(9f))
                background = null
                setColorFilter(iconColor)
                contentDescription = item.description
                tooltipText = item.description
                setOnClickListener { item.onClick() }
                attachPressFeedback(this, withZLift = false)
            }
            menuRow.addView(btn, LinearLayout.LayoutParams(dp(38f), dp(36f)))
        }
    }

    private fun positionFloatingGroup(anchor: RectF?, preferBelow: Boolean) {
        val wasVisible = floatingGroup.visibility == VISIBLE
        if (!wasVisible) {
            floatingGroup.animate().cancel()
            menuScroll.animate().cancel()
            floatingGroup.alpha = 0f
            floatingGroup.scaleX = 0.80f
            floatingGroup.scaleY = 0.80f
        }
        floatingGroup.visibility = VISIBLE
        floatingGroup.post {
            val fw = floatingGroup.measuredWidth.takeIf { it > 0 } ?: dp(260f)
            val fh = floatingGroup.measuredHeight.takeIf { it > 0 } ?: dp(62f)
            val maxW = (width - dp(16f)).coerceAtLeast(1)
            val clampedW = fw.coerceAtMost(maxW)
            val centerX = anchor?.centerX() ?: (width * 0.5f)
            val targetX = (centerX - clampedW * 0.5f)
                .coerceIn(dp(8f).toFloat(), (width - clampedW - dp(8f)).coerceAtLeast(dp(8f)).toFloat())
            val minTop = insetTop + dp(56f)
            val maxBottom = height - insetBottom - dp(62f)
            var placedBelow = preferBelow
            val targetY = if (anchor != null) {
                val above = anchor.top - fh - dp(8f)
                val below = anchor.bottom + dp(8f)
                if (preferBelow) {
                    when {
                        below + fh <= maxBottom -> {
                            placedBelow = true
                            below
                        }
                        above >= minTop -> {
                            placedBelow = false
                            above
                        }
                        else -> (maxBottom - fh).coerceAtLeast(minTop).toFloat()
                    }
                } else {
                    when {
                        above >= minTop -> {
                            placedBelow = false
                            above
                        }
                        below + fh <= maxBottom -> {
                            placedBelow = true
                            below
                        }
                        else -> (maxBottom - fh).coerceAtLeast(minTop).toFloat()
                    }
                }
            } else {
                (maxBottom - fh).coerceAtLeast(minTop).toFloat()
            }
            floatingGroup.x = targetX
            if (!wasVisible) {
                // Note: animate to targetY (NOT 0f), because setY() drives translationY when top==0.
                val startOffsetY = if (placedBelow) -dpf(12f) else dpf(12f)
                floatingGroup.y = targetY + startOffsetY
                floatingGroup.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .y(targetY)
                    .setDuration(250L)
                    .setInterpolator(floatingInterpolator)
                    .start()
                menuScroll.translationX = -dpf(10f)
                menuScroll.animate()
                    .translationX(0f)
                    .setStartDelay(24L)
                    .setDuration(240L)
                    .setInterpolator(followInterpolator)
                    .start()
            } else {
                floatingGroup.y = targetY
            }
        }
    }

    private fun createActionBtn(label: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
            typeface = mediumTypeface
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dp(8f) }
            setOnClickListener { onClick() }
            attachPressFeedback(this, withZLift = false)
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
