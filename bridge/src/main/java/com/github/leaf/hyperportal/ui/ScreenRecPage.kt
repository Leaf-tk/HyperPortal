// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.github.leaf.hyperportal.R
import com.github.leaf.hyperportal.data.HyperPortalPreferences
import com.github.leaf.hyperportal.screenrec.ScreenRecognitionContract
import com.github.leaf.hyperportal.screenrec.ScreenRecognitionShortcutHelper
import com.github.leaf.hyperportal.screenrec.ScreenRecognitionTriggerActivity
import com.github.leaf.hyperportal.ui.component.PortalPageScaffold
import com.github.leaf.hyperportal.ui.component.nextBlock
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

/**
 * 全屏识别（Beta）独立设置页。
 */
@Composable
fun ScreenRecPage(bottomPadding: Dp) {
    val context = LocalContext.current
    var outerBlurEnabled by remember {
        mutableStateOf(HyperPortalPreferences.getScreenRecOuterBlurEnabled(context))
    }
    var screenRecShortcutDelayMs by remember {
        mutableIntStateOf(HyperPortalPreferences.getScreenRecShortcutDelayMs(context).toInt())
    }
    var screenRecTileDelayMs by remember {
        mutableIntStateOf(HyperPortalPreferences.getScreenRecTileDelayMs(context).toInt())
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                outerBlurEnabled = HyperPortalPreferences.getScreenRecOuterBlurEnabled(context)
                screenRecShortcutDelayMs = HyperPortalPreferences.getScreenRecShortcutDelayMs(context).toInt()
                screenRecTileDelayMs = HyperPortalPreferences.getScreenRecTileDelayMs(context).toInt()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    PortalPageScaffold(title = "全屏识别 (Beta)", bottomPadding = bottomPadding) {
        item(key = "title_screen_rec_entry") {
            SmallTitle(text = "触发入口")
        }
        item(key = "card_screen_rec_entry") {
            Card(modifier = Modifier.nextBlock()) {
                ArrowPreference(
                    title = stringResource(R.string.screen_rec_pin_title),
                    summary = stringResource(R.string.screen_rec_pin_summary),
                    onClick = {
                        val msg = when (ScreenRecognitionShortcutHelper.requestPinDesktopShortcut(context)) {
                            ScreenRecognitionShortcutHelper.PinResult.REQUESTED ->
                                "已请求添加到桌面；若未出现，请开启「桌面快捷方式」权限"
                            ScreenRecognitionShortcutHelper.PinResult.UNSUPPORTED ->
                                "当前桌面不支持创建快捷方式"
                            ScreenRecognitionShortcutHelper.PinResult.FAILED ->
                                "请求失败，请检查「桌面快捷方式」权限"
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    },
                )
                ArrowPreference(
                    title = stringResource(R.string.screen_rec_trigger_title),
                    summary = stringResource(R.string.screen_rec_trigger_summary),
                    onClick = {
                        context.startActivity(
                            Intent(context, ScreenRecognitionTriggerActivity::class.java).apply {
                                action = ScreenRecognitionContract.ACTION_START_SCREEN_RECOGNITION
                            },
                        )
                    },
                )
                ArrowPreference(
                    title = stringResource(R.string.screen_rec_perm_title),
                    summary = stringResource(R.string.screen_rec_perm_summary),
                    onClick = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            ),
                        )
                    },
                )
            }
        }

        item(key = "title_screen_rec_visual") {
            SmallTitle(text = "识别视觉")
        }
        item(key = "card_screen_rec_visual") {
            Card(modifier = Modifier.nextBlock()) {
                SwitchPreference(
                    title = "未识别区域模糊",
                    summary = if (outerBlurEnabled) {
                        "对文字和图片外的区域叠加浅模糊与压暗（小布风格）"
                    } else {
                        "仅压暗未识别区域，不叠加模糊（Aicy 风格）"
                    },
                    checked = outerBlurEnabled,
                    onCheckedChange = { checked ->
                        outerBlurEnabled = checked
                        HyperPortalPreferences.setScreenRecOuterBlurEnabled(context, checked)
                    },
                )
            }
        }

        item(key = "title_screen_rec_delay") {
            SmallTitle(text = "触发延时")
        }
        item(key = "card_screen_rec_delay") {
            Card(modifier = Modifier.nextBlock()) {
                SliderPreference(
                    title = "快捷方式 / 外部触发延时",
                    summary = "$screenRecShortcutDelayMs 毫秒（等待桌面菜单或悬浮触发 UI 淡出后再截屏）",
                    value = screenRecShortcutDelayMs.toFloat(),
                    valueRange = 0f..1000f,
                    steps = 19,
                    onValueChange = { raw ->
                        val rounded = ((Math.round(raw) + 25) / 50 * 50).coerceIn(0, 1000)
                        if (rounded != screenRecShortcutDelayMs) {
                            screenRecShortcutDelayMs = rounded
                            HyperPortalPreferences.setScreenRecShortcutDelayMs(context, rounded)
                        }
                    },
                )
                SliderPreference(
                    title = "控制中心磁贴延时",
                    summary = "$screenRecTileDelayMs 毫秒（等待控制中心完全收起后再截屏）",
                    value = screenRecTileDelayMs.toFloat(),
                    valueRange = 100f..1200f,
                    steps = 21,
                    onValueChange = { raw ->
                        val rounded = ((Math.round(raw) + 25) / 50 * 50).coerceIn(100, 1200)
                        if (rounded != screenRecTileDelayMs) {
                            screenRecTileDelayMs = rounded
                            HyperPortalPreferences.setScreenRecTileDelayMs(context, rounded)
                        }
                    },
                )
            }
        }

        item(key = "bottom_spacer") {
            Spacer(Modifier.height(24.dp))
        }
    }
}
