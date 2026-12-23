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
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.github.leaf.hyperportal.R
import com.github.leaf.hyperportal.bigbang.TextSegmenter
import com.github.leaf.hyperportal.data.HyperPortalPreferences
import com.github.leaf.hyperportal.screenrec.ScreenRecognitionContract
import com.github.leaf.hyperportal.screenrec.ScreenRecognitionShortcutHelper
import com.github.leaf.hyperportal.screenrec.ScreenRecognitionTriggerActivity
import com.github.leaf.hyperportal.ui.component.PortalPageScaffold
import com.github.leaf.hyperportal.ui.component.nextBlock
import com.github.leaf.hyperportal.util.LocalPageBackdrop
import com.github.leaf.hyperportal.util.PortalLog
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

/**
 * 设置页：原来那个唯一的页面，原样搬过来。
 *
 * 它从「打开 App 看到的东西」退成「第二个 Tab」，但内容一条没动 —— 总开关、手势参数、手势
 * 排除都还是原来那几行，读写的也还是同一份 [HyperPortalPreferences]。
 */
@Composable
fun SettingsPage(bottomPadding: Dp) {
    val context = LocalContext.current
    val pageBackdrop = LocalPageBackdrop.current
    var masterSwitch by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).masterSwitch)
    }
    var logLevel by remember {
        mutableIntStateOf(HyperPortalPreferences.getConfig(context).logLevel)
    }
    var dragGlowEnabled by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).dragGlowEnabled)
    }
    var transferDockIsland by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).transferDockIsland)
    }
    var targetFreeform by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).targetFreeform)
    }
    var landscapeTrigger by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).landscapeTrigger)
    }
    var edgeScrollMargin by remember {
        mutableIntStateOf(HyperPortalPreferences.getConfig(context).edgeScrollMargin)
    }
    var longPressDuration by remember {
        mutableIntStateOf(HyperPortalPreferences.getConfig(context).longPressDuration)
    }
    var touchSlop by remember {
        mutableIntStateOf(HyperPortalPreferences.getConfig(context).touchSlop)
    }
    var immediateDragShadow by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).immediateDragShadow)
    }
    var longPressHaptic by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).longPressHaptic)
    }
    var sameWindowGuard by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).sameWindowGuard)
    }
    var colorosConsumeAnim by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).colorosConsumeAnim)
    }
    var triggerThreshold by remember {
        mutableIntStateOf(HyperPortalPreferences.getConfig(context).triggerThreshold)
    }
    var triggerPosition by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).triggerPosition)
    }
    var islandHoverDuration by remember {
        mutableIntStateOf(HyperPortalPreferences.getConfig(context).islandHoverDuration)
    }
    var blacklist by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).blacklist)
    }
    var preloadTextSegmenter by remember {
        mutableStateOf(HyperPortalPreferences.getConfig(context).preloadTextSegmenter)
    }
    var bigBangStyle by remember {
        mutableStateOf(HyperPortalPreferences.getBigBangStyle(context))
    }
    var screenRecShortcutDelayMs by remember {
        mutableIntStateOf(HyperPortalPreferences.getScreenRecShortcutDelayMs(context).toInt())
    }
    var screenRecTileDelayMs by remember {
        mutableIntStateOf(HyperPortalPreferences.getScreenRecTileDelayMs(context).toInt())
    }

    // Refresh state when resuming from BlacklistActivity / TargetSettingsActivity
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val config = HyperPortalPreferences.getConfig(context)
                masterSwitch = config.masterSwitch
                logLevel = config.logLevel
                dragGlowEnabled = config.dragGlowEnabled
                transferDockIsland = config.transferDockIsland
                targetFreeform = config.targetFreeform
                landscapeTrigger = config.landscapeTrigger
                edgeScrollMargin = config.edgeScrollMargin
                longPressDuration = config.longPressDuration
                touchSlop = config.touchSlop
                immediateDragShadow = config.immediateDragShadow
                longPressHaptic = config.longPressHaptic
                sameWindowGuard = config.sameWindowGuard
                colorosConsumeAnim = config.colorosConsumeAnim
                triggerThreshold = config.triggerThreshold
                triggerPosition = config.triggerPosition
                islandHoverDuration = config.islandHoverDuration
                blacklist = config.blacklist
                preloadTextSegmenter = config.preloadTextSegmenter
                bigBangStyle = HyperPortalPreferences.getBigBangStyle(context)
                screenRecShortcutDelayMs = HyperPortalPreferences.getScreenRecShortcutDelayMs(context).toInt()
                screenRecTileDelayMs = HyperPortalPreferences.getScreenRecTileDelayMs(context).toInt()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    PortalPageScaffold(title = "设置", bottomPadding = bottomPadding) {
        // Group 1: 总开关
        item(key = "title_general") {
            SmallTitle(text = "全局设置")
        }
        item(key = "card_master_switch") {
            Card(modifier = Modifier.nextBlock()) {
                SwitchPreference(
                    title = "功能总开关",
                    summary = if (masterSwitch) "HyperPortal 运行中（长按内容可触发传送门）" else "已暂停运行",
                    checked = masterSwitch,
                    onCheckedChange = { checked ->
                        masterSwitch = checked
                        HyperPortalPreferences.setMasterSwitch(context, checked)
                    },
                )
                GlassDropdownPreference(
                    title = "中转站方式",
                    items = listOf("侧边栏", "超级岛"),
                    selectedIndex = if (transferDockIsland) 1 else 0,
                    backdrop = pageBackdrop,
                    enabled = masterSwitch,
                    onSelectedIndexChange = { index ->
                        transferDockIsland = index == 1
                        HyperPortalPreferences.setTransferDockIsland(context, transferDockIsland)
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.drag_glow_title),
                    summary = stringResource(
                        if (dragGlowEnabled) R.string.drag_glow_summary_enabled
                        else R.string.drag_glow_summary_disabled,
                    ),
                    checked = dragGlowEnabled,
                    enabled = masterSwitch,
                    onCheckedChange = { checked ->
                        dragGlowEnabled = checked
                        HyperPortalPreferences.setDragGlowEnabled(context, checked)
                    },
                )
                SwitchPreference(
                    title = "小窗打开目标应用",
                    summary = if (targetFreeform) {
                        "拖到应用图标松手后，使用小窗打开并接收内容；不支持时普通打开"
                    } else {
                        "拖到应用图标松手后，按系统默认方式打开"
                    },
                    checked = targetFreeform,
                    enabled = masterSwitch,
                    onCheckedChange = { checked ->
                        targetFreeform = checked
                        HyperPortalPreferences.setTargetFreeform(context, checked)
                    },
                )
                ArrowPreference(
                    title = "拖拽目标与置顶",
                    summary = "管理分享入口、置顶功能、显示数量和排序",
                    enabled = masterSwitch,
                    onClick = {
                        context.startActivity(Intent(context, TargetSettingsActivity::class.java))
                    },
                )
                SwitchPreference(
                    title = "允许横屏触发",
                    summary = if (landscapeTrigger) "横屏模式下允许长按触发传送门" else "横屏模式下禁止长按触发（推荐）",
                    checked = landscapeTrigger,
                    enabled = masterSwitch,
                    onCheckedChange = { checked ->
                        landscapeTrigger = checked
                        HyperPortalPreferences.setLandscapeTrigger(context, checked)
                    },
                )
                SwitchPreference(
                    title = "同窗口拖拽不投递",
                    summary = if (sameWindowGuard) {
                        "拖回起拖窗口时不把 drop 交给应用（避免误拖的消息被直接发出），阴影回弹"
                    } else {
                        "交给应用自行处理拖回起拖窗口的 drop"
                    },
                    checked = sameWindowGuard,
                    enabled = masterSwitch,
                    onCheckedChange = { checked ->
                        sameWindowGuard = checked
                        HyperPortalPreferences.setSameWindowGuard(context, checked)
                    },
                )
                SwitchPreference(
                    title = "ColorOS 风格拖拽结算动效",
                    summary = if (colorosConsumeAnim) {
                        "拖拽结束使用 ColorOS 原地动效（成功缩小吸入，未消费放大消散，不飞回原位）"
                    } else {
                        "原生动效：成功瞬间消失，未消费飞回起点"
                    },
                    checked = colorosConsumeAnim,
                    enabled = masterSwitch,
                    onCheckedChange = { checked ->
                        colorosConsumeAnim = checked
                        HyperPortalPreferences.setColorosConsumeAnim(context, checked)
                    },
                )
                SwitchPreference(
                    title = "预加载分词库",
                    summary = if (preloadTextSegmenter) {
                        "启动时后台加载词典，缩短首次打开文本分词的等待"
                    } else {
                        "首次打开文本分词时再加载词典"
                    },
                    checked = preloadTextSegmenter,
                    enabled = masterSwitch,
                    onCheckedChange = { checked ->
                        preloadTextSegmenter = checked
                        HyperPortalPreferences.setPreloadTextSegmenter(context, checked)
                        if (checked) {
                            TextSegmenter.preload(context)
                        }
                    },
                )
                GlassDropdownPreference(
                    title = "提取文字 / 分词样式",
                    summary = if (bigBangStyle == HyperPortalPreferences.BIGBANG_STYLE_GLASS) {
                        "Miuix Glass 底部抽屉（原生组件，适配提取文字与图片 OCR）"
                    } else {
                        "经典悬浮窗（类锤子 BigBang 样式）"
                    },
                    items = listOf("Miuix Glass 抽屉", "经典悬浮窗（BigBang）"),
                    selectedIndex = if (bigBangStyle == HyperPortalPreferences.BIGBANG_STYLE_GLASS) 0 else 1,
                    backdrop = pageBackdrop,
                    onSelectedIndexChange = { index ->
                        val nextStyle = if (index == 0) {
                            HyperPortalPreferences.BIGBANG_STYLE_GLASS
                        } else {
                            HyperPortalPreferences.BIGBANG_STYLE_CLASSIC
                        }
                        bigBangStyle = nextStyle
                        HyperPortalPreferences.setBigBangStyle(context, nextStyle)
                    },
                )
            }
        }

        // Group 2: 手势参数
        item(key = "title_gesture") {
            SmallTitle(text = "手势参数")
        }
        item(key = "card_gesture_params") {
            Card(modifier = Modifier.nextBlock()) {
                SliderPreference(
                    title = "长按触发时间",
                    summary = "$longPressDuration 毫秒",
                    value = longPressDuration.toFloat(),
                    valueRange = 200f..1500f,
                    steps = 25, // 200..1500 step 50
                    enabled = masterSwitch,
                    onValueChange = { raw ->
                        val rounded = (Math.round(raw / 50f) * 50).coerceIn(200, 1500)
                        longPressDuration = rounded
                        HyperPortalPreferences.setLongPressDuration(context, rounded)
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.immediate_drag_shadow_title),
                    summary = stringResource(
                        if (immediateDragShadow) R.string.immediate_drag_shadow_summary_enabled
                        else R.string.immediate_drag_shadow_summary_disabled,
                    ),
                    checked = immediateDragShadow,
                    enabled = masterSwitch,
                    onCheckedChange = { checked ->
                        immediateDragShadow = checked
                        HyperPortalPreferences.setImmediateDragShadow(context, checked)
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.long_press_haptic_title),
                    summary = stringResource(
                        if (longPressHaptic) R.string.long_press_haptic_summary_enabled
                        else R.string.long_press_haptic_summary_disabled,
                    ),
                    checked = longPressHaptic,
                    enabled = masterSwitch,
                    onCheckedChange = { checked ->
                        longPressHaptic = checked
                        HyperPortalPreferences.setLongPressHaptic(context, checked)
                    },
                )
                SliderPreference(
                    title = "拖拽半径",
                    summary = if (immediateDragShadow) {
                        "$touchSlop dp（圆心=长按成立的位置：长按后直接出影；原地或拖回圈内松手=取消回弹）"
                    } else {
                        "$touchSlop dp（圆心=长按成立的位置：圈内不出影子；拖出即起拖；拖回圈内松手=取消回弹）"
                    },
                    value = touchSlop.toFloat(),
                    valueRange = 8f..48f,
                    steps = 19, // 8..48 step 2
                    enabled = masterSwitch,
                    onValueChange = { raw ->
                        val rounded = (Math.round(raw / 2f) * 2).coerceIn(8, 48)
                        touchSlop = rounded
                        HyperPortalPreferences.setTouchSlop(context, rounded)
                    },
                )
                SliderPreference(
                    title = "边缘滚动触发区域",
                    summary = "$edgeScrollMargin dp (手指拖至屏幕左右两侧此宽度内触发应用列表滚动)",
                    value = edgeScrollMargin.toFloat(),
                    valueRange = 40f..140f,
                    steps = 19, // 40..140 step 5
                    enabled = masterSwitch,
                    onValueChange = { raw ->
                        val rounded = (Math.round(raw / 5f) * 5).coerceIn(40, 140)
                        edgeScrollMargin = rounded
                        HyperPortalPreferences.setEdgeScrollMargin(context, rounded)
                    },
                )
                val positionItems = listOf("下侧（底部）", "右侧（边缘）", "双侧（边缘）", "顶部（超级岛）")
                val selectedPositionIndex = when (triggerPosition) {
                    HyperPortalPreferences.POSITION_RIGHT -> 1
                    HyperPortalPreferences.POSITION_BOTH -> 2
                    HyperPortalPreferences.POSITION_TOP -> 3
                    else -> 0
                }
                val isRight = triggerPosition == HyperPortalPreferences.POSITION_RIGHT
                val isBoth = triggerPosition == HyperPortalPreferences.POSITION_BOTH
                val isTop = triggerPosition == HyperPortalPreferences.POSITION_TOP

                GlassDropdownPreference(
                    title = "触发位置",
                    summary = when {
                        isTop -> "拖到超级岛并稍作停留展开应用条，停在两端可滚动；需要系统原生超级岛支持"
                        isBoth -> "拖至左侧或右侧边缘展开应用列表，同一次拖拽可左右切换"
                        isRight -> "手指拖至屏幕右侧边缘触发倾斜与应用列表"
                        else -> "手指拖至屏幕底部触发倾斜与应用列表"
                    },
                    items = positionItems,
                    selectedIndex = selectedPositionIndex,
                    backdrop = pageBackdrop,
                    enabled = masterSwitch,
                    onSelectedIndexChange = { index ->
                        val newPos = when (index) {
                            1 -> HyperPortalPreferences.POSITION_RIGHT
                            2 -> HyperPortalPreferences.POSITION_BOTH
                            3 -> HyperPortalPreferences.POSITION_TOP
                            else -> HyperPortalPreferences.POSITION_BOTTOM
                        }
                        triggerPosition = newPos
                        HyperPortalPreferences.setTriggerPosition(context, newPos)
                    },
                )
                if (isTop) SliderPreference(
                    title = stringResource(R.string.island_hover_duration_title),
                    summary = stringResource(
                        if (transferDockIsland) R.string.island_hover_duration_summary_save
                        else R.string.island_hover_duration_summary,
                        islandHoverDuration,
                    ),
                    value = islandHoverDuration.toFloat(),
                    valueRange = HyperPortalPreferences.MIN_ISLAND_HOVER_DURATION.toFloat()..
                        HyperPortalPreferences.MAX_ISLAND_HOVER_DURATION.toFloat(),
                    steps = (HyperPortalPreferences.MAX_ISLAND_HOVER_DURATION -
                        HyperPortalPreferences.MIN_ISLAND_HOVER_DURATION) /
                        HyperPortalPreferences.ISLAND_HOVER_DURATION_STEP - 1,
                    enabled = masterSwitch,
                    onValueChange = { raw ->
                        val rounded = HyperPortalPreferences.normalizeIslandHoverDuration(Math.round(raw))
                        if (rounded != islandHoverDuration) {
                            islandHoverDuration = rounded
                            HyperPortalPreferences.setIslandHoverDuration(context, rounded)
                        }
                    },
                )
                if (!isTop) SliderPreference(
                    title = when {
                        isRight -> "右侧触发阈值"
                        isBoth -> "双侧触发阈值"
                        else -> "下侧触发阈值"
                    },
                    summary = when {
                        isRight -> "$triggerThreshold% 屏幕宽度 (手指拖至屏幕右侧 $triggerThreshold% 时触发倾斜与应用列表)"
                        isBoth -> "$triggerThreshold% 屏幕宽度 (左、右边缘各约 ${100 - triggerThreshold}% 屏宽为触发区)"
                        else -> "$triggerThreshold% 屏幕高度 (手指拖至屏幕下方 $triggerThreshold% 时触发倾斜与应用列表)"
                    },
                    value = triggerThreshold.toFloat(),
                    valueRange = 50f..95f,
                    steps = 44, // 50%..95% step 1%
                    enabled = masterSwitch,
                    onValueChange = { raw ->
                        val rounded = Math.round(raw).coerceIn(50, 95)
                        triggerThreshold = rounded
                        HyperPortalPreferences.setTriggerThreshold(context, rounded)
                    },
                )
            }
        }

        // Group: 全屏识别（独立于传送门开关）
        item(key = "title_screen_rec") {
            SmallTitle(text = stringResource(R.string.screen_rec_section_title))
        }
        item(key = "card_screen_rec") {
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

        // Group 3: 手势排除
        item(key = "title_blacklist") {
            SmallTitle(text = "手势排除")
        }
        item(key = "card_blacklist") {
            Card(modifier = Modifier.nextBlock()) {
                ArrowPreference(
                    title = "手势黑名单",
                    summary = if (blacklist.isEmpty()) {
                        "未排除任何应用"
                    } else {
                        "已在 ${blacklist.size} 个应用中禁用长按手势"
                    },
                    enabled = masterSwitch,
                    onClick = {
                        context.startActivity(Intent(context, BlacklistActivity::class.java))
                    },
                )
            }
        }

        item(key = "title_diagnostics") {
            SmallTitle(text = stringResource(R.string.diagnostics_title))
        }
        item(key = "card_diagnostics") {
            Card(modifier = Modifier.nextBlock()) {
                val levels = listOf(
                    PortalLog.OFF, PortalLog.ERROR, PortalLog.WARN,
                    PortalLog.INFO, PortalLog.DEBUG, PortalLog.VERBOSE,
                )
                GlassDropdownPreference(
                    title = stringResource(R.string.log_level_title),
                    summary = stringResource(
                        if (logLevel == PortalLog.OFF) R.string.log_level_summary_off
                        else R.string.log_level_summary,
                    ),
                    items = stringArrayResource(R.array.log_level_entries).toList(),
                    selectedIndex = levels.indexOf(logLevel),
                    backdrop = pageBackdrop,
                    onSelectedIndexChange = { index ->
                        logLevel = levels[index]
                        HyperPortalPreferences.setLogLevel(context, logLevel)
                    },
                )
            }
        }

        item(key = "bottom_spacer") {
            Spacer(Modifier.height(24.dp))
        }
    }
}
