// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.leaf.hyperportal.R
import com.github.leaf.hyperportal.ui.effect.BgEffectBackground
import com.github.leaf.hyperportal.util.rememberMiuixBlurBackdrop
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassCardDefaults
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * 关于页（底栏第 4 个 Tab）：
 * 参照 Miuix example AboutPage + OppoPods Android 适配：
 * 动态 OS3 流光背景、textureBlur 融合标题、版本号、卡片可平滑上滑至顶栏并渐隐头部。
 */
@Composable
fun AboutPage(
    bottomPadding: Dp,
    isCurrent: () -> Boolean,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val layoutDirection = LocalLayoutDirection.current
    val topAppBarScrollBehavior = MiuixScrollBehavior()
    val lazyListState = rememberLazyListState()
    val isDark = isSystemInDarkTheme()

    val blurSupported = remember { isRenderEffectSupported() }
    val effectEnabled = remember { blurSupported && isRuntimeShaderSupported() }
    val barBlurBackdrop = rememberMiuixBlurBackdrop()
    val headerBackdrop = rememberMiuixBlurBackdrop()

    val scrollProgress by remember {
        derivedStateOf {
            when {
                lazyListState.firstVisibleItemIndex > 0 -> 1f
                else -> {
                    val spacer = lazyListState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "logoSpacer" }
                    if (spacer != null && spacer.size > 0) {
                        (lazyListState.firstVisibleItemScrollOffset.toFloat() / spacer.size).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                }
            }
        }
    }

    val logoBlend = remember(isDark) {
        if (isDark) {
            listOf(
                BlendColorEntry(Color(0xe6a1a1a1), BlurBlendMode.ColorDodge),
                BlendColorEntry(Color(0x4de6e6e6), BlurBlendMode.LinearLight),
                BlendColorEntry(Color(0xff1af500), BlurBlendMode.Lab),
            )
        } else {
            listOf(
                BlendColorEntry(Color(0xcc4a4a4a), BlurBlendMode.ColorBurn),
                BlendColorEntry(Color(0xff4f4f4f), BlurBlendMode.LinearLight),
                BlendColorEntry(Color(0xff1af200), BlurBlendMode.Lab),
            )
        }
    }

    val versionText = remember(context) { resolveVersionText(context) }
    var logoHeightPx by remember { mutableIntStateOf(0) }

    Scaffold(
        popupHost = {},
        topBar = {
            GlassTopAppBar(
                backdrop = barBlurBackdrop,
                progressiveBlur = barBlurBackdrop != null,
                expandable = false,
                title = "关于",
                scrollBehavior = topAppBarScrollBehavior,
                titleAlpha = { ((scrollProgress - 0.35f) / 0.65f).coerceIn(0f, 1f) },
                backgroundAlpha = { if (scrollProgress >= 1f) 1f else 0f },
                isContentScrolled = lazyListState.canScrollBackward,
            )
        },
        contentWindowInsets = WindowInsets.systemBars
            .add(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        val scrollPadding = PaddingValues(
            start = innerPadding.calculateStartPadding(layoutDirection),
            top = innerPadding.calculateTopPadding(),
            end = innerPadding.calculateEndPadding(layoutDirection),
        )
        val logoContentPadding = PaddingValues(
            start = innerPadding.calculateStartPadding(layoutDirection),
            top = innerPadding.calculateTopPadding() + 92.dp,
            end = innerPadding.calculateEndPadding(layoutDirection),
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (barBlurBackdrop != null) Modifier.layerBackdrop(barBlurBackdrop) else Modifier),
        ) {
            BgEffectBackground(
                dynamicBackground = effectEnabled,
                playing = isCurrent(),
                isFullSize = true,
                effectBackground = effectEnabled,
                modifier = Modifier.fillMaxSize(),
                bgModifier = if (headerBackdrop != null) Modifier.layerBackdrop(headerBackdrop) else Modifier,
                alpha = { 1f - scrollProgress },
            ) {
                Layout(
                    modifier = Modifier.fillMaxSize(),
                    content = {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(logoContentPadding),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(88.dp)
                                    .graphicsLayer {
                                        val iconProgress = ((scrollProgress - 0.35f) / 0.15f).coerceIn(0f, 1f)
                                        alpha = 1f - iconProgress
                                        scaleX = 1f - (iconProgress * 0.05f)
                                        scaleY = 1f - (iconProgress * 0.05f)
                                    }
                                    .squircleClip(24.dp),
                            ) {
                                Image(
                                    painter = painterResource(R.drawable.ic_launcher_background),
                                    contentDescription = null,
                                    modifier = Modifier.requiredSize(132.dp),
                                )
                                Image(
                                    painter = painterResource(R.drawable.ic_launcher_foreground),
                                    contentDescription = stringResource(R.string.app_name),
                                    modifier = Modifier.requiredSize(132.dp),
                                )
                            }
                            Text(
                                modifier = Modifier
                                    .padding(top = 12.dp, bottom = 5.dp)
                                    .graphicsLayer {
                                        val nameProgress = ((scrollProgress - 0.20f) / 0.15f).coerceIn(0f, 1f)
                                        alpha = 1f - nameProgress
                                        scaleX = 1f - (nameProgress * 0.05f)
                                        scaleY = 1f - (nameProgress * 0.05f)
                                    }
                                    .then(
                                        if (headerBackdrop != null && blurSupported) {
                                            Modifier.textureBlur(
                                                backdrop = headerBackdrop,
                                                shape = RoundedCornerShape(16.dp),
                                                blurRadius = 100f,
                                                colors = BlurColors(blendColors = logoBlend),
                                                contentBlendMode = BlendMode.DstIn,
                                                enabled = true,
                                            )
                                        } else {
                                            Modifier
                                        },
                                    ),
                                text = stringResource(R.string.app_name),
                                color = MiuixTheme.colorScheme.onBackground,
                                fontWeight = FontWeight.Bold,
                                fontSize = 35.sp,
                            )
                            Text(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        val versionProgress = ((scrollProgress - 0.05f) / 0.15f).coerceIn(0f, 1f)
                                        alpha = 1f - versionProgress
                                        scaleX = 1f - (versionProgress * 0.05f)
                                        scaleY = 1f - (versionProgress * 0.05f)
                                    },
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                text = versionText,
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center,
                            )
                        }

                        LazyColumn(
                            state = lazyListState,
                            modifier = Modifier
                                .fillMaxSize()
                                .scrollEndHaptic()
                                .overScrollVertical()
                                .nestedScroll(topAppBarScrollBehavior.nestedScrollConnection),
                            contentPadding = scrollPadding,
                            overscrollEffect = null,
                        ) {
                            item(key = "logoSpacer") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .layout { measurable, constraints ->
                                            val totalHeight = (
                                                logoHeightPx -
                                                    scrollPadding.calculateTopPadding().roundToPx() +
                                                    126.dp.roundToPx()
                                                ).coerceAtLeast(0)
                                            val placeable = measurable.measure(
                                                constraints.copy(minHeight = totalHeight, maxHeight = totalHeight),
                                            )
                                            layout(placeable.width, placeable.height) {
                                                placeable.place(0, 0)
                                            }
                                        },
                                )
                            }

                            item(key = "aboutContent") {
                                Box {
                                    Spacer(Modifier.fillParentMaxHeight())
                                    Column(
                                        modifier = Modifier.padding(bottom = bottomPadding + 24.dp),
                                    ) {
                                        GlassCard(
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            colors = GlassCardDefaults.colors(
                                                color = if (effectEnabled) {
                                                    GlassCardDefaults.color()
                                                } else {
                                                    MiuixTheme.colorScheme.surfaceContainer
                                                },
                                            ),
                                        ) {
                                            ArrowPreference(
                                                title = "项目源码",
                                                summary = "Leaf-tk/HyperPortal",
                                                endActions = {
                                                    Text(
                                                        text = "GitHub",
                                                        fontSize = MiuixTheme.textStyles.body2.fontSize,
                                                        color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                                                    )
                                                },
                                                onClick = {
                                                    openUrlSafe(uriHandler, "https://github.com/Leaf-tk/HyperPortal")
                                                },
                                            )
                                        }

                                        GlassCard(
                                            modifier = Modifier
                                                .padding(horizontal = 12.dp)
                                                .padding(top = 12.dp),
                                            colors = GlassCardDefaults.colors(
                                                color = if (effectEnabled) {
                                                    GlassCardDefaults.color()
                                                } else {
                                                    MiuixTheme.colorScheme.surfaceContainer
                                                },
                                            ),
                                        ) {
                                            ArrowPreference(
                                                title = "许可证",
                                                endActions = {
                                                    Text(
                                                        text = "GPL-3.0-or-later",
                                                        fontSize = MiuixTheme.textStyles.body2.fontSize,
                                                        color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                                                    )
                                                },
                                                onClick = {
                                                    openUrlSafe(uriHandler, "https://www.gnu.org/licenses/gpl-3.0.html")
                                                },
                                            )
                                            ArrowPreference(
                                                title = "开放源代码许可",
                                                summary = "查看项目所使用的开源库与代码许可声明",
                                                onClick = {
                                                    context.startActivity(
                                                        Intent(context, OpenSourceLicensesActivity::class.java),
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                ) { measurables, constraints ->
                    val relaxed = constraints.copy(minWidth = 0, minHeight = 0)
                    val logoPlaceable = measurables[0].measure(relaxed)
                    if (logoHeightPx != logoPlaceable.height) {
                        logoHeightPx = logoPlaceable.height
                    }
                    val listPlaceable = measurables[1].measure(relaxed)
                    val width = constraints.constrainWidth(maxOf(logoPlaceable.width, listPlaceable.width))
                    val height = constraints.constrainHeight(maxOf(logoPlaceable.height, listPlaceable.height))
                    layout(width, height) {
                        logoPlaceable.placeRelative(0, 0)
                        listPlaceable.placeRelative(0, 0)
                    }
                }
            }
        }
    }
}

private fun resolveVersionText(context: Context): String = try {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    "v${info.versionName} (${info.longVersionCode})"
} catch (_: Throwable) {
    "未知"
}

internal fun openUrlSafe(uriHandler: UriHandler, url: String) {
    try {
        uriHandler.openUri(url)
    } catch (_: Throwable) {
    }
}
