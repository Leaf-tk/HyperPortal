// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.github.leaf.hyperportal.util.rememberMiuixBlurBackdrop
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private data class OpenSourceEntry(
    val id: String,
    val name: String,
    val versionOrScope: String,
    val license: String,
    val description: String,
    val url: String,
)

private val OpenSourceEntries = listOf(
    OpenSourceEntry(
        id = "miuix",
        name = "Miuix",
        versionOrScope = "top.yukonga.miuix.kmp:* · 0.9.5-rc06",
        license = "Apache License 2.0",
        description = "UI 组件库、Glass/Blur 材质、符号图标与关于页流光效果参考",
        url = "https://github.com/compose-miuix-ui/miuix",
    ),
    OpenSourceEntry(
        id = "libxposed",
        name = "libxposed API & Service",
        versionOrScope = "io.github.libxposed:api, service · 102.0.0",
        license = "Apache License 2.0",
        description = "现代 Xposed 模块接口与运行状态服务",
        url = "https://github.com/libxposed/api",
    ),
    OpenSourceEntry(
        id = "androidx-activity-compose",
        name = "AndroidX Activity Compose",
        versionOrScope = "androidx.activity:activity-compose · 1.13.0",
        license = "Apache License 2.0",
        description = "Android Activity 与 Jetpack Compose 集成层",
        url = "https://developer.android.com/jetpack/androidx/releases/activity",
    ),
    OpenSourceEntry(
        id = "compose-material3",
        name = "Jetpack Compose Material 3 & Icons",
        versionOrScope = "material3 1.4.0 · material-icons-extended 1.7.8",
        license = "Apache License 2.0",
        description = "Compose 基础组件与扩展图标库",
        url = "https://developer.android.com/jetpack/androidx/releases/compose-material3",
    ),
    OpenSourceEntry(
        id = "kotlin-coroutines",
        name = "Kotlin & kotlinx.coroutines",
        versionOrScope = "Kotlin 2.5.0 · coroutines-android 1.11.0",
        license = "Apache License 2.0",
        description = "Kotlin 语言运行时与异步协程框架",
        url = "https://github.com/Kotlin/kotlinx.coroutines",
    ),
    OpenSourceEntry(
        id = "mlkit-text-recognition",
        name = "Google ML Kit Text Recognition v2",
        versionOrScope = "com.google.mlkit:text-recognition-japanese, text-recognition-korean · 16.0.1",
        license = "Google APIs Terms of Service / Apache License 2.0 (SDK)",
        description = "内置离线多语种文字识别引擎（中 / 日 / 韩 / 拉丁单次推理）",
        url = "https://developers.google.com/ml-kit/vision/text-recognition/v2",
    ),
    OpenSourceEntry(
        id = "zxing",
        name = "ZXing (Zebra Crossing)",
        versionOrScope = "com.google.zxing:core · 3.5.3",
        license = "Apache License 2.0",
        description = "本地二维码识别与解码",
        url = "https://github.com/zxing/zxing",
    ),
    OpenSourceEntry(
        id = "cppjieba",
        name = "cppjieba",
        versionOrScope = "C++17 JNI & 中文分词词典",
        license = "MIT License · Copyright (c) 2013 yanyiwu",
        description = "离线中文分词引擎与词库",
        url = "https://github.com/yanyiwu/cppjieba",
    ),
    OpenSourceEntry(
        id = "shortx-fluid-cloud",
        name = "shortx-Fluid_Cloud",
        versionOrScope = "智能规则引擎与规则集参考",
        license = "详见上游仓库许可声明",
        description = "智能内容匹配逻辑与 smart_rules.json 规则参考",
        url = "https://github.com/nyehueh/shortx-Fluid_Cloud",
    ),
    OpenSourceEntry(
        id = "oppopods",
        name = "OppoPods",
        versionOrScope = "动态悬浮底栏与流光背景参考",
        license = "详见上游仓库许可声明",
        description = "DynamicGlassNavigationBar 及 Android 端 Miuix 流光背景适配参考",
        url = "https://github.com/Leaf-lsgtky/OppoPods",
    ),
    OpenSourceEntry(
        id = "junit4",
        name = "JUnit 4",
        versionOrScope = "junit:junit · 4.13.2",
        license = "Eclipse Public License 1.0",
        description = "单元测试框架",
        url = "https://junit.org/junit4/",
    ),
)

class OpenSourceLicensesActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val controller = remember { ThemeController(ColorSchemeMode.System) }
            MiuixTheme(controller = controller) {
                OpenSourceLicensesScreen(onClose = { finish() })
            }
        }
    }
}

@Composable
private fun OpenSourceLicensesScreen(onClose: () -> Unit) {
    val scrollBehavior = MiuixScrollBehavior()
    val backdrop = rememberMiuixBlurBackdrop()
    val layoutDirection = LocalLayoutDirection.current
    val uriHandler = LocalUriHandler.current

    Scaffold(
        topBar = {
            GlassTopAppBar(
                title = "开放源代码许可",
                scrollBehavior = scrollBehavior,
                progressiveBlur = true,
                backdrop = backdrop,
                navigationIcon = {
                    GlassIconButton(onClick = onClose) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronBackward),
                            contentDescription = "返回",
                            modifier = Modifier.size(28.dp),
                        )
                    }
                },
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
                bottom = innerPadding.calculateBottomPadding() + 24.dp,
            ),
            overscrollEffect = null,
        ) {
            items(OpenSourceEntries, key = { it.id }) { entry ->
                Card(
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .padding(top = 12.dp),
                ) {
                    ArrowPreference(
                        title = entry.name,
                        summary = "${entry.versionOrScope}\n${entry.license}\n${entry.description}",
                        onClick = { openUrlSafe(uriHandler, entry.url) },
                    )
                }
            }
            item(key = "bottom_spacer") {
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
