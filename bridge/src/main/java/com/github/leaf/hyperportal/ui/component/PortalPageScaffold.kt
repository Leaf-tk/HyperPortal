// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ui.component

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.leaf.hyperportal.util.rememberMiuixBlurBackdrop
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * 每个分页共用的页面骨架：GlassTopAppBar（渐进模糊）+ 一条可以滚到顶栏底下的 LazyColumn。
 *
 * 传入 popupHost = {} 保证页面内的 GlassDropdownPreference / GlassDialog 提升至
 * MainActivity 外层 Scaffold 宿主，绝不会落入 pageBackdrop 导致自采样。
 */
@Composable
fun PortalPageScaffold(
    title: String,
    bottomPadding: Dp,
    actions: @Composable (RowScope.() -> Unit) = {},
    content: LazyListScope.() -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val backdrop = rememberMiuixBlurBackdrop()
    val layoutDirection = LocalLayoutDirection.current

    Scaffold(
        popupHost = {},
        topBar = {
            GlassTopAppBar(
                title = title,
                scrollBehavior = scrollBehavior,
                progressiveBlur = true,
                backdrop = backdrop,
                actions = actions,
            )
        },
        contentWindowInsets = WindowInsets.systemBars
            .add(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                start = innerPadding.calculateStartPadding(layoutDirection),
                top = innerPadding.calculateTopPadding(),
                end = innerPadding.calculateEndPadding(layoutDirection),
                bottom = innerPadding.calculateBottomPadding() + bottomPadding,
            ),
            overscrollEffect = null,
            content = content,
        )
    }
}

/** 页面里每个块共用的间距：第一块 12 全周，之后每块左右 12、下方 12。 */
fun Modifier.firstBlock(): Modifier = padding(12.dp)

fun Modifier.nextBlock(): Modifier = padding(horizontal = 12.dp).padding(bottom = 12.dp)
