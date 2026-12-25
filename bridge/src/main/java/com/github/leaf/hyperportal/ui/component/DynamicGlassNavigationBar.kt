// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ui.component

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val MinTabWidth = 80.dp
private val MaxBarWidth = 440.dp
private val OuterHorizontalMargin = 24.dp
private val LabelHorizontalAllowance = 16.dp

/**
 * Centered floating [GlassNavigationBar] whose width shrinks dynamically to fit its items
 * instead of stretching full width across the screen.
 */
@Composable
fun DynamicGlassNavigationBar(
    items: List<GlassNavigationItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return

    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val labelSize = with(density) {
        if (fontScale >= 1.6f) {
            GlassNavigationBarDefaults.LargeLabelSize.toSp()
        } else {
            GlassNavigationBarDefaults.LabelSize.toSp()
        }
    }
    val baseLabelStyle = MiuixTheme.textStyles.footnote2
    val labelStyle = remember(baseLabelStyle, labelSize) {
        baseLabelStyle.copy(fontSize = labelSize)
    }

    val maxLabelWidthDp = remember(items, labelStyle, textMeasurer, density) {
        val maxPx = items.maxOfOrNull { item ->
            val label = item.label.orEmpty()
            if (label.isEmpty()) 0 else {
                textMeasurer.measure(
                    text = label,
                    style = labelStyle,
                    softWrap = false,
                    maxLines = 1,
                    overflow = TextOverflow.Visible,
                ).size.width
            }
        } ?: 0
        with(density) { maxPx.toDp() }
    }

    val horizontalInsets = WindowInsets.displayCutout
        .union(WindowInsets.navigationBars)
        .only(WindowInsetsSides.Horizontal)
    val bottomSafePadding = WindowInsets.navigationBars
        .union(WindowInsets.displayCutout)
        .asPaddingValues()
        .calculateBottomPadding()
    val bottomPadding = maxOf(21.dp, bottomSafePadding + 8.dp)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(horizontalInsets),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val perTabWidth = maxOf(
            MinTabWidth,
            maxLabelWidthDp + GlassNavigationBarDefaults.IndicatorOverhang * 2 + LabelHorizontalAllowance,
        )
        val desiredWidth = perTabWidth * items.size + GlassNavigationBarDefaults.ContentPaddingHorizontal * 2
        val availableWidth = (maxWidth - OuterHorizontalMargin * 2).coerceAtLeast(0.dp)
        val maxAllowedWidth = minOf(MaxBarWidth, availableWidth)
        val targetWidth = desiredWidth.coerceAtMost(maxAllowedWidth)

        Box(
            modifier = Modifier
                .padding(bottom = bottomPadding)
                .width(targetWidth)
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            GlassNavigationBar(
                items = items,
                selectedIndex = selectedIndex,
                onSelect = onSelect,
                backdrop = backdrop?.takeIf { isRuntimeShaderSupported() },
                defaultWindowInsetsPadding = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
