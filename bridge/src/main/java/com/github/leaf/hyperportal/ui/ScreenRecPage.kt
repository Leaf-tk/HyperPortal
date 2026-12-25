// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ui

import android.content.Context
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
import com.github.leaf.hyperportal.util.LocalPageBackdrop
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

/**
 * 全屏识别（Beta）独立设置页。
 */
@Composable
fun ScreenRecPage(bottomPadding: Dp) {
    val context = LocalContext.current
    val pageBackdrop = LocalPageBackdrop.current
    var ocrEngine by remember {
        mutableStateOf(HyperPortalPreferences.getScreenRecOcrEngine(context))
    }
    var outerBlurEnabled by remember {
        mutableStateOf(HyperPortalPreferences.getScreenRecOuterBlurEnabled(context))
    }
    var triggerHapticEnabled by remember {
        mutableStateOf(HyperPortalPreferences.getScreenRecTriggerHaptic(context))
    }
    var screenRecShortcutDelayMs by remember {
        mutableIntStateOf(HyperPortalPreferences.getScreenRecShortcutDelayMs(context).toInt())
    }
    var screenRecTileDelayMs by remember {
        mutableIntStateOf(HyperPortalPreferences.getScreenRecTileDelayMs(context).toInt())
    }
    var navLongPressEnabled by remember {
        mutableStateOf(HyperPortalPreferences.getScreenRecNavLongPress(context))
    }
    var navDoubleClickEnabled by remember {
        mutableStateOf(HyperPortalPreferences.getScreenRecNavDoubleClick(context))
    }
    var sysNavLongPress by remember {
        mutableStateOf(readSecureSetting(context, "NavLongPress"))
    }
    var sysNavDoubleClick by remember {
        mutableStateOf(readSecureSetting(context, "NavDoubleClick"))
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ocrEngine = HyperPortalPreferences.getScreenRecOcrEngine(context)
                outerBlurEnabled = HyperPortalPreferences.getScreenRecOuterBlurEnabled(context)
                triggerHapticEnabled = HyperPortalPreferences.getScreenRecTriggerHaptic(context)
                screenRecShortcutDelayMs = HyperPortalPreferences.getScreenRecShortcutDelayMs(context).toInt()
                screenRecTileDelayMs = HyperPortalPreferences.getScreenRecTileDelayMs(context).toInt()
                navLongPressEnabled = HyperPortalPreferences.getScreenRecNavLongPress(context)
                navDoubleClickEnabled = HyperPortalPreferences.getScreenRecNavDoubleClick(context)
                sysNavLongPress = readSecureSetting(context, "NavLongPress")
                sysNavDoubleClick = readSecureSetting(context, "NavDoubleClick")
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

        item(key = "title_screen_rec_nav_gesture") {
            SmallTitle(text = "小白条手势唤醒")
        }
        item(key = "card_screen_rec_nav_gesture") {
            Card(modifier = Modifier.nextBlock()) {
                val longBound = isVoiceAssistGestureBound(sysNavLongPress)
                val doubleBound = isVoiceAssistGestureBound(sysNavDoubleClick)
                SwitchPreference(
                    title = "长按小白条唤醒",
                    summary = when {
                        !longBound ->
                            "接管系统「导航条长按」直接触发全屏识别（当前系统未设为超级小爱 / 小爱识屏，请先在下方设置中开启）"
                        navLongPressEnabled ->
                            "已接管系统「导航条长按」（系统当前：$sysNavLongPress），长按小白条零延时触发全屏识别"
                        else ->
                            "开启后将接管系统「导航条长按」（系统当前：$sysNavLongPress）以触发全屏识别"
                    },
                    checked = navLongPressEnabled,
                    onCheckedChange = { checked ->
                        navLongPressEnabled = checked
                        HyperPortalPreferences.setScreenRecNavLongPress(context, checked)
                    },
                )
                SwitchPreference(
                    title = "双击小白条唤醒",
                    summary = when {
                        !doubleBound ->
                            "接管系统「导航条双击」直接触发全屏识别（当前系统未设为超级小爱 / 小爱识屏，请先在下方设置中开启）"
                        navDoubleClickEnabled ->
                            "已接管系统「导航条双击」（系统当前：$sysNavDoubleClick），双击小白条零延时触发全屏识别"
                        else ->
                            "开启后将接管系统「导航条双击」（系统当前：$sysNavDoubleClick）以触发全屏识别"
                    },
                    checked = navDoubleClickEnabled,
                    onCheckedChange = { checked ->
                        navDoubleClickEnabled = checked
                        HyperPortalPreferences.setScreenRecNavDoubleClick(context, checked)
                    },
                )
                ArrowPreference(
                    title = "打开系统导航方式设置",
                    summary = "先将系统「导航条长按 / 双击」设为超级小爱或小爱识屏，再开启上方接管开关（首次启用需重启系统框架生效）",
                    onClick = {
                        val opened = runCatching {
                            context.startActivity(Intent("com.miui.home.action.navigation_bar_type_settings"))
                        }.isSuccess
                        if (!opened) {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_SETTINGS))
                            }
                        }
                    },
                )
            }
        }

        item(key = "title_screen_rec_engine") {
            SmallTitle(text = "识别引擎")
        }
        item(key = "card_screen_rec_engine") {
            Card(modifier = Modifier.nextBlock()) {
                GlassDropdownPreference(
                    title = "OCR 文字识别引擎",
                    summary = if (ocrEngine == HyperPortalPreferences.OCR_ENGINE_AICR) {
                        "小米 AICR（系统引擎，主要支持中 / 英）"
                    } else {
                        "Google ML Kit（内置离线，支持中 / 日 / 韩 / 英）"
                    },
                    items = listOf("Google ML Kit（内置离线）", "小米 AICR（系统引擎）"),
                    selectedIndex = if (ocrEngine == HyperPortalPreferences.OCR_ENGINE_AICR) 1 else 0,
                    backdrop = pageBackdrop,
                    onSelectedIndexChange = { index ->
                        val nextEngine = if (index == 1) {
                            HyperPortalPreferences.OCR_ENGINE_AICR
                        } else {
                            HyperPortalPreferences.OCR_ENGINE_MLKIT
                        }
                        ocrEngine = nextEngine
                        HyperPortalPreferences.setScreenRecOcrEngine(context, nextEngine)
                    },
                )
            }
        }

        item(key = "title_screen_rec_visual") {
            SmallTitle(text = "视觉与反馈")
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
                SwitchPreference(
                    title = "触发时振动反馈",
                    summary = if (triggerHapticEnabled) {
                        "进入全屏识别时触发一次短促振动反馈"
                    } else {
                        "触发全屏识别时不振动"
                    },
                    checked = triggerHapticEnabled,
                    onCheckedChange = { checked ->
                        triggerHapticEnabled = checked
                        HyperPortalPreferences.setScreenRecTriggerHaptic(context, checked)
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

private fun readSecureSetting(context: Context, key: String): String = try {
    Settings.Secure.getString(context.contentResolver, key).orEmpty()
} catch (_: Throwable) {
    ""
}

private fun isVoiceAssistGestureBound(raw: String): Boolean =
    raw.isNotEmpty() && !raw.equals("None", ignoreCase = true) && raw.contains("VoiceAssistant", ignoreCase = true)
