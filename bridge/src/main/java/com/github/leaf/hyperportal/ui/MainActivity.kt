// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.computedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.github.leaf.hyperportal.ui.component.DynamicGlassNavigationBar
import com.github.leaf.hyperportal.util.LocalPageBackdrop
import com.github.leaf.hyperportal.util.rememberMiuixBlurBackdrop
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AiScan
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * 外壳：四个 Tab（首页 / 拖拽分享 / 全屏识别 / 关于），底部居中自适应宽度的悬浮 Glass 导航栏。
 *
 * 外层 Scaffold 持有 MiuixPopupHost（供页面内 GlassDropdownPreference / GlassDialog 使用，
 * 避免浮层被录进 pageBackdrop 触发自采样）；内层 Scaffold 传入 popupHost = {} 并托管底栏。
 */
class MainActivity : ComponentActivity() {

    private var resumeEpoch by mutableStateOf(0)

    override fun onResume() {
        super.onResume()
        resumeEpoch++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val controller = remember { ThemeController(ColorSchemeMode.System) }
            MiuixTheme(controller = controller) {
                HyperPortalMainScreen(resumeKey = resumeEpoch)
            }
        }
    }
}

@Composable
private fun HyperPortalMainScreen(resumeKey: Int) {
    val pagerState = rememberPagerState(pageCount = { 4 })
    var selectedIndex by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val navItems = remember {
        listOf(
            GlassNavigationItem(
                icon = MiuixIcons.Symbol.HomeScreen.toImageVector(),
                label = "首页",
            ),
            GlassNavigationItem(
                icon = MiuixIcons.Symbol.Share.toImageVector(),
                label = "拖拽分享",
            ),
            GlassNavigationItem(
                icon = MiuixIcons.Symbol.AiScan.toImageVector(),
                label = "全屏识别",
            ),
            GlassNavigationItem(
                icon = MiuixIcons.Symbol.Info.toImageVector(),
                label = "关于",
            ),
        )
    }

    LaunchedEffect(pagerState.currentPage) {
        if (selectedIndex != pagerState.currentPage) {
            selectedIndex = pagerState.currentPage
        }
    }

    val onHomePage = remember { computedStateOf { pagerState.currentPage == 0 } }
    val isHomeCurrent: () -> Boolean = remember(onHomePage) { { onHomePage.value } }
    val onAboutPage = remember { computedStateOf { pagerState.currentPage == 3 } }
    val isAboutCurrent: () -> Boolean = remember(onAboutPage) { { onAboutPage.value } }

    val surfaceColor = MiuixTheme.colorScheme.surface
    val pageBackdrop = rememberMiuixBlurBackdrop()
    val navBackdrop = rememberMiuixBlurBackdrop()

    fun goToPage(index: Int) {
        if (index == selectedIndex) return
        selectedIndex = index
        scope.launch { pagerState.animateScrollToPage(index) }
    }

    BackHandler(enabled = selectedIndex != 0) { goToPage(0) }

    Scaffold(
        containerColor = Color.Transparent,
    ) {
        CompositionLocalProvider(LocalPageBackdrop provides pageBackdrop) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (pageBackdrop != null) Modifier.layerBackdrop(pageBackdrop) else Modifier),
            ) {
                Scaffold(
                    popupHost = {},
                    bottomBar = {
                        DynamicGlassNavigationBar(
                            items = navItems,
                            selectedIndex = selectedIndex,
                            onSelect = ::goToPage,
                            backdrop = navBackdrop,
                        )
                    },
                ) { globalPadding ->
                    val navBarHeight = globalPadding.calculateBottomPadding()
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (navBackdrop != null) Modifier.layerBackdrop(navBackdrop) else Modifier)
                            .background(surfaceColor),
                    ) {
                        HorizontalPager(
                            state = pagerState,
                            beyondViewportPageCount = 1,
                            overscrollEffect = null,
                            modifier = Modifier.fillMaxSize(),
                        ) { page ->
                            when (page) {
                                0 -> HomePage(
                                    bottomPadding = navBarHeight,
                                    resumeKey = resumeKey,
                                    isCurrent = isHomeCurrent,
                                )

                                1 -> DragSharePage(bottomPadding = navBarHeight)

                                2 -> ScreenRecPage(bottomPadding = navBarHeight)

                                else -> AboutPage(
                                    bottomPadding = navBarHeight,
                                    isCurrent = isAboutCurrent,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
