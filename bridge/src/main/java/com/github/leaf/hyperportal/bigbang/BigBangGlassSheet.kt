// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.bigbang

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Book
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Cut
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.icon.symbol.Translate
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * Miuix 0.9.5-rc06 GlassBottomSheet style for text extraction, BigBang word segmentation,
 * and image OCR results. Retains full parity with the classic Smartisan BigBang overlay
 * (tap & swipe word selection, split-to-chars, edit, copy, search, dictionary, translate, share).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BigBangGlassContent(
    tokens: List<BigBangToken>,
    isLoading: Boolean,
    originalText: String,
    isEditing: Boolean,
    editedText: String,
    transferDockMode: Boolean,
    selectedIds: Set<Int>,
    onSelectedIdsChange: (Set<Int>) -> Unit,
    onDismissFinished: () -> Unit,
    onToggleEdit: (String) -> Unit,
    onCommitEdit: (String) -> Unit,
    onDone: (String) -> Unit,
    onCopy: (String) -> Unit,
    onSearchWeb: (String) -> Unit,
    onSearchDict: (String) -> Unit,
    onTranslate: (String) -> Unit,
    onShare: (String) -> Unit,
    onSplitSelected: () -> Unit,
) {
    val controller = remember { ThemeController(ColorSchemeMode.System) }
    MiuixTheme(controller = controller) {
        var sheetVisible by remember { mutableStateOf(false) }
        val scrollState = rememberScrollState()
        val requestDismiss = { sheetVisible = false }

        LaunchedEffect(Unit) { sheetVisible = true }

        val selectedText = remember(tokens, selectedIds, originalText) {
            BigBangGlassModel.extractSelectedText(tokens, selectedIds, originalText)
        }
        val activeText = if (selectedIds.isNotEmpty()) selectedText else originalText
        val allSelected = tokens.isNotEmpty() && selectedIds.size >= tokens.size
        val canSplit = remember(tokens, selectedIds) {
            BigBangGlassModel.canSplitSelection(tokens, selectedIds)
        }

        val currentSelectedIds by rememberUpdatedState(selectedIds)
        val currentOnSelectedIdsChange by rememberUpdatedState(onSelectedIdsChange)

        val editState = key(isEditing, editedText) {
            rememberTextFieldState(initialText = editedText)
        }

        val title = when {
            isEditing -> "编辑文本"
            transferDockMode -> "中转站文本"
            else -> "文本分词"
        }

        Scaffold(containerColor = Color.Transparent) {
            // Keep GlassBottomSheet unconditionally composed so SheetMotion.Glass exit animation finishes.
            GlassBottomSheet(
                show = sheetVisible,
                onDismissRequest = requestDismiss,
                onDismissFinished = onDismissFinished,
                backdrop = null,
                progressiveBlur = true,
                scrollOffset = { scrollState.value.toFloat() },
                title = title,
                startAction = {
                    GlassIconButton(onClick = requestDismiss) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                            contentDescription = "关闭",
                            modifier = Modifier.size(28.dp),
                        )
                    }
                },
                endAction = {
                    if (isEditing) {
                        GlassIconButton(
                            onClick = { onCommitEdit(editState.text.toString()) },
                        ) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                                contentDescription = "完成",
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    } else if (transferDockMode) {
                        GlassIconButton(
                            onClick = { onDone(originalText) },
                        ) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                                contentDescription = "保存",
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    } else {
                        GlassIconButton(
                            onClick = { onToggleEdit(originalText) },
                        ) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Edit),
                                contentDescription = "编辑",
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }
                },
                headerBottomContent = {
                    if (!isEditing && !isLoading && tokens.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (selectedIds.isNotEmpty()) {
                                    "已选 ${selectedText.length} 字 · 点击或滑动继续选词"
                                } else {
                                    "点击或滑动选词 · 共 ${tokens.size} 词"
                                },
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (selectedIds.isNotEmpty()) {
                                Text(
                                    text = "清空",
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clickable { onSelectedIdsChange(emptySet()) }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 620.dp)
                        .navigationBarsPadding(),
                ) {
                    if (isEditing) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(innerPadding),
                        ) {
                            GlassTextField(
                                state = editState,
                                label = "编辑文本",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 180.dp, max = 340.dp),
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                TextButton(
                                    text = "取消",
                                    onClick = { onToggleEdit(originalText) },
                                    colors = ButtonDefaults.textButtonColors(),
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    text = if (transferDockMode) "保存" else "完成分词",
                                    onClick = { onCommitEdit(editState.text.toString()) },
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(scrollState)
                                .padding(innerPadding),
                        ) {
                            if (isLoading) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 48.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    InfiniteProgressIndicator()
                                }
                            } else {
                                TokenChipCloud(
                                    tokens = tokens,
                                    selectedIds = selectedIds,
                                    onSelectedIdsChange = { next -> currentOnSelectedIdsChange(next) },
                                    getCurrentSelectedIds = { currentSelectedIds },
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        AnimatedVisibility(
                            visible = selectedIds.isNotEmpty() && selectedText.isNotBlank(),
                            enter = expandVertically(
                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            ) + fadeIn(),
                            exit = shrinkVertically(
                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            ) + fadeOut(),
                        ) {
                            GlassCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 10.dp),
                                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = selectedText,
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            insideMargin = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SheetActionItem(
                                    symbol = MiuixIcons.Symbol.Copy,
                                    label = "复制",
                                    enabled = activeText.isNotBlank(),
                                    onClick = { onCopy(activeText) },
                                    modifier = Modifier.weight(1f),
                                )
                                SheetActionItem(
                                    symbol = MiuixIcons.Symbol.Cut,
                                    label = "拆字",
                                    enabled = canSplit,
                                    onClick = onSplitSelected,
                                    modifier = Modifier.weight(1f),
                                )
                                SheetActionItem(
                                    symbol = MiuixIcons.Symbol.Search,
                                    label = "搜索",
                                    enabled = activeText.isNotBlank(),
                                    onClick = { onSearchWeb(activeText) },
                                    modifier = Modifier.weight(1f),
                                )
                                SheetActionItem(
                                    symbol = MiuixIcons.Symbol.Book,
                                    label = "词典",
                                    enabled = activeText.isNotBlank(),
                                    onClick = { onSearchDict(activeText) },
                                    modifier = Modifier.weight(1f),
                                )
                                SheetActionItem(
                                    symbol = MiuixIcons.Symbol.Translate,
                                    label = "翻译",
                                    enabled = activeText.isNotBlank(),
                                    onClick = { onTranslate(activeText) },
                                    modifier = Modifier.weight(1f),
                                )
                                SheetActionItem(
                                    symbol = MiuixIcons.Symbol.Share,
                                    label = "分享",
                                    enabled = activeText.isNotBlank(),
                                    onClick = { onShare(activeText) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            TextButton(
                                text = if (allSelected) "取消全选" else "全选",
                                onClick = {
                                    if (allSelected) {
                                        onSelectedIdsChange(emptySet())
                                    } else {
                                        onSelectedIdsChange(tokens.map { it.id }.toSet())
                                    }
                                },
                                colors = ButtonDefaults.textButtonColors(),
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                text = if (selectedIds.isNotEmpty()) "复制选中" else "复制全文",
                                onClick = { onCopy(activeText) },
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TokenChipCloud(
    tokens: List<BigBangToken>,
    selectedIds: Set<Int>,
    onSelectedIdsChange: (Set<Int>) -> Unit,
    getCurrentSelectedIds: () -> Set<Int>,
) {
    val paragraphs = remember(tokens) { BigBangGlassModel.groupParagraphs(tokens) }
    val chipBounds = remember(tokens) { mutableStateMapOf<Int, Rect>() }
    var containerCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val haptic = LocalHapticFeedback.current

    fun findTokenAt(pos: androidx.compose.ui.geometry.Offset): Int? {
        for ((id, rect) in chipBounds) {
            if (rect.contains(pos)) return id
        }
        return null
    }

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(12.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { containerCoords = it }
                .pointerInput(tokens) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startId = findTokenAt(down.position) ?: return@awaitEachGesture
                        val startSelected = startId in getCurrentSelectedIds()
                        val selectMode = !startSelected
                        var working = getCurrentSelectedIds().toMutableSet()
                        var lastHitId = startId
                        if (selectMode) working.add(startId) else working.remove(startId)
                        onSelectedIdsChange(working.toSet())
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)

                        val pointerId = down.id
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) break
                            val hitId = findTokenAt(change.position)
                            if (hitId != null && hitId != lastHitId) {
                                lastHitId = hitId
                                val next = getCurrentSelectedIds().toMutableSet()
                                val changed = if (selectMode) next.add(hitId) else next.remove(hitId)
                                if (changed) {
                                    onSelectedIdsChange(next.toSet())
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                change.consume()
                            }
                        }
                    }
                },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            paragraphs.forEachIndexed { pIdx, paraTokens ->
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    paraTokens.forEach { token ->
                        WordChip(
                            token = token,
                            selected = token.id in selectedIds,
                            modifier = Modifier.onGloballyPositioned { coords ->
                                val root = containerCoords ?: return@onGloballyPositioned
                                if (root.isAttached && coords.isAttached) {
                                    chipBounds[token.id] = root.localBoundingBoxOf(coords, clipBounds = false)
                                }
                            },
                        )
                    }
                }
                if (pIdx < paragraphs.lastIndex) {
                    Spacer(modifier = Modifier.height(2.dp))
                }
            }
        }
    }
}

@Composable
private fun WordChip(
    token: BigBangToken,
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    val bgTarget = when {
        selected -> MiuixTheme.colorScheme.primary
        token.isPunctuation -> MiuixTheme.colorScheme.surfaceVariant
        else -> MiuixTheme.colorScheme.secondaryContainer
    }
    val fgTarget = when {
        selected -> MiuixTheme.colorScheme.onPrimary
        token.isPunctuation -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        else -> MiuixTheme.colorScheme.onSurface
    }
    val bgColor by animateColorAsState(
        targetValue = bgTarget,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "chip_bg",
    )
    val fgColor by animateColorAsState(
        targetValue = fgTarget,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "chip_fg",
    )
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.0f else 0.985f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "chip_scale",
    )

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .squircleSurface(
                color = bgColor,
                cornerRadius = 10.dp,
            )
            .padding(
                horizontal = if (token.isPunctuation) 8.dp else 11.dp,
                vertical = 6.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = token.text,
            style = MiuixTheme.textStyles.body1,
            color = fgColor,
        )
    }
}

@Composable
private fun SheetActionItem(
    symbol: VariableSymbol,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val alpha = if (enabled) 1f else 0.38f
    val tint = MiuixTheme.colorScheme.onSurface.copy(alpha = alpha)
    Column(
        modifier = modifier
            .squircleSurface(color = Color.Transparent, cornerRadius = 12.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            painter = rememberSymbolPainter(symbol),
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = tint,
            maxLines = 1,
        )
    }
}
